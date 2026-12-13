package jp.hanaawase.web.lifecycle;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.file.Files;
import java.util.List;
import org.junit.jupiter.api.Test;

import static jp.hanaawase.web.lifecycle.PackagedApplication.*;
import static org.assertj.core.api.Assertions.assertThat;

class DistributionProcessIT {
    @Test void refusesExternalListenerAndPortConflictWithoutTouchingData() throws Exception {
        var work = work("listener");
        var home = home(work, "home");
        var jar = stage(work, JAR);
        var external = jar("external-listener", work, home, jar, "--server.address=0.0.0.0", "--server.port=0");
        assertThat(external.exit()).isNotZero();
        assertThat(external.output()).contains("Web server address must be 127.0.0.1");
        try (var occupied = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            var overlap = jar("port-conflict", work, home, jar, "--server.port=" + occupied.getLocalPort());
            assertThat(overlap.exit()).isNotZero();
            assertThat(overlap.output()).contains("Port " + occupied.getLocalPort() + " was already in use");
        }
        assertThat(home.resolve(".hanaawase")).doesNotExist();
    }

    @Test void refusesMissingExplicitDbAndInvalidRequestsOnTheDistribution() throws Exception {
        var work = work("limited");
        var home = home(work, "home");
        var jar = stage(work, JAR);
        var db = work.resolve("absent.db");
        try (var web = new PackagedApplication("missing-explicit", work, home, jar, 0, "--hanaawase.database-path=" + db)) {
            assertThat(web.await("FAILED")).contains("指定した保存先にデータがありません", "この画面から新規作成は実行できません");
            var redirected = web.get("/players");
            assertThat(redirected.statusCode()).isEqualTo(302);
            assertThat(redirected.uri().resolve(redirected.headers().firstValue("Location").orElseThrow()))
                    .isEqualTo(URI.create(web.base() + "/startup"));
            assertThat(web.send(HttpRequest.newBuilder(URI.create(web.base() + "/players"))
                    .POST(HttpRequest.BodyPublishers.noBody())).statusCode()).isEqualTo(403);
            assertThat(web.send(HttpRequest.newBuilder(URI.create(web.base() + "/startup"))
                    .header("Origin", "https://example.invalid")).statusCode()).isEqualTo(403);
            for (String path : List.of("/application.properties", "/db-bootstrap/hanafuda_cards.sql",
                    "/img/cards/README.txt", "/__test__/update")) {
                assertThat(web.get(path).statusCode()).as(path).isEqualTo(404);
            }
            assertThat(db).doesNotExist();
        }
        var invalid = jar("invalid-recovery-request", work, home, jar, "--hanaawase.recovery-action=retry-initialization",
                "--hanaawase.database-path=" + db);
        assertThat(invalid.exit()).isEqualTo(2);
        assertThat(invalid.output()).contains("復旧引数").doesNotContain("Tomcat", "Spring Boot");
        assertThat(db).doesNotExist();
        assertThat(registry(home)).doesNotExist();
    }

    @Test void rejectsCorruptionAndVersionAndStructureMismatchesWithoutOverwriting() throws Exception {
        var work = work("invalid-db");
        var jar = stage(work, JAR);
        for (String type : List.of("corrupt", "version", "structure")) {
            var home = home(work, type);
            var db = work.resolve(type + ".db");
            if (type.equals("corrupt")) {
                Files.writeString(db, "invalid SQLite content");
            } else {
                assertThat(cli("fixture-" + type, work, home, jar, db, "init", ROOT.toString()).exit()).isZero();
                try (var connection = jp.hanaawase.persistence.ExistingDatabaseConnections.open(db, true);
                     var sql = connection.createStatement()) {
                    sql.execute(type.equals("version") ? "PRAGMA user_version=2" : "ALTER TABLE players ADD COLUMN extra TEXT");
                }
            }
            byte[] original = Files.readAllBytes(db);
            var modified = Files.getLastModifiedTime(db);
            try (var web = new PackagedApplication("rejected-" + type, work, home, jar, 0, "--hanaawase.database-path=" + db)) {
                String title = type.equals("corrupt") ? "保存データを正常に読み込めません"
                        : "この保存データは現在のアプリでは使用できません";
                assertThat(web.await("FAILED")).contains(title);
                assertThat(web.get("/games").statusCode()).isEqualTo(302);
                assertThat(web.get("/games/1/rounds/1").statusCode()).isEqualTo(302);
                assertThat(web.get("/drafts/" + java.util.UUID.randomUUID() + "/confirm").statusCode()).isEqualTo(302);
            }
            assertThat(Files.readAllBytes(db)).isEqualTo(original);
            assertThat(Files.getLastModifiedTime(db)).isEqualTo(modified);
        }
    }
}
