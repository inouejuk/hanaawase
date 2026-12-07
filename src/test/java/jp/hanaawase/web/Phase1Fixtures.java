package jp.hanaawase.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/** Test-only equivalent of build.ps1's JSON-to-TSV bridge; expectations stay in samples. */
final class Phase1Fixtures {
    private static final ObjectMapper JSON = new ObjectMapper();
    private Phase1Fixtures() { }

    static Path workspace(String testClass) throws IOException {
        Path parent = Path.of("build", "phase2-verification", "step05-2-A", testClass).toAbsolutePath();
        Files.createDirectories(parent);
        return Files.createTempDirectory(parent, "run-");
    }

    static Path scoringTsv(Path root, Path output) throws IOException {
        Path samples = root.resolve("samples");
        JsonNode manifest = read(samples.resolve("manifest.json"));
        JsonNode context = read(samples.resolve(manifest.get("context").asText()));
        List<String> lines = new ArrayList<>();
        for (JsonNode player : context.get("players")) {
            row(lines, "C", context.get("gameId"), context.get("totalRounds"), player.get("playerId"), player.get("seatNo"));
        }
        JsonNode units = read(samples.resolve(manifest.get("yakuCases").asText()));
        for (JsonNode unit : units.get("cases")) {
            JsonNode expected = unit.get("expected");
            row(lines, "U", unit.get("id").asText(), join(unit.get("cardIds")), expected.get("cardCount"),
                    expected.get("cardPoints"), join(expected.get("establishedYaku")),
                    join(expected.get("appliedYaku")), expected.get("yakuPoints"));
        }
        for (JsonNode fixture : manifest.get("validRounds")) {
            JsonNode input = read(samples.resolve(fixture.get("input").asText()));
            JsonNode expected = read(samples.resolve(fixture.get("expected").asText()));
            for (JsonNode player : input.get("capturedCards")) {
                long id = player.get("playerId").asLong();
                JsonNode score = findPlayer(expected.get("results"), id);
                boolean highest = false;
                for (JsonNode candidate : expected.get("highestScorers")) {
                    if (candidate.get("playerId").asLong() == id) highest = true;
                }
                row(lines, "R", fixture.get("id").asText(), input.get("gameId"), input.get("roundNo"), id,
                        score.get("seatNo"), join(player.get("cardIds")), score.get("cardCount"), score.get("cardPoints"),
                        join(score.get("establishedYaku")), join(score.get("appliedYaku")), score.get("yakuPoints"),
                        score.get("roundScore"), highest ? "True" : "False");
            }
        }
        Set<String> typed = Set.of("duplicate-within", "duplicate-across", "missing-card", "unknown-card",
                "duplicate-player", "unregistered-player", "only-two-players", "round-out-of-range");
        for (JsonNode fixture : manifest.get("invalidRounds")) {
            if (!typed.contains(fixture.get("id").asText())) continue;
            JsonNode input = read(samples.resolve(fixture.get("input").asText()));
            for (JsonNode player : input.get("capturedCards")) {
                row(lines, "I", fixture.get("id").asText(), input.get("gameId"), input.get("roundNo"),
                        player.get("playerId"), join(player.get("cardIds")));
            }
        }
        return Files.write(output, lines, StandardCharsets.UTF_8);
    }

    private static JsonNode read(Path file) throws IOException { return JSON.readTree(file.toFile()); }

    private static JsonNode findPlayer(JsonNode players, long id) {
        for (JsonNode player : players) if (player.get("playerId").asLong() == id) return player;
        throw new AssertionError("Missing fixture player " + id);
    }

    private static String join(JsonNode values) {
        List<String> strings = new ArrayList<>();
        for (JsonNode value : values) strings.add(value.asText());
        return String.join(",", strings);
    }

    private static void row(List<String> lines, Object... cells) {
        lines.add(Arrays.stream(cells).map(String::valueOf).collect(Collectors.joining("\t")));
    }
}
