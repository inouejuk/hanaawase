package jp.hanaawase.web.lifecycle;

import java.nio.file.*;
import java.sql.*;
import jp.hanaawase.persistence.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class ExistingDatabaseConnectionsTest {
    private Path directory() throws Exception {
        Path root = Path.of("build/phase2-verification/step05-3-B/connections").toAbsolutePath();
        Files.createDirectories(root);
        return Files.createTempDirectory(root, "run-");
    }

    @Test void missingDbNeverCreatedInEitherMode() throws Exception {
        Path path = directory().resolve("missing.db");
        for (boolean write : new boolean[]{false, true}) {
            assertThatThrownBy(() -> ExistingDatabaseConnections.open(path, write)).isInstanceOf(SQLException.class);
            assertThat(Files.exists(path)).isFalse();
        }
        try (var entries = Files.list(path.getParent())) { assertThat(entries.toList()).isEmpty(); }
    }

    @Test void realConnectionModesSettingsAndResources() throws Exception {
        Path path = directory().resolve("空白 #% DB.db");
        SqliteDatabase.initialize(path, Path.of("."));
        byte[] before = Files.readAllBytes(path);
        try (var connection = ExistingDatabaseConnections.open(path, false); var statement = connection.createStatement()) {
            try (var rows = statement.executeQuery("PRAGMA foreign_keys")) { assertThat(rows.next()).isTrue(); assertThat(rows.getInt(1)).isEqualTo(1); }
            try (var rows = statement.executeQuery("PRAGMA busy_timeout")) { assertThat(rows.next()).isTrue(); assertThat(rows.getInt(1)).isEqualTo(5000); }
            assertThatThrownBy(() -> statement.executeUpdate("INSERT INTO players(player_name) VALUES('blocked')")).isInstanceOf(SQLException.class);
        }
        assertThat(Files.readAllBytes(path)).isEqualTo(before);
        try (var connection = ExistingDatabaseConnections.open(path, true); var statement = connection.createStatement()) {
            statement.execute("BEGIN IMMEDIATE");
            statement.executeUpdate("INSERT INTO players(player_name) VALUES('rolled back')");
            statement.execute("ROLLBACK");
        }
        try (var connection = ExistingDatabaseConnections.open(path, false); var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT COUNT(*) FROM players")) {
            assertThat(rows.next()).isTrue(); assertThat(rows.getInt(1)).isZero();
        }
        Files.move(path, path.resolveSibling("closed.db"));
    }
}
