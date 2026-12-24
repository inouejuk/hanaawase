import com.fasterxml.jackson.core.JsonFactory;
import org.sqlite.SQLiteConnection;
import org.sqlite.SQLiteJDBCLoader;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

/** Offline STEP10-D verifier. No application startup, database creation or arbitrary SQL. */
public final class FieldDatabase {
    public static void main(String[] args) throws Exception {
        if (args.length == 1 && args[0].equals("version")) {
            try (var db = DriverManager.getConnection("jdbc:sqlite::memory:")) {
                verifyRuntime(db);
            }
            return;
        }
        if (args.length < 1 || args.length > 2) throw new IllegalArgumentException("snapshot.db [fixture rounds]");
        Path copy = Path.of(args[0]).toAbsolutePath();
        if (!copy.getFileName().toString().equals("snapshot.db")
                || !Files.isRegularFile(copy, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalArgumentException("Expected a snapshot copy");
        }
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + copy.toUri().toASCIIString() + "?mode=ro&immutable=1")) {
            verifyRuntime(db);
            expect(db, "PRAGMA user_version", "1");
            expect(db, "PRAGMA integrity_check", "ok");
            // On PC2, SQLite 3.50.3 returned "ok" for a CHECK violation on a read-only
            // file. Recheck the same bytes in memory without opening the file for write.
            try (var memory = DriverManager.getConnection("jdbc:sqlite::memory:");
                 var statement = memory.createStatement()) {
                memory.unwrap(SQLiteConnection.class).deserialize("main", Files.readAllBytes(copy));
                statement.execute("PRAGMA query_only=ON");
                expect(memory, "PRAGMA query_only", "1");
                expect(memory, "PRAGMA integrity_check", "ok");
            }
            expect(db, "SELECT count(*) FROM sqlite_schema WHERE type='table'", "8");
            try (var statement = db.createStatement(); var rows = statement.executeQuery("PRAGMA foreign_key_check")) {
                if (rows.next()) throw new SQLException("foreign_key_check failed");
            }
            if (args.length == 2) {
                int rounds = Integer.parseInt(args[1]);
                expect(db, "SELECT count(*) FROM cards", "48");
                expect(db, "SELECT count(*) FROM rounds", Integer.toString(rounds));
                expect(db, "SELECT count(*) FROM round_results", Integer.toString(rounds * 3));
                expect(db, "SELECT count(*) FROM captured_cards", Integer.toString(rounds * 48));
                expect(db, "SELECT count(*) FROM round_yaku_results", Integer.toString(rounds * 5));
            } else {
                Path folder = copy.getParent();
                export(db, folder, "sqlite_schema", "1,2");
                export(db, folder, "cards", "1");
                export(db, folder, "players", "1");
                export(db, folder, "games", "1");
                export(db, folder, "game_players", "1,2");
                export(db, folder, "rounds", "1,2");
                export(db, folder, "round_results", "1,2,3");
                export(db, folder, "captured_cards", "1,2,3,4");
                export(db, folder, "round_yaku_results", "1,2,3,4");
            }
        }
    }

    private static void verifyRuntime(Connection db) throws Exception {
        expect(db, "SELECT sqlite_version()", "3.50.3");
        String driver = db.getMetaData().getDriverVersion();
        if (!driver.equals("3.50.3.0") || !SQLiteJDBCLoader.isNativeMode()) {
            throw new SQLException("Expected native SQLite JDBC 3.50.3.0");
        }
        System.out.println("SQLite 3.50.3 JDBC=" + driver + " native=true");
    }

    private static void expect(Connection db, String sql, String value) throws SQLException {
        try (var statement = db.createStatement(); var rows = statement.executeQuery(sql)) {
            if (!rows.next() || !value.equals(rows.getString(1)) || rows.next()) {
                throw new SQLException("Unexpected result: " + sql);
            }
        }
    }

    // Match the original PowerShell evidence: UTF-8 BOM, CRLF, one object per row, [] if empty.
    private static void export(Connection db, Path folder, String table, String order) throws Exception {
        try (var statement = db.createStatement();
             var rows = statement.executeQuery("SELECT * FROM " + table + " ORDER BY " + order);
             var writer = Files.newBufferedWriter(folder.resolve(table + ".json"), StandardOpenOption.CREATE_NEW);
             var json = new JsonFactory().createGenerator(writer)) {
            var columns = rows.getMetaData();
            json.setRootValueSeparator(null);
            json.writeRaw("\ufeff[");
            boolean first = true;
            while (rows.next()) {
                if (!first) json.writeRaw(",\r\n");
                first = false;
                json.writeStartObject();
                for (int i = 1; i <= columns.getColumnCount(); i++) {
                    json.writeFieldName(columns.getColumnName(i));
                    json.writeObject(rows.getObject(i));
                }
                json.writeEndObject();
            }
            json.writeRaw("]\r\n");
        }
    }
}
