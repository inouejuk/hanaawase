package jp.hanaawase.io;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import jp.hanaawase.scoring.ScoreModels.PlayerCards;
import jp.hanaawase.scoring.ScoreModels.RoundInput;

/** Strict boundary: IDs are integer tokens, not converted strings or decimals. */
public final class RoundJsonReader {
    private static final ObjectMapper MAPPER = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private RoundJsonReader() { }

    public static RoundInput read(Path path) throws IOException {
        JsonNode root = MAPPER.readTree(path.toFile());
        if (root == null || !root.isObject()) throw new IllegalArgumentException("Expected a JSON object");
        long gameId = positiveId(root.get("gameId"), "gameId");
        int roundNo = integer(root.get("roundNo"), "roundNo");
        JsonNode captured = root.get("capturedCards");
        if (captured == null || !captured.isArray() || captured.size() != 3) {
            throw new IllegalArgumentException("capturedCards must contain exactly three players");
        }
        var players = new ArrayList<PlayerCards>();
        for (JsonNode player : captured) {
            if (!player.isObject()) throw new IllegalArgumentException("Expected a player object");
            long playerId = positiveId(player.get("playerId"), "playerId");
            JsonNode ids = player.get("cardIds");
            if (ids == null || !ids.isArray()) throw new IllegalArgumentException("cardIds must be an array");
            var cardIds = new ArrayList<Integer>();
            for (JsonNode id : ids) cardIds.add(integer(id, "cardId"));
            players.add(new PlayerCards(playerId, cardIds));
        }
        return new RoundInput(gameId, roundNo, players);
    }

    private static long positiveId(JsonNode value, String name) {
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() <= 0) {
            throw new IllegalArgumentException(name + " must be a positive 64-bit integer");
        }
        return value.longValue();
    }

    private static int integer(JsonNode value, String name) {
        if (value == null || !value.isIntegralNumber() || !value.canConvertToInt()) {
            throw new IllegalArgumentException(name + " must be a 32-bit integer");
        }
        return value.intValue();
    }
}
