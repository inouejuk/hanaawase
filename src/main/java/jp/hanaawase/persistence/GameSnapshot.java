package jp.hanaawase.persistence;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.List;

/** Stable, length-delimited representation of the game and its scoring inputs in the caller's transaction. */
public final class GameSnapshot {
    private GameSnapshot() { }

    public static String fingerprint(Connection connection, long gameId) throws SQLException {
        MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
        for (String sql : List.of(
                "SELECT * FROM games WHERE game_id=?",
                "SELECT gp.*,p.is_active FROM game_players gp JOIN players p USING(player_id) WHERE game_id=? ORDER BY seat_no,player_id",
                "SELECT * FROM rounds WHERE game_id=? ORDER BY round_no",
                "SELECT * FROM round_results WHERE game_id=? ORDER BY round_no,seat_no",
                "SELECT * FROM captured_cards WHERE game_id=? ORDER BY round_no,card_id",
                "SELECT * FROM round_yaku_results WHERE game_id=? ORDER BY round_no,player_id,yaku_code",
                "SELECT * FROM cards ORDER BY card_id")) {
            try (var statement = connection.prepareStatement(sql)) {
                if (sql.contains("?")) statement.setLong(1, gameId);
                try (var rows = statement.executeQuery()) {
                    int columns = rows.getMetaData().getColumnCount();
                    while (rows.next()) {
                        digest.update((byte) 1);
                        for (int i = 1; i <= columns; i++) {
                            String value = rows.getString(i);
                            byte[] bytes = value == null ? null : value.getBytes(StandardCharsets.UTF_8);
                            digest.update(ByteBuffer.allocate(4).putInt(bytes == null ? -1 : bytes.length).array());
                            if (bytes != null) digest.update(bytes);
                        }
                    }
                    digest.update((byte) 0);
                }
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }
}
