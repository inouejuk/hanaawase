package jp.hanaawase.scoring;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.stream.IntStream;
import jp.hanaawase.io.CsvCardMasterReader;
import jp.hanaawase.scoring.ScoreModels.Participant;
import jp.hanaawase.scoring.ScoreModels.PlayerCards;
import jp.hanaawase.scoring.ScoreModels.PlayerScore;
import jp.hanaawase.scoring.ScoreModels.RoundContext;
import jp.hanaawase.scoring.ScoreModels.RoundInput;
import jp.hanaawase.scoring.ScoreModels.RoundResult;

/** STEP 4: boundary, exhaustive-combination, mutation, and invariant tests. */
public final class ScoringContractVerification {
    private static final long SEED = 20261130L;
    private static final List<Integer> DECK = IntStream.rangeClosed(1, 48).boxed().toList();
    private static final RoundContext CONTEXT = new RoundContext(100, 12, Map.of(17L, 1, 18L, 2, 19L, 3));
    private final CardMaster master;
    private final RoundCalculator rounds;
    private final YakuDetector detector;
    private final YakuPointCalculator points = new YakuPointCalculator();
    private int count;

    private ScoringContractVerification(CardMaster master) {
        this.master = master;
        rounds = new RoundCalculator(master);
        detector = new YakuDetector(master);
    }

    public static void main(String[] args) throws Exception {
        var suite = new ScoringContractVerification(CsvCardMasterReader.read(Path.of(args[0])));
        suite.section("Each required card and unrelated extra cards", suite::requiredCards);
        suite.section("All ribbon subsets, with and without willow", suite::ribbonCombinations);
        suite.section("Light/uguisu and drinking combinations", suite::lightAndDrinkCombinations);
        suite.section("Overlap exclusions independent of role order", suite::overlapOrder);
        suite.section("Missing, duplicated, extra, and unknown cards", suite::invalidDecks);
        suite.section("Master consistency", suite::invalidMasters);
        suite.section("Game, player, and round boundaries", suite::inputBoundaries);
        suite.section("1000 deterministic partitions and 2000 transformations", suite::generatedRounds);
        suite.section("CSV reader boundaries", () -> suite.csvBoundaries(Path.of(args[0]), Path.of(args[1])));
        System.out.printf("STEP 4 PASS: %d cases; seed=%d; no database or screen used.%n", suite.count, SEED);
    }

    // These minimal examples and point values are fixed acceptance data from F-07,
    // not values read from the production enum's private card definitions.
    private record RoleExample(Yaku role, int points, List<Integer> cards) { }

    private void requiredCards() {
        List<RoleExample> examples = List.of(
                new RoleExample(Yaku.GOKO, 200, List.of(1, 9, 29, 41, 45)),
                new RoleExample(Yaku.SHIKO, 60, List.of(1, 9, 29, 45)),
                new RoleExample(Yaku.AKATAN, 40, List.of(2, 6, 10)),
                new RoleExample(Yaku.AOTAN, 40, List.of(22, 34, 38)),
                new RoleExample(Yaku.NANATAN, 40, List.of(2, 6, 10, 14, 18, 22, 26)),
                new RoleExample(Yaku.ROKUTAN, 30, List.of(2, 6, 10, 14, 18, 22)),
                new RoleExample(Yaku.OMOTE_SUGAWARA, 30, List.of(1, 5, 9)),
                new RoleExample(Yaku.NOMI, 30, List.of(9, 29, 33)),
                new RoleExample(Yaku.MATSUKIRI_BOZU, 20, List.of(1, 29, 45)),
                new RoleExample(Yaku.INOSHIKACHO, 20, List.of(21, 25, 37)),
                new RoleExample(Yaku.HANAMI, 20, List.of(9, 33)),
                new RoleExample(Yaku.TSUKIMI, 20, List.of(29, 33)),
                new RoleExample(Yaku.KUSA, 20, List.of(14, 18, 26)),
                new RoleExample(Yaku.FUJISHIMA, 20, List.of(13, 14, 15, 16)),
                new RoleExample(Yaku.KIRISHIMA, 20, List.of(45, 46, 47, 48)),
                new RoleExample(Yaku.AMESHIMA, 20, List.of(41, 42, 43, 44)));
        equal(examples.size(), 16, "role coverage");
        for (RoleExample example : examples) {
            check(example.role() + " minimal", () -> {
                equal(example.role().points(), example.points(), "specified point value");
                equal(detector.detect(example.cards()).contains(example.role()), true, "minimal role present");
            });
            for (int missing : example.cards()) {
                check(example.role() + " missing " + missing, () -> {
                    var ids = new ArrayList<>(example.cards());
                    ids.remove(Integer.valueOf(missing));
                    equal(detector.detect(ids).contains(example.role()), false, "each required card matters");
                });
            }
            for (int extra : DECK) {
                if (example.cards().contains(extra)) continue;
                check(example.role() + " plus " + extra, () -> {
                    var ids = new ArrayList<>(example.cards());
                    ids.add(extra);
                    equal(detector.detect(ids).stream().filter(role -> role == example.role()).count(), 1L,
                            "extra cards preserve exactly one established role");
                });
            }
        }
    }

    private void ribbonCombinations() {
        List<Integer> ribbons = List.of(2, 6, 10, 14, 18, 22, 26, 34, 38);
        for (int mask = 0; mask < 512; mask++) {
            for (int willow = 0; willow <= 1; willow++) {
                final int pattern = mask;
                final boolean addWillow = willow == 1;
                check("ribbon mask=" + mask + " willow=" + willow, () -> {
                    var ids = subset(ribbons, pattern);
                    if (addWillow) ids.add(43);
                    Set<Yaku> established = EnumSet.noneOf(Yaku.class);
                    Set<Yaku> applied = EnumSet.noneOf(Yaku.class);
                    int expectedPoints = 0;
                    if ((pattern & 7) == 7) { established.add(Yaku.AKATAN); expectedPoints += 40; }
                    if ((pattern & 416) == 416) { established.add(Yaku.AOTAN); expectedPoints += 40; }
                    if ((pattern & 88) == 88) { established.add(Yaku.KUSA); expectedPoints += 20; }
                    applied.addAll(established);
                    int eligibleCount = Integer.bitCount(pattern);
                    if (eligibleCount >= 6) established.add(Yaku.ROKUTAN);
                    if (eligibleCount >= 7) {
                        established.add(Yaku.NANATAN);
                        applied.add(Yaku.NANATAN);
                        expectedPoints += 40;
                    } else if (eligibleCount == 6) {
                        applied.add(Yaku.ROKUTAN);
                        expectedPoints += 30;
                    }
                    assertRoles(ids, established, applied, expectedPoints);
                });
            }
        }
    }

    private void lightAndDrinkCombinations() {
        for (int mask = 0; mask < 64; mask++) {
            final int pattern = mask;
            check("lights/uguisu mask=" + mask, () -> {
                Set<Yaku> established = EnumSet.noneOf(Yaku.class);
                Set<Yaku> applied = EnumSet.noneOf(Yaku.class);
                int expected = 0;
                boolean five = (pattern & 31) == 31;
                boolean four = (pattern & 23) == 23;
                if (five) { established.add(Yaku.GOKO); applied.add(Yaku.GOKO); expected += 200; }
                if (four) {
                    established.add(Yaku.SHIKO);
                    if (!five) { applied.add(Yaku.SHIKO); expected += 60; }
                }
                if ((pattern & 35) == 35) {
                    established.add(Yaku.OMOTE_SUGAWARA);
                    if (!four) { applied.add(Yaku.OMOTE_SUGAWARA); expected += 30; }
                }
                if ((pattern & 21) == 21) {
                    established.add(Yaku.MATSUKIRI_BOZU);
                    applied.add(Yaku.MATSUKIRI_BOZU);
                    expected += 20;
                }
                assertRoles(subset(List.of(1, 9, 29, 41, 45, 5), pattern), established, applied, expected);
            });
        }
        for (int mask = 0; mask < 8; mask++) {
            final int pattern = mask;
            check("drinking mask=" + mask, () -> {
                Set<Yaku> established = EnumSet.noneOf(Yaku.class);
                Set<Yaku> applied = EnumSet.noneOf(Yaku.class);
                if ((pattern & 5) == 5) established.add(Yaku.HANAMI);
                if ((pattern & 6) == 6) established.add(Yaku.TSUKIMI);
                if (pattern == 7) {
                    established.add(Yaku.NOMI);
                    applied.add(Yaku.NOMI);
                } else applied.addAll(established);
                assertRoles(subset(List.of(9, 29, 33), pattern), established, applied,
                        pattern == 7 ? 30 : applied.size() * 20);
            });
        }
    }

    private void overlapOrder() {
        Set<Yaku> excluded = EnumSet.of(Yaku.SHIKO, Yaku.ROKUTAN, Yaku.OMOTE_SUGAWARA, Yaku.HANAMI, Yaku.TSUKIMI);
        List<YakuResult> expected = List.of(Yaku.values()).stream()
                .map(role -> new YakuResult(role, !excluded.contains(role))).toList();
        for (int offset = 0; offset < 16; offset++) {
            for (int reversed = 0; reversed <= 1; reversed++) {
                var roles = new ArrayList<>(List.of(Yaku.values()));
                Collections.rotate(roles, offset);
                if (reversed == 1) Collections.reverse(roles);
                check("all overlaps offset=" + offset + " reversed=" + reversed, () -> {
                    equal(points.apply(roles), expected, "all 16 established roles and their exclusion flags");
                    equal(points.total(points.apply(roles)), 470, "only 11 roles are applied");
                });
            }
        }
    }

    private void invalidDecks() {
        for (int id : DECK) {
            check("missing card=" + id, () -> {
                var deck = new ArrayList<>(DECK);
                deck.remove(Integer.valueOf(id));
                rejects(() -> rounds.calculate(fromDeck(deck), CONTEXT));
            });
            for (int replacement : DECK) {
                if (replacement == id) continue;
                check("48 entries but " + id + " replaced by " + replacement, () -> {
                    var deck = new ArrayList<>(DECK);
                    deck.set(id - 1, replacement);
                    // Still 48 entries; both within-player and cross-player duplicates are covered.
                    rejects(() -> rounds.calculate(fromDeck(deck), CONTEXT));
                });
            }
            for (int unknown : List.of(-1, 0, 49, Integer.MAX_VALUE)) {
                check("unknown card=" + unknown + " replacing " + id, () -> {
                    var deck = new ArrayList<>(DECK);
                    deck.set(id - 1, unknown);
                    rejects(() -> rounds.calculate(fromDeck(deck), CONTEXT));
                });
            }
            check("49 entries extra=" + id, () -> {
                var deck = new ArrayList<>(DECK);
                deck.add(id);
                rejects(() -> rounds.calculate(fromDeck(deck), CONTEXT));
            });
        }
    }

    private void invalidMasters() {
        for (int index = 0; index < 48; index++) {
            final int position = index;
            Card original = master.cards().get(index);
            check("master missing " + original.id(), () -> {
                var cards = new ArrayList<>(master.cards());
                cards.remove(position);
                rejects(() -> new CardMaster(cards));
            });
            check("master duplicate " + original.id(), () -> {
                var cards = new ArrayList<>(master.cards());
                cards.set(position, cards.get((position + 1) % 48));
                rejects(() -> new CardMaster(cards));
            });
            check("master wrong month " + original.id(), () -> {
                var cards = new ArrayList<>(master.cards());
                cards.set(position, new Card(original.id(), original.month() % 12 + 1, original.name(),
                        original.type(), original.points(), original.imagePath()));
                rejects(() -> new CardMaster(cards));
            });
            check("master wrong type " + original.id(), () -> {
                var cards = new ArrayList<>(master.cards());
                CardType type = CardType.values()[(original.type().ordinal() + 1) % 4];
                cards.set(position, new Card(original.id(), original.month(), original.name(),
                        type, type.points(), original.imagePath()));
                rejects(() -> new CardMaster(cards));
            });
            check("master wrong path " + original.id(), () -> {
                var cards = new ArrayList<>(master.cards());
                cards.set(position, new Card(original.id(), original.month(), original.name(),
                        original.type(), original.points(), "cards/wrong.png"));
                rejects(() -> new CardMaster(cards));
            });
            check("master type/points mismatch " + original.id(), () -> rejects(() -> new Card(original.id(),
                    original.month(), original.name(), original.type(), original.points() + 1, original.imagePath())));
        }
        check("master source order irrelevant", () -> {
            var cards = new ArrayList<>(master.cards());
            Collections.reverse(cards);
            equal(new CardMaster(cards).cards(), master.cards(), "sorted master");
        });
    }

    private void inputBoundaries() {
        RoundInput baseline = fromDeck(DECK);
        for (int planned : List.of(3, 6, 9, 12)) {
            var context = new RoundContext(100, planned, CONTEXT.seatByPlayer());
            for (int valid : List.of(1, planned)) {
                check("round=" + valid + " within planned=" + planned, () -> equal(
                        rounds.calculate(new RoundInput(100, valid, baseline.capturedCards()), context).results(),
                        rounds.calculate(baseline, CONTEXT).results(), "round count does not change the score"));
            }
            for (int invalid : List.of(-1, 0, planned + 1)) {
                check("round=" + invalid + " outside planned=" + planned, () -> rejects(() ->
                        rounds.calculate(new RoundInput(100, invalid, baseline.capturedCards()), context)));
            }
        }
        check("no players", () -> rejects(() -> rounds.calculate(new RoundInput(100, 1, List.of()), CONTEXT)));
        check("four players", () -> {
            var players = new ArrayList<>(baseline.capturedCards());
            players.add(new PlayerCards(20, List.of()));
            var seats = new HashMap<>(CONTEXT.seatByPlayer());
            seats.put(20L, 3);
            rejects(() -> rounds.calculate(new RoundInput(100, 1, players), new RoundContext(100, 12, seats)));
        });
        check("large player IDs", () -> {
            var input = new RoundInput(100, 1, List.of(new PlayerCards(Long.MAX_VALUE, DECK.subList(0, 16)),
                    baseline.capturedCards().get(1), baseline.capturedCards().get(2)));
            var context = new RoundContext(100, 12, Map.of(Long.MAX_VALUE, 1, 18L, 2, 19L, 3));
            equal(rounds.calculate(input, context).results().getFirst().playerId(), Long.MAX_VALUE, "ID is not truncated");
        });
    }

    private void generatedRounds() {
        Random random = new Random(SEED);
        int[] chaffOwnerCounts = new int[3];
        for (int example = 0; example < 1000; example++) {
            var deck = new ArrayList<>(DECK);
            Collections.shuffle(deck, random);
            int first = random.nextInt(49);
            int second = random.nextInt(49);
            int left = Math.min(first, second);
            int right = Math.max(first, second);
            if (example % 10 == 0) { left = 48; right = 48; }
            var groups = List.of(new ArrayList<>(deck.subList(0, left)),
                    new ArrayList<>(deck.subList(left, right)), new ArrayList<>(deck.subList(right, 48)));
            RoundInput input = fromGroups(groups, example % 12 + 1);
            RoundResult original = rounds.calculate(input, CONTEXT);
            check("partition=" + example, () -> assertRound(input, original));
            var reorderedPlayers = new ArrayList<PlayerCards>();
            for (PlayerCards player : input.capturedCards()) {
                var ids = new ArrayList<>(player.cardIds());
                Collections.shuffle(ids, random);
                reorderedPlayers.add(new PlayerCards(player.playerId(), ids));
            }
            Collections.shuffle(reorderedPlayers, random);
            check("reorder partition=" + example, () -> equal(rounds.calculate(
                    new RoundInput(100, input.roundNo(), reorderedPlayers), CONTEXT), original, "input order independence"));

            // Card 3 is a 1-point pine chaff: no accepted role depends on it.
            // Moving it must transfer exactly one score point and preserve every role.
            int owner = IntStream.range(0, 3).filter(i -> groups.get(i).contains(3)).findFirst().orElseThrow();
            chaffOwnerCounts[owner]++;
            int receiver = (owner + 1) % 3;
            groups.get(owner).remove(Integer.valueOf(3));
            groups.get(receiver).add(3);
            RoundInput transferredInput = fromGroups(groups, input.roundNo());
            check("transfer chaff partition=" + example, () -> {
                RoundResult transferred = rounds.calculate(transferredInput, CONTEXT);
                assertRound(transferredInput, transferred);
                for (int seat = 0; seat < 3; seat++) {
                    PlayerScore before = original.results().get(seat);
                    PlayerScore after = transferred.results().get(seat);
                    int delta = seat == owner ? -1 : seat == receiver ? 1 : 0;
                    equal(after.yakuResults(), before.yakuResults(), "chaff does not change roles");
                    equal(after.roundScore(), before.roundScore() + delta, "individual score transfer");
                }
            });
        }
        for (int owners : chaffOwnerCounts) {
            if (owners == 0) throw new AssertionError("Generated rounds must cover chaff in all seats");
        }
    }

    private void csvBoundaries(Path source, Path workspace) throws IOException {
        Files.createDirectories(workspace);
        String csv = Files.readString(source, StandardCharsets.UTF_8);
        // The repository CSV already has a BOM. Build both variants from a BOM-free body.
        if (csv.startsWith("\uFEFF")) csv = csv.substring(1);
        var invalid = new java.util.LinkedHashMap<String, String>();
        invalid.put("empty", "");
        invalid.put("header", csv.replace("card_id,month", "id,month"));
        invalid.put("extra-column", csv.replace("1,1,松に鶴,光札,20,cards/01.png", "1,1,松に鶴,光札,20,cards/01.png,extra"));
        invalid.put("non-numeric-id", csv.replace("1,1,松に鶴", "one,1,松に鶴"));
        invalid.put("unknown-type", csv.replace("松に鶴,光札", "松に鶴,不明"));
        invalid.put("quoted-name", csv.replace("松に鶴", "\"松に鶴\""));
        invalid.put("blank-line", csv + "\n\n");
        for (var entry : invalid.entrySet()) {
            Path fixture = workspace.resolve(entry.getKey() + ".csv");
            Files.writeString(fixture, entry.getValue(), StandardCharsets.UTF_8);
            check("CSV " + entry.getKey(), () -> rejects(() -> CsvCardMasterReader.read(fixture)));
        }
        Path bom = workspace.resolve("bom.csv");
        Files.writeString(bom, "\uFEFF" + csv, StandardCharsets.UTF_8);
        check("CSV UTF-8 BOM", () -> equal(CsvCardMasterReader.read(bom).cards(), master.cards(), "BOM accepted"));
        Path plain = workspace.resolve("plain.csv");
        Files.writeString(plain, csv, StandardCharsets.UTF_8);
        check("CSV UTF-8 without BOM", () -> equal(CsvCardMasterReader.read(plain).cards(), master.cards(), "plain UTF-8 accepted"));
        check("CSV I/O failure", () -> {
            try {
                CsvCardMasterReader.read(workspace);
            } catch (IOException expected) {
                return;
            }
            throw new AssertionError("Directory cannot be read as a master CSV");
        });
    }

    private void assertRound(RoundInput input, RoundResult result) {
        equal(result.results().size(), 3, "three results");
        equal(result.results().stream().map(PlayerScore::seatNo).toList(), List.of(1, 2, 3), "seat order");
        equal(result.results().stream().mapToInt(PlayerScore::cardCount).sum(), 48, "all 48 cards");
        equal(result.results().stream().mapToInt(PlayerScore::cardPoints).sum(), 264, "card total");
        equal(result.results().stream().mapToInt(PlayerScore::roundScore).sum(), 0, "zero sum");
        int totalRolePoints = result.results().stream().mapToInt(PlayerScore::yakuPoints).sum();
        for (PlayerScore score : result.results()) {
            PlayerCards player = input.capturedCards().stream().filter(p -> p.playerId() == score.playerId())
                    .findFirst().orElseThrow();
            int expectedCards = player.cardIds().stream().mapToInt(ScoringContractVerification::referenceCardPoints).sum();
            equal(score.cardPoints(), expectedCards, "individual card points from fixed ID values");
            equal(score.cardCount(), player.cardIds().size(), "individual card count");
            equal(score.roundScore(), expectedCards - 88 + 3 * score.yakuPoints() - totalRolePoints,
                    "individual score, not just sum");
            equal(new HashSet<>(score.establishedYaku()).size(), score.establishedYaku().size(), "no duplicated role");
            equal(score.yakuResults().stream().filter(YakuResult::applied).mapToInt(r -> r.yaku().points()).sum(),
                    score.yakuPoints(), "individual role total");
        }
        int maximum = result.results().stream().mapToInt(PlayerScore::roundScore).max().orElseThrow();
        equal(result.highestScorers(), result.results().stream().filter(p -> p.roundScore() == maximum)
                .map(p -> new Participant(p.playerId(), p.seatNo())).toList(), "all highest scorers");
    }

    private static int referenceCardPoints(int id) {
        return switch (id) {
            case 1, 9, 29, 41, 45 -> 20;
            case 5, 13, 17, 21, 25, 30, 33, 37, 42 -> 10;
            case 2, 6, 10, 14, 18, 22, 26, 34, 38, 43 -> 5;
            default -> 1;
        };
    }

    private void assertRoles(List<Integer> ids, Set<Yaku> established, Set<Yaku> applied, int expectedPoints) {
        List<Yaku> detected = detector.detect(ids);
        equal(new HashSet<>(detected), established, "established role set");
        equal(detected.size(), established.size(), "roles counted once");
        List<YakuResult> results = points.apply(detected);
        equal(new HashSet<>(results.stream().filter(YakuResult::applied).map(YakuResult::yaku).toList()),
                applied, "applied role set");
        equal(results.size(), established.size(), "excluded roles retained");
        equal(points.total(results), expectedPoints, "specified role total");
    }

    private static ArrayList<Integer> subset(List<Integer> source, int mask) {
        var result = new ArrayList<Integer>();
        for (int index = 0; index < source.size(); index++) {
            if ((mask & (1 << index)) != 0) result.add(source.get(index));
        }
        return result;
    }

    private static RoundInput fromDeck(List<Integer> deck) {
        return fromGroups(List.of(deck.subList(0, 16), deck.subList(16, 32), deck.subList(32, deck.size())), 1);
    }

    private static RoundInput fromGroups(List<? extends List<Integer>> groups, int roundNo) {
        return new RoundInput(100, roundNo, IntStream.range(0, 3)
                .mapToObj(i -> new PlayerCards(17L + i, groups.get(i))).toList());
    }

    private void section(String name, CheckedAction action) throws Exception {
        int before = count;
        action.run();
        System.out.printf("PASS %s: %d cases%n", name, count - before);
    }

    private void check(String name, CheckedAction action) {
        try {
            action.run();
            count++;
        } catch (Exception | AssertionError failure) {
            throw new AssertionError("Case failed: " + name, failure);
        }
    }

    private static void equal(Object actual, Object expected, String description) {
        if (!Objects.equals(actual, expected)) {
            throw new AssertionError(description + ": expected " + expected + ", got " + actual);
        }
    }

    private static void rejects(CheckedAction action) throws Exception {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("Invalid input was accepted");
    }

    @FunctionalInterface
    private interface CheckedAction { void run() throws Exception; }
}
