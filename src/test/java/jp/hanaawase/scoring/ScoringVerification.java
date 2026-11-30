package jp.hanaawase.scoring;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import jp.hanaawase.io.CsvCardMasterReader;
import jp.hanaawase.scoring.ScoreModels.Participant;
import jp.hanaawase.scoring.ScoreModels.PlayerCards;
import jp.hanaawase.scoring.ScoreModels.PlayerScore;
import jp.hanaawase.scoring.ScoreModels.RoundContext;
import jp.hanaawase.scoring.ScoreModels.RoundInput;
import jp.hanaawase.scoring.ScoreModels.RoundResult;

/** Dependency-free STEP 3 verification using fixed STEP 2 expectations. */
public final class ScoringVerification {
    private ScoringVerification() { }

    public static void main(String[] args) throws Exception {
        CardMaster master = CsvCardMasterReader.read(Path.of(args[0]));
        List<String[]> lines = Files.readAllLines(Path.of(args[1]), StandardCharsets.UTF_8).stream()
                .map(line -> line.split("\t", -1)).toList();
        Map<Long, Integer> seats = new HashMap<>();
        for (String[] row : lines) {
            if (row[0].equals("C")) seats.put(Long.parseLong(row[3]), Integer.parseInt(row[4]));
        }
        String[] contextRow = lines.stream().filter(row -> row[0].equals("C")).findFirst().orElseThrow();
        RoundContext context = new RoundContext(Long.parseLong(contextRow[1]), Integer.parseInt(contextRow[2]), seats);
        RoundCalculator calculator = new RoundCalculator(master);
        CardPointCalculator cardPoints = new CardPointCalculator(master);
        YakuDetector detector = new YakuDetector(master);
        YakuPointCalculator rolePoints = new YakuPointCalculator();
        int unitCount = 0;
        for (String[] row : lines) {
            if (!row[0].equals("U")) continue;
            List<Integer> ids = ids(row[2]);
            List<Yaku> established = detector.detect(ids);
            List<YakuResult> roles = rolePoints.apply(established);
            equal(ids.size(), Integer.parseInt(row[3]), row[1] + " count");
            equal(cardPoints.calculate(ids), Integer.parseInt(row[4]), row[1] + " card points");
            equal(codes(established), sortedCodes(row[5]), row[1] + " established roles");
            equal(codes(roles.stream().filter(YakuResult::applied).map(YakuResult::yaku).toList()),
                    sortedCodes(row[6]), row[1] + " applied roles");
            equal(rolePoints.total(roles), Integer.parseInt(row[7]), row[1] + " role points");
            unitCount++;
        }
        equal(unitCount, 41, "All role fixtures were executed");

        Map<String, List<String[]>> rounds = group(lines, "R");
        for (var fixture : rounds.entrySet()) {
            List<String[]> rows = fixture.getValue();
            RoundInput input = input(rows, 6);
            RoundResult actual = calculator.calculate(input, context);
            equal(actual.gameId(), input.gameId(), "game ID");
            equal(actual.roundNo(), input.roundNo(), "round number");
            equal(actual.results().size(), 3, "result count");
            equal(actual.results().stream().map(PlayerScore::seatNo).toList(), List.of(1, 2, 3), "seat order");
            for (String[] row : rows) {
                PlayerScore score = actual.results().stream()
                        .filter(value -> value.playerId() == Long.parseLong(row[4])).findFirst().orElseThrow();
                equal(score.seatNo(), Integer.parseInt(row[5]), fixture.getKey() + " seat");
                equal(score.cardCount(), Integer.parseInt(row[7]), fixture.getKey() + " count");
                equal(score.cardPoints(), Integer.parseInt(row[8]), fixture.getKey() + " card points");
                equal(codes(score.establishedYaku()), sortedCodes(row[9]), fixture.getKey() + " established roles");
                equal(codes(score.appliedYaku()), sortedCodes(row[10]), fixture.getKey() + " applied roles");
                equal(score.yakuPoints(), Integer.parseInt(row[11]), fixture.getKey() + " role points");
                equal(score.roundScore(), Integer.parseInt(row[12]), fixture.getKey() + " score");
                equal(actual.highestScorers().contains(new Participant(score.playerId(), score.seatNo())),
                        Boolean.parseBoolean(row[13]), fixture.getKey() + " highest scorer");
            }
            equal(actual.results().stream().mapToInt(PlayerScore::roundScore).sum(), 0, "zero sum");
            equal(calculator.calculate(input, context), actual, "repeatability");
        }
        equal(rounds.size(), 4, "All complete round fixtures were executed");
        Map<String, List<String[]>> invalid = group(lines, "I");
        for (var fixture : invalid.entrySet()) {
            rejects(() -> calculator.calculate(input(fixture.getValue(), 5), context), fixture.getKey());
        }
        equal(invalid.size(), 8, "All typed invalid round fixtures were executed");

        RoundInput baseline = input(rounds.get("baseline"), 6);
        rejects(() -> calculator.calculate(baseline, new RoundContext(101, 12, seats)), "different game");
        Map<Long, Integer> sameSeat = new HashMap<>(seats);
        sameSeat.put(18L, 1);
        rejects(() -> calculator.calculate(baseline, new RoundContext(100, 12, sameSeat)), "same seat");
        rejects(() -> detector.detect(List.of(1, 1)), "duplicate in a single-player role check");
        rejects(() -> cardPoints.calculate(List.of(49)), "unknown card in a single-player point check");
        rejects(() -> rolePoints.apply(List.of(Yaku.NOMI, Yaku.NOMI)), "duplicate established role");
        List<Card> missingMaster = new ArrayList<>(master.cards());
        missingMaster.removeLast();
        rejects(() -> new CardMaster(missingMaster), "incomplete master");
        List<Card> duplicateMaster = new ArrayList<>(master.cards());
        duplicateMaster.set(47, duplicateMaster.getFirst());
        rejects(() -> new CardMaster(duplicateMaster), "duplicate master");
        List<Integer> mutable = new ArrayList<>(List.of(1));
        PlayerCards snapshot = new PlayerCards(17, mutable);
        mutable.add(9);
        equal(snapshot.cardIds(), List.of(1), "input snapshot");
        Map<Long, Integer> substituteSeats = new HashMap<>(seats);
        substituteSeats.put(20L, 2);
        List<PlayerCards> substituted = baseline.capturedCards().stream()
                .map(player -> player.playerId() == 18 ? new PlayerCards(20, player.cardIds()) : player).toList();
        equal(calculator.calculate(new RoundInput(100, 1, substituted), new RoundContext(100, 12, substituteSeats))
                .results().stream().map(PlayerScore::roundScore).toList(), List.of(140, -135, -5), "substitute membership");
        System.out.printf("PASS: %d role fixtures, %d complete rounds, %d invalid rounds, 9 additional checks%n",
                unitCount, rounds.size(), invalid.size());
        System.out.println("No database or application screen was used. Production JSON parsing is not covered.");
    }

    private static Map<String, List<String[]>> group(List<String[]> rows, String type) {
        return rows.stream().filter(row -> row[0].equals(type)).collect(Collectors.groupingBy(
                row -> row[1], LinkedHashMap::new, Collectors.toList()));
    }

    private static RoundInput input(List<String[]> rows, int cardsColumn) {
        String[] first = rows.getFirst();
        return new RoundInput(Long.parseLong(first[2]), Integer.parseInt(first[3]), rows.stream()
                .map(row -> new PlayerCards(Long.parseLong(row[4]), ids(row[cardsColumn]))).toList());
    }

    private static List<Integer> ids(String text) {
        return text.isEmpty() ? List.of() : Arrays.stream(text.split(",")).map(Integer::valueOf).toList();
    }

    private static List<String> codes(List<Yaku> roles) {
        return roles.stream().map(Enum::name).sorted().toList();
    }

    private static List<String> sortedCodes(String text) {
        return text.isEmpty() ? List.of() : Arrays.stream(text.split(",")).sorted().toList();
    }

    private static void equal(Object actual, Object expected, String description) {
        if (!Objects.equals(actual, expected)) {
            throw new AssertionError(description + ": expected " + expected + ", got " + actual);
        }
    }

    private static void rejects(Runnable action, String description) {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("Invalid input accepted: " + description);
    }
}
