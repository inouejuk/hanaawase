package jp.hanaawase.web.application;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import jp.hanaawase.io.CsvCardMasterReader;
import jp.hanaawase.scoring.CardMaster;
import jp.hanaawase.scoring.RoundCalculator;
import jp.hanaawase.scoring.ScoreModels.PlayerScore;
import jp.hanaawase.scoring.ScoreModels.RoundContext;
import jp.hanaawase.scoring.Yaku;
import jp.hanaawase.scoring.YakuResult;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static jp.hanaawase.scoring.Yaku.*;
import static jp.hanaawase.web.application.InputModels.*;
import static org.assertj.core.api.Assertions.*;

/** P2-C70/71. Exercise the shared selection and S05 handoff in memory, with no save operation. */
class CardCandidateExchangeTest {
    private static final List<Long> PLAYERS = List.of(17L, 19L, 18L);
    private static final RoundContext CONTEXT = new RoundContext(100, 12, Map.of(17L, 1, 19L, 2, 18L, 3));
    private final CardMaster master;
    private final RoundCalculator calculator;

    CardCandidateExchangeTest() throws IOException {
        master = CsvCardMasterReader.read(Path.of("hanafuda_cards.csv"));
        calculator = new RoundCalculator(master);
    }

    record Expected(int cardPoints, int yakuPoints, int score, Set<Yaku> applied, Set<Yaku> excluded) {
        Expected(int cardPoints, int score) { this(cardPoints, 0, score, Set.of(), Set.of()); }

        void check(PlayerScore actual) {
            assertThat(actual.cardPoints()).isEqualTo(cardPoints);
            assertThat(actual.yakuPoints()).isEqualTo(yakuPoints);
            assertThat(actual.roundScore()).isEqualTo(score);
            assertThat(actual.appliedYaku()).containsExactlyInAnyOrderElementsOf(applied);
            assertThat(actual.yakuResults()).filteredOn(result -> !result.applied())
                    .extracting(YakuResult::yaku).containsExactlyInAnyOrderElementsOf(excluded);
        }
    }

    // Fixed before exchange, from Phase1 requirements §6. No expected score comes from the calculator.
    // P2 test cases §5: two pairs in the selected month, all 44 other cards in the remaining seat.
    private record Split(int month, Expected first, Expected second, Expected other) { }
    private static final Set<Yaku> ALL_EXCLUSIONS = Set.of(SHIKO, ROKUTAN, OMOTE_SUGAWARA, HANAMI, TSUKIMI);
    private static final List<Split> SPLITS = List.of(
            new Split(1, new Expected(21, -277), new Expected(6, -292), new Expected(237, 210, 569,
                    Set.of(AOTAN, NANATAN, NOMI, INOSHIKACHO, KUSA, FUJISHIMA, KIRISHIMA, AMESHIMA),
                    Set.of(ROKUTAN, HANAMI, TSUKIMI))),
            new Split(2, new Expected(11, -507), new Expected(6, -512), new Expected(247, 430, 1019,
                    Set.of(GOKO, AOTAN, NANATAN, NOMI, MATSUKIRI_BOZU, INOSHIKACHO, KUSA, FUJISHIMA, KIRISHIMA, AMESHIMA),
                    Set.of(SHIKO, ROKUTAN, HANAMI, TSUKIMI))),
            new Split(3, new Expected(21, -287), new Expected(6, -302), new Expected(237, 220, 589,
                    Set.of(AOTAN, NANATAN, MATSUKIRI_BOZU, INOSHIKACHO, TSUKIMI, KUSA, FUJISHIMA, KIRISHIMA, AMESHIMA),
                    Set.of(ROKUTAN))),
            new Split(4, new Expected(11, -507), new Expected(6, -512), new Expected(247, 430, 1019,
                    Set.of(GOKO, AKATAN, AOTAN, NANATAN, NOMI, MATSUKIRI_BOZU, INOSHIKACHO, KIRISHIMA, AMESHIMA),
                    ALL_EXCLUSIONS)),
            new Split(5, new Expected(11, -527), new Expected(6, -532), new Expected(247, 450, 1059,
                    Set.of(GOKO, AKATAN, AOTAN, NANATAN, NOMI, MATSUKIRI_BOZU, INOSHIKACHO, FUJISHIMA, KIRISHIMA, AMESHIMA),
                    ALL_EXCLUSIONS)),
            new Split(6, new Expected(11, -487), new Expected(6, -492), new Expected(247, 410, 979,
                    Set.of(GOKO, AKATAN, NANATAN, NOMI, MATSUKIRI_BOZU, KUSA, FUJISHIMA, KIRISHIMA, AMESHIMA),
                    ALL_EXCLUSIONS)),
            new Split(7, new Expected(11, -507), new Expected(6, -512), new Expected(247, 430, 1019,
                    Set.of(GOKO, AKATAN, AOTAN, NANATAN, NOMI, MATSUKIRI_BOZU, FUJISHIMA, KIRISHIMA, AMESHIMA),
                    ALL_EXCLUSIONS)),
            new Split(8, new Expected(21, -337), new Expected(11, -347), new Expected(232, 270, 684,
                    Set.of(AKATAN, AOTAN, NANATAN, OMOTE_SUGAWARA, INOSHIKACHO, HANAMI, KUSA, FUJISHIMA, KIRISHIMA, AMESHIMA),
                    Set.of(ROKUTAN))),
            new Split(9, new Expected(11, -477), new Expected(6, -482), new Expected(247, 400, 959,
                    Set.of(GOKO, AKATAN, NANATAN, MATSUKIRI_BOZU, INOSHIKACHO, KUSA, FUJISHIMA, KIRISHIMA, AMESHIMA),
                    Set.of(SHIKO, ROKUTAN, OMOTE_SUGAWARA))),
            new Split(10, new Expected(11, -487), new Expected(6, -492), new Expected(247, 410, 979,
                    Set.of(GOKO, AKATAN, NANATAN, NOMI, MATSUKIRI_BOZU, KUSA, FUJISHIMA, KIRISHIMA, AMESHIMA),
                    ALL_EXCLUSIONS)),
            new Split(12, new Expected(21, -327), new Expected(2, -346), new Expected(241, 260, 673,
                    Set.of(AKATAN, AOTAN, NANATAN, OMOTE_SUGAWARA, NOMI, INOSHIKACHO, KUSA, FUJISHIMA, AMESHIMA),
                    Set.of(ROKUTAN, HANAMI, TSUKIMI))));

    record Hand(List<Integer> ids, Expected points) { }

    @FunctionalInterface interface Check {
        void verify(Mode mode, Hand a, Hand b, Hand c) throws Exception;
    }

    @TestFactory List<DynamicTest> allPermutationsAtTheConfirmedInputBoundary() {
        assertThat(Yaku.values()).hasSize(16);
        var tests = permutations(List.of(Mode.values()), this::verify);
        assertThat(tests).hasSize(204);
        return tests;
    }

    // Reuse exactly the same cases and independent expectations at the NEW save boundary.
    static List<DynamicTest> permutations(List<Mode> modes, Check check) {
        var tests = new ArrayList<DynamicTest>();
        for (Mode mode : modes) for (var split : SPLITS) {
            int last = split.month() * 4;
            var remaining = IntStream.rangeClosed(1, 48).filter(id -> id <= last - 4 || id > last).boxed().toList();
            // The first pair always includes the first card of the month. In December
            // the second pair consists of two candidates, so permute all three IDs.
            var permutations = split.month() == 12
                    ? List.of(List.of(46,47,48), List.of(46,48,47), List.of(47,46,48),
                              List.of(47,48,46), List.of(48,46,47), List.of(48,47,46))
                    : List.of(List.of(last - 1, last - 2, last), List.of(last, last - 2, last - 1));
            for (var p : permutations) {
                var x = new Hand(List.of(last - 3, p.get(0)), split.first());
                var y = new Hand(List.of(p.get(1), p.get(2)), split.second());
                var rest = new Hand(remaining, split.other());
                String name = mode + " month=" + split.month() + " order=" + p;
                tests.add(DynamicTest.dynamicTest("P2-C70-01 AB " + name, () -> check.verify(mode, x, y, rest)));
                tests.add(DynamicTest.dynamicTest("P2-C70-01 AC " + name, () -> check.verify(mode, x, rest, y)));
                tests.add(DynamicTest.dynamicTest("P2-C70-01 BC " + name, () -> check.verify(mode, rest, x, y)));
                if (split.month() != 4 && split.month() != 12) continue;
                boolean fuji = split.month() == 4;
                var island = new Hand(List.of(last - 3, p.get(0), p.get(1), p.get(2)), fuji
                        ? new Expected(17, 20, -461, Set.of(FUJISHIMA), Set.of())
                        : new Expected(23, 20, -285, Set.of(KIRISHIMA), Set.of()));
                var empty = new Hand(List.of(), new Expected(0, fuji ? -538 : -368));
                var other = new Hand(remaining, new Expected(rest.points().cardPoints(), rest.points().yakuPoints(),
                        fuji ? 999 : 653, rest.points().applied(), rest.points().excluded()));
                tests.add(DynamicTest.dynamicTest("P2-C70-02 A " + name, () -> check.verify(mode, island, empty, other)));
                tests.add(DynamicTest.dynamicTest("P2-C70-02 B " + name, () -> check.verify(mode, empty, island, other)));
                tests.add(DynamicTest.dynamicTest("P2-C70-02 C " + name, () -> check.verify(mode, empty, other, island)));
            }
        }
        return tests;
    }

    private DraftView confirmed(Mode mode, List<Integer> a, List<Integer> b) {
        var input = new Input(PLAYERS, a, b, null, Stage.C_CONFIRMED, 3L, true);
        var seed = new DraftSeed(100, 1, 12, input, new BaseSnapshot("a".repeat(64)),
                new ReturnContext(mode == Mode.NEW ? Screen.S02 : Screen.S11, null, 100L, 1, 0));
        return new DraftView(UUID.randomUUID(), mode, 3, seed, null);
    }

    private void verify(Mode mode, Hand a, Hand b, Hand c) {
        var start = new Input(PLAYERS, List.of(), List.of(), null, Stage.NEW, null, true);
        var first = CardSelection.select(master, start, true, "b", a.ids().stream().map(String::valueOf).toList());
        assertThat(first.destination()).isEqualTo("b");
        var second = CardSelection.select(master, first.input(), false, "c", b.ids().stream().map(String::valueOf).toList());
        assertThat(second.destination()).isEqualTo("c");
        assertThat(second.input().stage()).isEqualTo(Stage.B_VALID);
        assertThat(CardSelection.complement(master, second.input())).containsExactlyInAnyOrderElementsOf(c.ids());
        var draft = confirmed(mode, second.input().aCardIds(), second.input().bCardIds());
        var round = CardSelection.confirmedRound(master, draft);
        var scores = calculator.calculate(round, CONTEXT).results();
        for (int i = 0; i < 3; i++) {
            var expected = List.of(a, b, c).get(i);
            var cards = round.capturedCards().get(i);
            assertThat(cards.playerId()).isEqualTo(PLAYERS.get(i));
            assertThat(cards.cardIds()).containsExactlyInAnyOrderElementsOf(expected.ids());
            for (int count : CardSelection.counts(master, cards.cardIds())) assertThat(count).isIn(0, 2, 4);
            assertThat(scores.get(i).playerId()).isEqualTo(cards.playerId());
            assertThat(scores.get(i).cardCount()).isEqualTo(expected.ids().size());
            expected.points().check(scores.get(i));
        }
    }

    @ParameterizedTest @EnumSource(Mode.class)
    void evenConfirmedFixturesCannotSubstituteAnotherCandidateForAnInvalidId(Mode mode) {
        var a = List.of(1, 3);
        for (var invalid : List.of(List.of(7, 7), List.of(2, 3), List.of(0, 7), List.of(7, 49),
                List.of(7), List.of(5, 6, 7))) {
            for (var bad : List.of(confirmed(mode, a, invalid), confirmed(mode, invalid, a))) {
                assertThatThrownBy(() -> CardSelection.confirmedRound(master, bad))
                        .isInstanceOf(IllegalArgumentException.class);
            }
        }
    }
}
