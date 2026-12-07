package jp.hanaawase.web;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import jp.hanaawase.io.CsvCardMasterReader;
import jp.hanaawase.scoring.RoundCalculator;
import jp.hanaawase.scoring.ScoreModels.*;
import jp.hanaawase.scoring.Yaku;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import static org.assertj.core.api.Assertions.assertThat;

/** Monthly-even calculation fixtures, separate from artificial Phase1 role/partition fixtures.
 * Candidate-ID exchange is not recognition of indistinguishable physical cards or a Web flow.
 */
class Phase1CandidateExchangeTest {
    private static final List<List<Integer>> GROUPS = List.of(List.of(3, 4), List.of(7, 8), List.of(11, 12),
            List.of(15, 16), List.of(19, 20), List.of(23, 24), List.of(27, 28), List.of(31, 32),
            List.of(35, 36), List.of(39, 40), List.of(46, 47, 48));
    private static final RoundContext CONTEXT = new RoundContext(100, 12, Map.of(17L, 1, 18L, 2, 19L, 3));

    @TestFactory
    Stream<DynamicTest> allCandidatePermutationsAcrossAllSeatPairs() throws Exception {
        var calculator = new RoundCalculator(CsvCardMasterReader.read(Path.of("hanafuda_cards.csv")));
        List<DynamicTest> tests = new ArrayList<>();
        for (List<Integer> group : GROUPS) {
            int month = (group.getFirst() - 1) / 4 + 1;
            List<Integer> monthIds = List.of(month * 4 - 3, month * 4 - 2, month * 4 - 1, month * 4);
            for (List<Integer> seats : List.of(List.of(0, 1), List.of(0, 2), List.of(1, 2))) {
                var cards = emptyGroups();
                // Every other month stays wholly in A. This month is a real 2/2 split.
                for (int id = 1; id <= 48; id++) if (!monthIds.contains(id)) cards.get(0).add(id);
                int partner = monthIds.stream().filter(id -> !group.contains(id)).findFirst().orElseThrow();
                cards.get(seats.get(0)).addAll(List.of(group.getFirst(), partner));
                cards.get(seats.get(1)).addAll(monthIds.stream()
                        .filter(id -> id != group.getFirst() && id != partner).toList());
                for (List<Integer> permutation : permutations(group)) {
                    RoundInput before = input(cards);
                    RoundInput after = exchange(before, group, permutation);
                    tests.add(DynamicTest.dynamicTest("P2-C70-01/core group=" + group + " seats=" + seats
                            + " permutation=" + permutation, () -> {
                        assertEvenAndFull(before); assertEvenAndFull(after);
                        var original = calculator.calculate(before, CONTEXT);
                        assertThat(calculator.calculate(after, CONTEXT)).isEqualTo(original);
                        if (month == 4 || month == 12) {
                            Yaku island = month == 4 ? Yaku.FUJISHIMA : Yaku.KIRISHIMA;
                            assertThat(original.results()).allSatisfy(score -> assertThat(score.establishedYaku()).doesNotContain(island));
                        }
                    }));
                }
            }
        }
        assertThat(tests).hasSize(78); // 10 pairs x 3 seat pairs x 2! + 1 triple x 3 x 3!
        return tests.stream();
    }

    @TestFactory
    Stream<DynamicTest> islandEstablishedInEverySeat() throws Exception {
        var calculator = new RoundCalculator(CsvCardMasterReader.read(Path.of("hanafuda_cards.csv")));
        List<DynamicTest> tests = new ArrayList<>();
        for (List<Integer> group : List.of(List.of(15, 16), List.of(46, 47, 48))) {
            int month = (group.getFirst() - 1) / 4 + 1;
            Yaku island = month == 4 ? Yaku.FUJISHIMA : Yaku.KIRISHIMA;
            for (int seat = 0; seat < 3; seat++) {
                int owner = seat;
                var cards = emptyGroups();
                for (int id = 1; id <= 48; id++) cards.get((id - 1) / 4 + 1 == month ? owner : (owner + 1) % 3).add(id);
                for (List<Integer> permutation : permutations(group)) {
                    RoundInput before = input(cards);
                    RoundInput after = exchange(before, group, permutation);
                    tests.add(DynamicTest.dynamicTest("P2-C70-02/core " + island + " owner=" + owner
                            + " permutation=" + permutation, () -> {
                        assertEvenAndFull(before); assertEvenAndFull(after);
                        var original = calculator.calculate(before, CONTEXT);
                        assertThat(original.results().get(owner).establishedYaku()).contains(island);
                        assertThat(calculator.calculate(after, CONTEXT)).isEqualTo(original);
                    }));
                }
            }
        }
        assertThat(tests).hasSize(24);
        return tests.stream();
    }

    private static List<List<Integer>> emptyGroups() {
        return List.of(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
    }

    private static RoundInput input(List<List<Integer>> groups) {
        return new RoundInput(100, 1, List.of(new PlayerCards(17, groups.get(0)),
                new PlayerCards(18, groups.get(1)), new PlayerCards(19, groups.get(2))));
    }

    private static RoundInput exchange(RoundInput input, List<Integer> group, List<Integer> permutation) {
        return new RoundInput(input.gameId(), input.roundNo(), input.capturedCards().stream()
                .map(p -> new PlayerCards(p.playerId(), p.cardIds().stream().map(id -> group.contains(id)
                        ? permutation.get(group.indexOf(id)) : id).toList())).toList());
    }

    private static void assertEvenAndFull(RoundInput input) {
        assertThat(input.capturedCards().stream().flatMap(p -> p.cardIds().stream()).distinct().count()).isEqualTo(48);
        assertThat(input.capturedCards().stream().mapToInt(p -> p.cardIds().size()).sum()).isEqualTo(48);
        for (var player : input.capturedCards()) for (int month = 1; month <= 12; month++) {
            int selected = month;
            assertThat(player.cardIds().stream().filter(id -> (id - 1) / 4 + 1 == selected).count()).isIn(0L, 2L, 4L);
        }
    }

    private static List<List<Integer>> permutations(List<Integer> values) {
        if (values.isEmpty()) return List.of(List.of());
        List<List<Integer>> result = new ArrayList<>();
        for (int value : values) {
            var remaining = new ArrayList<>(values); remaining.remove(Integer.valueOf(value));
            for (List<Integer> tail : permutations(remaining)) {
                var permutation = new ArrayList<Integer>(); permutation.add(value); permutation.addAll(tail);
                result.add(List.copyOf(permutation));
            }
        }
        return result;
    }
}
