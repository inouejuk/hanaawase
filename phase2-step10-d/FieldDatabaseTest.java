import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonToken;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.zip.ZipInputStream;

/** Run only against a newly generated packet, with a new evidence directory. Never shipped. */
public final class FieldDatabaseTest {
    private static void require(boolean ok, String name) {
        if (!ok) throw new AssertionError(name);
    }

    private static byte[] digest(Path file) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file));
    }

    public static void main(String[] args) throws Exception {
        Path packet = Path.of(args[0]);
        Path seed = packet.resolve("kit/fixtures/restored.db");
        Path out = Files.createDirectory(Path.of(args[1]));
        int entries = 0;
        try (var zip = new ZipInputStream(Files.newInputStream(packet.resolve(args[2])))) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                require(!entry.getName().endsWith("sqlite3.exe"), "unexpected CLI");
                zip.transferTo(OutputStream.nullOutputStream()); // reads through CRC
                entries++;
            }
        }
        require(entries == Files.readAllLines(packet.resolve("kit/files.csv")).size(), "ZIP count");
        System.out.println("ZIP CRC OK entries=" + entries);

        Path db = Files.copy(seed, out.resolve("snapshot.db"));
        byte[] before = digest(db);
        FieldDatabase.main(new String[]{db.toString()});
        require(Arrays.equals(before, digest(db)), "modified snapshot");
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + db.toUri() + "?mode=ro&immutable=1")) {
            for (String table : "sqlite_schema cards players games game_players rounds round_results captured_cards round_yaku_results".split(" ")) {
                String keys = switch (table) {
                    case "sqlite_schema" -> "type,name";
                    case "cards" -> "card_id";
                    case "players" -> "player_id";
                    case "games" -> "game_id";
                    case "game_players" -> "game_id,player_id";
                    case "rounds" -> "game_id,round_no";
                    case "round_results" -> "game_id,round_no,player_id";
                    case "captured_cards" -> "game_id,round_no,player_id,card_id";
                    case "round_yaku_results" -> "game_id,round_no,player_id,yaku_code";
                    default -> throw new AssertionError(table);
                };
                try (var stmt = connection.createStatement();
                     var rows = stmt.executeQuery("SELECT * FROM " + table + " ORDER BY " + keys);
                     var json = new JsonFactory().createParser(out.resolve(table + ".json").toFile())) {
                    require(json.nextToken() == JsonToken.START_ARRAY, table);
                    int count = 0;
                    while (rows.next()) {
                        count++;
                        require(json.nextToken() == JsonToken.START_OBJECT, table);
                        for (int i = 1; i <= rows.getMetaData().getColumnCount(); i++) {
                            require(rows.getMetaData().getColumnName(i).equals(json.nextFieldName()), table);
                            var token = json.nextToken();
                            Object value = rows.getObject(i);
                            require(value == null ? token == JsonToken.VALUE_NULL :
                                    (value instanceof Number ? token == JsonToken.VALUE_NUMBER_INT : token == JsonToken.VALUE_STRING)
                                            && value.toString().equals(json.getText()), table);
                        }
                        require(json.nextToken() == JsonToken.END_OBJECT, table);
                    }
                    require(count > 0 && json.nextToken() == JsonToken.END_ARRAY && json.nextToken() == null, table);
                    System.out.println(table + " rows=" + count + " all columns and order OK");
                }
            }
        }
        reject(seed, out, "version", "PRAGMA user_version=2", "PRAGMA user_version");
        reject(seed, out, "tables", "CREATE TABLE extra(id INTEGER)", "sqlite_schema");
        reject(seed, out, "fk", "INSERT INTO rounds VALUES(99999,1)", "foreign_key_check");
        reject(seed, out, "integrity", "INSERT INTO players(player_name,is_active) VALUES('test',9)", "integrity_check");
    }

    private static void reject(Path seed, Path out, String name, String setup, String reason) throws Exception {
        Path dir = Files.createDirectory(out.resolve(name));
        Path db = Files.copy(seed, dir.resolve("snapshot.db"));
        // Only create invalid data in a private, disposable fixture copy.
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + db.toUri() + "?mode=rw");
             var stmt = connection.createStatement()) {
            if (name.equals("fk")) stmt.execute("PRAGMA foreign_keys=OFF");
            if (name.equals("integrity")) stmt.execute("PRAGMA ignore_check_constraints=ON");
            stmt.execute(setup);
        }
        byte[] before = digest(db);
        try {
            FieldDatabase.main(new String[]{db.toString()});
            throw new AssertionError("accepted " + name);
        } catch (SQLException e) {
            require(e.getMessage().contains(reason), e.getMessage());
        }
        try (var files = Files.list(dir)) {
            require(files.count() == 1 && Arrays.equals(before, digest(db)), "changed evidence");
        }
        System.out.println(name + " rejected before export, DB unchanged");
    }
}
