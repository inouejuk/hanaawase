package jp.hanaawase.web.lifecycle;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import jp.hanaawase.io.CsvCardMasterReader;
import jp.hanaawase.persistence.DatabaseVerifier;
import jp.hanaawase.scoring.CardMaster;

/** Copies of the repository's authoritative resources, included by Maven without filtering. */
public record DatabaseResources(String masterSql, String gameSql, CardMaster master) {
    public static DatabaseResources load() throws IOException {
        try (var csv = resource("hanafuda_cards.csv")) {
            return new DatabaseResources(text("hanafuda_cards.sql"),
                    text("db/migrations/001_add_game_tables.sql"), CsvCardMasterReader.read(csv));
        }
    }
    public DatabaseVerifier verifier() throws SQLException { return new DatabaseVerifier(masterSql, gameSql, master); }
    private static InputStream resource(String name) throws IOException {
        var input = DatabaseResources.class.getResourceAsStream("/db-bootstrap/" + name);
        if (input == null) throw new IOException("Database preparation resource unavailable");
        return input;
    }
    private static String text(String name) throws IOException {
        try (var input = resource(name)) { return new String(input.readAllBytes(), StandardCharsets.UTF_8); }
    }
}
