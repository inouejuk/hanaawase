package jp.hanaawase.web.application;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;
import jp.hanaawase.io.CsvCardMasterReader;
import jp.hanaawase.scoring.CardMaster;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static jp.hanaawase.web.application.InputModels.*;
import static org.assertj.core.api.Assertions.*;

class CardSelectionTest {
    private static final List<Long> PLAYERS = List.of(3L, 1L, 2L);
    private static final Input EMPTY = new Input(PLAYERS, List.of(), List.of(), null, Stage.NEW, null, true);
    private final CardMaster master;

    CardSelectionTest() throws IOException { master = CsvCardMasterReader.read(Path.of("hanafuda_cards.csv")); }

    private CardSelection.Change next(Input input, boolean a, List<Integer> cards) {
        return CardSelection.select(master, input, a, a ? "b" : "c", cards.stream().map(String::valueOf).toList());
    }

    @ParameterizedTest @ValueSource(ints = {1,2,3,4,5,6,7,8,9,10,11,12})
    void everySubsetForBothSeats(int month) {
        var emptyA = next(EMPTY, true, List.of()).input();
        for (int mask = 0; mask < 16; mask++) {
            int bits = mask;
            var ids = IntStream.range(0, 4).filter(i -> (bits & (1 << i)) != 0)
                    .map(i -> (month - 1) * 4 + i + 1).boxed().toList();
            for (boolean a : List.of(true, false)) {
                var old = a ? EMPTY : emptyA;
                var result = next(old, a, ids);
                assertThat(result.error()).isNull();
                var input = result.input();
                assertThat(CardSelection.displayed(input, a)).isEqualTo(ids);
                if (ids.size() % 2 == 0) {
                    assertThat(result.destination()).isEqualTo(a ? "b" : "c");
                    assertThat(input.stage()).isEqualTo(a ? Stage.A_VALID : Stage.B_VALID);
                    assertThat(a ? input.aCardIds() : input.bCardIds()).isEqualTo(ids);
                    assertThat(CardSelection.complement(master, input)).hasSize(48 - ids.size())
                            .noneMatch(ids::contains);
                } else {
                    assertThat(result.destination()).isEqualTo(a ? "a" : "b");
                    assertThat(input.stage()).isEqualTo(old.stage());
                    assertThat(a ? input.pendingACardIds() : input.pendingBCardIds()).isEqualTo(ids);
                    assertThat(a ? input.aCardIds() : input.bCardIds()).isEmpty();
                    assertThat(CardSelection.canOpen(input, a ? "b" : "c")).isFalse();
                }
            }
        }
    }

    @Test void handoffRequiresCurrentConfirmationAndNoPendingSelectionEvenWhenEmpty() {
        var a = List.of(1, 2);
        var b = List.of(5, 6);
        for (var invalid : List.of(
                new Input(PLAYERS, a, b, null, Stage.C_CONFIRMED, 6L, true),
                new Input(PLAYERS, a, b, null, Stage.C_CONFIRMED, null, true),
                new Input(PLAYERS, a, b, null, Stage.C_CONFIRMED, 7L, false),
                new Input(PLAYERS, a, b, null, Stage.B_VALID, 7L, true),
                new Input(PLAYERS, a, b, List.of(), null, Stage.C_CONFIRMED, 7L, true),
                new Input(PLAYERS, a, b, null, List.of(), Stage.C_CONFIRMED, 7L, true),
                new Input(List.of(2L, 1L, 2L), a, b, null, Stage.C_CONFIRMED, 7L, true))) {
            var data = new DraftSeed(5, 2, 6, invalid, new BaseSnapshot("f".repeat(64)),
                    new ReturnContext(Screen.S01, null, null, null, 0));
            for (Mode mode : Mode.values()) {
                var draft = new DraftView(java.util.UUID.randomUUID(), mode, 7L, data, null);
                assertThatThrownBy(() -> CardSelection.confirmedRound(master, draft))
                        .isInstanceOf(UpdateRejectedException.class);
            }
        }
    }

    @Test void evenTotalDoesNotHideOddMonths() {
        for (boolean a : List.of(true, false)) {
            var input = next(a ? EMPTY : next(EMPTY, true, List.of()).input(), a, List.of(1, 5)).input();
            assertThat(CardSelection.canOpen(input, a ? "b" : "c")).isFalse();
            assertThat(CardSelection.displayed(input, a)).containsExactly(1, 5);
        }
    }

    @Test void correctingLegacyOddARequiresApprovalEvenWhenSavedBHasZeroCards() {
        var all = IntStream.rangeClosed(1, 48).boxed().toList();
        var saved = CardSelection.savedInput(master, PLAYERS, List.of(1), List.of(), all.subList(1, 48));
        assertThat(CardSelection.canOpen(saved, "b")).isFalse();
        var change = next(saved, true, List.of(1, 2));
        assertThat(change.needsDialog()).isTrue();
        assertThat(change.retained().aCardIds()).containsExactly(1);
        assertThat(change.retained().pendingACardIds()).containsExactly(1, 2);
        var effect = CardSelection.correction(master, change.retained());
        assertThat(effect.removedB()).isEmpty();
        assertThat(effect.updated().bCardIds()).isEmpty();
        assertThat(effect.remaining()).isEqualTo(all.subList(2, 48));
        assertThat(CardSelection.canOpen(effect.updated(), "c")).isFalse();
        var rechecked = next(effect.updated(), false, List.of()).input();
        assertThat(CardSelection.canOpen(rechecked, "c")).isTrue();
        assertThat(CardSelection.complement(master, rechecked)).isEqualTo(effect.remaining());
    }

    @Test void allZeroAndSplitAllocationsKeepExactIds() {
        var all = IntStream.rangeClosed(1, 48).boxed().toList();
        for (int seat = 1; seat <= 3; seat++) {
            var a = next(EMPTY, true, seat == 1 ? all : List.of()).input();
            var b = next(a, false, seat == 2 ? all : List.of()).input();
            assertThat(b.stage()).isEqualTo(Stage.B_VALID);
            assertThat(CardSelection.complement(master, b)).isEqualTo(seat == 3 ? all : List.of());
        }
        var q = next(next(EMPTY, true, all.subList(0, 16)).input(), false, all.subList(16, 32)).input();
        assertThat(CardSelection.complement(master, q)).isEqualTo(all.subList(32, 48));
        var first = all.stream().filter(id -> (id - 1) % 4 < 2).toList();
        var last = all.stream().filter(id -> !first.contains(id)).toList();
        var split = next(next(EMPTY, true, first).input(), false, last).input();
        assertThat(split.bCardIds()).isEqualTo(last);
        assertThat(CardSelection.complement(master, split)).isEmpty();
    }

    @Test void noCoercionDeduplicationOrReassignment() {
        var old = next(EMPTY, true, List.of(1, 3)).input();
        for (var ids : List.of(List.of("4", "4"), List.of("0"), List.of("49"), List.of("1.0"),
                List.of("2,4"), List.of("null"), List.of(""), List.of("３"), List.of("01"),
                List.of("2147483648"), Arrays.asList("4", null))) {
            for (boolean a : List.of(true, false)) {
                var rejected = CardSelection.select(master, old, a, a ? "b" : "c", ids);
                assertThat(rejected.error()).contains("E04");
                assertThat(rejected.input()).isSameAs(old);
            }
        }
        assertThat(next(old, false, List.of(3, 4)).error()).contains("Aの札");
        var ok = next(old, false, List.of(4, 2)).input();
        assertThat(ok.aCardIds()).containsExactly(1, 3);
        assertThat(ok.bCardIds()).containsExactly(4, 2);
    }

    @Test void pendingAOnlyBlocksLaterStepsAndReorderingDoesNotEraseBOrConfirmation() {
        var old = new Input(PLAYERS, List.of(1, 2), List.of(5, 6), null, Stage.C_CONFIRMED, 7L, true);
        for (var ids : List.of(List.of(5), List.of(5, 6), List.of(7, 8), List.<Integer>of())) {
            var change = next(old, true, ids);
            assertThat(change.destination()).isEqualTo("a");
            var retained = change.input();
            assertThat(retained.pendingACardIds()).isEqualTo(ids);
            assertThat(retained.aCardIds()).isEqualTo(old.aCardIds());
            assertThat(retained.bCardIds()).isEqualTo(old.bCardIds());
            assertThat(CardSelection.canOpen(retained, "b")).isFalse();
            assertThat(CardSelection.canOpen(retained, "c")).isFalse();
            assertThat(next(retained, true, List.of(2, 1)).input()).isEqualTo(old);
        }
    }

    @Test void reviewRequiresThisRevisionAndACompletePartitionEvenForAConfirmedStage() {
        var a = List.of(1, 2);
        var b = List.of(5, 6);
        var confirmed = new Input(PLAYERS, a, b, null, Stage.C_CONFIRMED, 9L, true);
        assertThat(CardSelection.canOpen(confirmed, "confirm", 9)).isTrue();
        assertThat(CardSelection.canOpen(confirmed, "confirm", 10)).isFalse();
        for (var unconfirmed : List.of(
                new Input(PLAYERS, a, b, null, Stage.B_VALID, 9L, true),
                new Input(PLAYERS, a, b, null, Stage.C_CONFIRMED, null, true),
                new Input(PLAYERS, a, b, null, Stage.C_CONFIRMED, 9L, false),
                new Input(PLAYERS, a, b, List.of(), Stage.C_CONFIRMED, 9L, true),
                new Input(PLAYERS, a, b, null, List.of(), Stage.C_CONFIRMED, 9L, true)))
            assertThat(CardSelection.canOpen(unconfirmed, "confirm", 9)).isFalse();
        for (var invalid : List.of(List.of(5), List.of(5,6,7), List.of(5,5), List.of(1,3), List.of(49,50))) {
            var broken = new Input(PLAYERS, a, invalid, null, Stage.C_CONFIRMED, 9L, true);
            assertThatThrownBy(() -> CardSelection.complement(master, broken)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test void approvalRevalidatesPendingAAndUsesTheLastBSelectionIncludingExplicitZero() {
        var a = List.of(1, 2);
        var b = List.of(5, 6);
        for (var bad : List.of(List.of(1), List.of(1,1), List.of(49,50), List.of(2,1))) {
            var invalid = new Input(PLAYERS, a, b, bad, Stage.C_CONFIRMED, 3L, true);
            assertThatThrownBy(() -> CardSelection.correction(master, invalid))
                    .isInstanceOfAny(IllegalArgumentException.class, UpdateRejectedException.class);
        }
        for (var edit : List.of(List.<Integer>of(), List.of(5,6,7))) {
            var old = new Input(PLAYERS, a, b, List.of(9,10), edit, Stage.C_CONFIRMED, 3L, true);
            var effect = CardSelection.correction(master, old);
            assertThat(effect.updated().bCardIds()).isEqualTo(edit);
            assertThat(effect.remaining()).hasSize(46 - edit.size()).contains(1,2).doesNotContain(9,10)
                    .noneMatch(edit::contains);
            assertThat(CardSelection.canOpen(effect.updated(), "c")).isFalse();
        }
    }
}
