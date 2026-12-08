package jp.hanaawase.persistence;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import jp.hanaawase.scoring.Card;
import jp.hanaawase.scoring.CardMaster;
import jp.hanaawase.scoring.CardType;
import jp.hanaawase.lifecycle.DatabasePaths;

/** Each operation owns a connection and a transaction; writes acquire the lock before validation. */
public final class SqliteDatabase {
    private final Path path;
    private final ValidatedDatabase validated;

    public SqliteDatabase(Path path) {
        validated = null;
        try { this.path = DatabasePaths.database(path.toString()); }
        catch (IOException failure) { throw new IllegalArgumentException("Unsafe database path", failure); }
        if (!Files.isRegularFile(this.path)) throw new IllegalArgumentException("Database does not exist: " + this.path);
    }

    public SqliteDatabase(ValidatedDatabase validated) throws IOException {
        this.validated = java.util.Objects.requireNonNull(validated);
        this.path = validated.path();
    }

    public static SqliteDatabase initialize(Path target, Path projectRoot) throws IOException, SQLException {
        // CREATE_NEW semantics: initialization can never reset an existing database.
        Files.createFile(target);
        SqliteDatabase database = new SqliteDatabase(target);
        database.transaction(true, connection -> {
            executeProjectScript(connection, Files.readString(projectRoot.resolve("hanafuda_cards.sql"), StandardCharsets.UTF_8));
            executeProjectScript(connection, Files.readString(projectRoot.resolve("db/migrations/001_add_game_tables.sql"), StandardCharsets.UTF_8));
            loadMaster(connection);
            return null;
        });
        return database;
    }

    /** Trusted bundled initialization scripts only; the caller owns the transaction. */
    public static void executeProjectScript(Connection connection, String script) throws SQLException {
        // The two repository DDL scripts have no quoted semicolons. Not a general SQL script parser.
        for (String part : script.replaceAll("(?m)^\\s*--[^\\r\\n]*", "").split(";")) {
            String sql = part.strip();
            if (sql.isEmpty() || sql.matches("(?i)BEGIN(?: IMMEDIATE| TRANSACTION)?|COMMIT")
                    || sql.matches("(?i)PRAGMA foreign_keys\\s*=\\s*ON")) continue;
            try (Statement statement = connection.createStatement()) { statement.execute(sql); }
        }
    }

    public <T> T transaction(boolean write, Work<T> work) throws SQLException, IOException {
        DatabasePaths.checkExisting(path);
        try (Connection connection = validated == null ? ExistingDatabaseConnections.open(path, write) : validated.open(write)) {
            try (Statement statement = connection.createStatement()) {
                statement.execute(write ? "BEGIN IMMEDIATE" : "BEGIN");
            }
            try {
                T result = work.run(connection);
                try (Statement statement = connection.createStatement()) { statement.execute("COMMIT"); }
                return result;
            } catch (SQLException | IOException | RuntimeException | Error failure) {
                try (Statement statement = connection.createStatement()) { statement.execute("ROLLBACK"); }
                catch (SQLException | RuntimeException | Error rollback) { failure.addSuppressed(rollback); }
                throw failure;
            }
        }
    }

    public static CardMaster loadMaster(Connection connection) throws SQLException {
        try (var statement = connection.createStatement(); var version = statement.executeQuery("PRAGMA user_version")) {
            if (!version.next() || version.getInt(1) != 1) throw new IllegalStateException("Expected schema user_version=1");
        }
        var cards = new ArrayList<Card>();
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("SELECT * FROM cards ORDER BY card_id")) {
            while (rows.next()) cards.add(new Card(masterInteger(rows, "card_id"), masterInteger(rows, "month"), rows.getString("name"),
                    CardType.fromLabel(rows.getString("card_type")), masterInteger(rows, "points"), rows.getString("image_path")));
        }
        return new CardMaster(cards);
    }

    private static int masterInteger(ResultSet rows, String column) throws SQLException {
        Object value = rows.getObject(column);
        if (value instanceof Number number) {
            // Every in-range Java int is exactly representable as double. Avoid SQLite's
            // textual REAL formatting, which can hide a small fractional difference.
            double exact = number.doubleValue();
            if (Double.isFinite(exact) && exact == Math.rint(exact)
                    && exact >= Integer.MIN_VALUE && exact <= Integer.MAX_VALUE) return (int) exact;
        }
        throw new IllegalArgumentException("Master integer attribute is fractional or out of range");
    }

    @FunctionalInterface
    public interface Work<T> { T run(Connection connection) throws SQLException, IOException; }
}
