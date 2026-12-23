package jp.hanaawase.web.lifecycle;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarFile;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

import static jp.hanaawase.web.lifecycle.PackagedApplication.*;
import static org.assertj.core.api.Assertions.assertThat;

class DistributionResourcesIT {
    private static final String CLASSES = "BOOT-INF/classes/";
    private static final String IMAGES = "static/img/";
    private static final Set<String> RESOURCES = Set.of("application.properties", "db-bootstrap/backup-checks.sql",
            "db-bootstrap/hanafuda_cards.csv", "db-bootstrap/hanafuda_cards.sql",
            "db-bootstrap/db/migrations/001_add_game_tables.sql", "templates/error.html",
            "templates/fragments/common.html", "templates/fragments/card-review.html",
            "templates/operation-status.html", "templates/startup.html", "templates/participants.html", "templates/saved-round.html",
            "templates/game-results.html", "templates/game-list.html", "templates/substitute.html",
            "templates/edit-rounds.html", "templates/edit-members.html", "templates/delete-round.html",
            "templates/player-stats.html", "templates/setup.html", "templates/setup-confirm.html", "templates/first-round.html", "static/setup.js",
            "static/css/common.css", "static/card-input.js", "static/submit.js", "static/card-credits.html");

    @Test void jarContainsOnlyRuntimeAssetsAndVerifiedCards() throws Exception {
        try (var jar = new JarFile(JAR.toFile())) {
            var archive = jar.stream().filter(entry -> !entry.isDirectory()).map(entry -> entry.getName()).toList();
            assertThat(archive).doesNotHaveDuplicates().noneMatch(name -> name.matches(
                    "(?i).*(?:\\.(?:db|sqlite|log|pem|key|pfx|mdmp)(?:$|[.-])|(?:^|/)(?:test-classes|\\.env)(?:/|$))"));
            var manifest = jar.getManifest().getMainAttributes();
            assertThat(manifest.getValue("Main-Class")).isEqualTo("org.springframework.boot.loader.launch.JarLauncher");
            assertThat(manifest.getValue("Start-Class")).isEqualTo("jp.hanaawase.web.WebApplication");
            assertThat(archive).contains("BOOT-INF/lib/sqlite-jdbc-3.50.3.0.jar",
                    "BOOT-INF/lib/spring-boot-4.0.10.jar", "BOOT-INF/lib/jackson-databind-2.21.4.jar");
            assertThat(archive).noneMatch(name -> name.startsWith("BOOT-INF/lib/")
                    && name.matches(".*(?:playwright|junit|mockito|assertj|starter-test|spring-test|security-test).*"));
            assertThat(archive).contains(CLASSES + "jp/hanaawase/Main.class",
                    CLASSES + "jp/hanaawase/scoring/RoundCalculator.class",
                    CLASSES + "jp/hanaawase/persistence/DatabaseVerifier.class",
                    CLASSES + "jp/hanaawase/web/application/UpdateCoordinator.class",
                    CLASSES + "jp/hanaawase/web/lifecycle/RecoveryCommand.class");

            var paths = new TreeSet<String>();
            var ids = new TreeSet<Integer>();
            var lines = new ArrayList<String>();
            var hashes = new TreeSet<String>();
            var credit = new String(bytes(jar, "static/card-credits.html"), StandardCharsets.UTF_8);
            // Commons attribution cells contain quoted HTML, including embedded newlines.
            var sources = List.of(Files.readString(ROOT.resolve("img/cards/画像一覧と出典.csv"))
                    .split("(?m)(?=^\"[^\"]+\\.png\",)"));
            assertThat(credit).contains("Louie Mantia", "すけじょ", "CC BY-SA 4.0");
            var master = new String(bytes(jar, "db-bootstrap/hanafuda_cards.csv"), StandardCharsets.UTF_8);
            assertThat(master).isEqualTo(Files.readString(ROOT.resolve("hanafuda_cards.csv")));
            for (String row : master.lines().skip(1).toList()) {
                String[] fields = row.split(",");
                int id = Integer.parseInt(fields[0]);
                String path = fields[5];
                assertThat(path).isEqualTo("cards/%02d.png".formatted(id));
                assertThat(ids.add(id) && paths.add(IMAGES + path)).isTrue();
                var entry = jar.getJarEntry(CLASSES + IMAGES + path);
                assertThat(entry).as(path).isNotNull();
                try (InputStream stream = jar.getInputStream(entry)) {
                    var image = ImageIO.read(stream);
                    assertThat(image).as(path).isNotNull();
                    assertThat(image.getWidth()).isPositive();
                    assertThat(image.getHeight()).isPositive();
                }
                byte[] data = bytes(jar, IMAGES + path);
                assertThat(data).isEqualTo(Files.readAllBytes(ROOT.resolve("img").resolve(path)));
                String hash = sha(data);
                assertThat(hashes.add(hash)).as(path).isTrue();
                var source = sources.stream()
                        .filter(line -> line.startsWith("\"" + path.substring(6) + "\",")).toList();
                assertThat(source).hasSize(1);
                assertThat(source.getFirst()).contains(hash, "CC BY-SA 4.0");
                String sourcePage = source.getFirst().split("\",\"")[3];
                assertThat(credit).contains("href=\"" + sourcePage + "\"");
                lines.add(id + " " + path + " " + hash);
            }
            assertThat(ids).containsExactlyElementsOf(java.util.stream.IntStream.rangeClosed(1, 48).boxed().toList());
            paths.addAll(RESOURCES);
            List<String> resources = archive.stream().filter(name -> name.startsWith(CLASSES))
                    .map(name -> name.substring(CLASSES.length())).filter(name -> !name.endsWith(".class")).toList();
            assertThat(resources).containsExactlyInAnyOrderElementsOf(paths);
            Path tests = ROOT.resolve("target/test-classes");
            try (var compiledTests = Files.walk(tests)) {
                var testClassEntries = compiledTests.filter(path -> path.toString().endsWith(".class"))
                        .map(path -> CLASSES + tests.relativize(path).toString().replace('\\', '/')).toList();
                assertThat(testClassEntries).isNotEmpty();
                assertThat(archive).doesNotContainAnyElementsOf(testClassEntries);
            }
            Files.write(report("cards.sha256"), lines);
            Files.write(report("jar-entries.txt"), archive);
            Files.writeString(report("jar.sha256"), sha(Files.readAllBytes(JAR)) + "  " + JAR.getFileName() + "\n");
        }
    }

    private static byte[] bytes(JarFile jar, String path) throws Exception {
        try (var stream = jar.getInputStream(jar.getJarEntry(CLASSES + path))) {
            return stream.readAllBytes();
        }
    }

    private static String sha(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
