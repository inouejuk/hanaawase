package jp.hanaawase.web.application;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.scoring.Card;
import jp.hanaawase.web.lifecycle.ApplicationLifecycle;
import jp.hanaawase.web.lifecycle.ReadinessGuard;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.web.server.ResponseStatusException;

import static jp.hanaawase.web.application.InputModels.*;
import static jp.hanaawase.web.application.UpdateCoordinator.*;
import static jp.hanaawase.web.application.UpdateRejectedException.Reason.*;
import static org.assertj.core.api.Assertions.*;

class CardInputServiceTest {
    @TempDir Path root;
    private Instant now = Instant.EPOCH;
    private final Clock clock = new Clock() {
        @Override public Instant instant() { return now; }
        @Override public java.time.ZoneId getZone() { return java.time.ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return Clock.fixed(now, zone); }
    };
    private final Caller owner = caller(new MockHttpSession());
    private final List<Long> players = List.of(3L, 1L, 2L);
    private RoundDraftService rounds;
    private ReadinessGuard guard;
    private ApplicationLifecycle life;
    private Path path;
    private CardInputService input;
    private UUID id;
    private byte[] before;
    private Runnable onSnapshot = () -> { };
    private Runnable onAdmission = () -> { };

    @BeforeEach void setup() throws Exception {
        rounds = new RoundDraftService(clock, control -> new OperationStore(control) {
            @Override void checkIntegrity() { super.checkIntegrity(); onAdmission.run(); }
            @Override Snapshot snapshot() { onSnapshot.run(); return super.snapshot(); }
        });
        path = root.resolve("test.db");
        SqliteDatabase.initialize(path, Path.of("."));
        var cli = new GameService(path);
        for (String name : List.of("甲", "乙", "丙")) cli.registerPlayer(name);
        life = new ApplicationLifecycle(Files.createDirectory(root.resolve("home")), path.toString());
        life.prepareInternalUsage();
        guard = new ReadinessGuard(life, rounds.coordinator());
        input = new CardInputService(guard, rounds, new DefaultResourceLoader());
        rounds.coordinator().start(owner);
        var setup = rounds.prepareSetup(owner);
        var selected = new GameSetupInput(players, 6);
        var start = rounds.prepareSetupCommand(owner, setup, selected, Action.START_GAME, setup.target());
        new GameSetupService(guard, rounds).execute(owner, new GameSetupService.Request(setup.id(), start.form(),
                Action.START_GAME, start.value(), selected, "", null, false));
        id = rounds.view(owner).inputs().fresh().id();
        before = Files.readAllBytes(path);
    }

    @AfterEach void close() throws Exception {
        if (life != null) life.close();
        if (before != null) assertThat(Files.readAllBytes(path)).isEqualTo(before);
    }

    private DraftView current() {
        var snapshot = rounds.view(owner).inputs();
        return snapshot.edit() == null ? snapshot.fresh() : snapshot.edit();
    }

    private FormStore.Form form() { return rounds.prepareForm(owner, id); }

    private void edit() {
        var origin = current();
        var open = rounds.prepareAction(owner, Action.START_EDIT, Target.round(1, 2));
        id = rounds.submit(owner, open, Action.START_EDIT, null, new byte[0], command ->
                new Completion<>(CompletionKind.SUCCESS, rounds.drafts().createEdit(command.update(),
                        new DraftRef(origin.id(), origin.revision()), () -> new DraftSeed(1, 2, 6, origin.data().input(),
                                origin.data().baseSnapshot(), origin.data().returnContext())))).value();
    }

    private CardInputService.Result move(String from, String to, String... ids) throws Exception {
        return input.select(owner, form(), from, to, List.of(ids));
    }

    private static String[] raw(List<Integer> ids) {
        return ids.stream().map(String::valueOf).toArray(String[]::new);
    }

    private CardInputService.Board confirm() throws Exception {
        var c = input.board(owner, id, "c");
        var version = form();
        assertThat(input.confirmC(owner, version, c.confirmToken()).destination()).isEqualTo("confirm");
        var result = input.board(owner, id, "confirm");
        assertThat(result.draft().data().input().confirmedRevision()).isEqualTo(result.draft().revision());
        assertThat(result.hands()).extracting(CardInputService.Hand::seat).containsExactly("A", "B", "C");
        assertThat(result.hands()).allSatisfy(hand -> {
            assertThat(hand.months()).hasSize(12).allSatisfy(month -> {
                assertThat(month.count()).isIn(0, 2, 4);
                assertThat(month.cards()).hasSize(month.count()).allMatch(card -> card.month() == month.number());
            });
            assertThat(hand.months().stream().mapToInt(CardInputService.Month::count).sum()).isEqualTo(hand.total());
        });
        assertThat(result.hands().stream().flatMap(hand -> hand.months().stream())
                .flatMap(month -> month.cards().stream()).map(Card::id))
                .containsExactlyInAnyOrderElementsOf(IntStream.rangeClosed(1, 48).boxed().toList());
        assertThatThrownBy(() -> input.confirmC(owner, version, c.confirmToken()))
                .isInstanceOf(UpdateRejectedException.class);
        return result;
    }

    private CardInputService.Impact dialog(List<Integer> nextA) throws Exception {
        var version = move("a", "b", raw(nextA)).dialogVersion();
        assertThat(version).isEqualTo(form().version());
        return input.board(owner, id, "a", version.revision(), version.generation()).impact();
    }

    private void blocked() {
        for (String page : List.of("c", "confirm"))
            assertThatThrownBy(() -> input.board(owner, id, page)).isInstanceOf(UpdateRejectedException.class);
    }

    @ParameterizedTest @EnumSource(Mode.class)
    void correctionFixturesKeepEveryNonOverlappingIdAndReconfirm(Mode mode) throws Exception {
        var a = List.of(1, 2);
        var b = List.of(5, 6, 7, 8);
        move("a", "b", raw(a));
        move("b", "c", raw(b));
        var origin = confirm().draft();
        if (mode == Mode.EDIT) edit();
        record Fixture(String name, List<Integer> oldB, List<Integer> newA, List<Integer> removed,
                       List<Integer> kept, List<Integer> corrected) { }
        var none = List.<Integer>of();
        for (var fixture : List.of(
                new Fixture("M0", b, List.of(1,2,9,10), none, b, b),
                new Fixture("M1", List.of(5,6), List.of(1,2,5,7), List.of(5), List.of(6), List.of(6,8)),
                new Fixture("M2", b, List.of(1,2,5,6), List.of(5,6), List.of(7,8), List.of(7,8)),
                new Fixture("M3", List.of(5,6,7,8,9,10), List.of(1,2,5,6,9,11), List.of(5,6,9),
                        List.of(7,8,10), List.of(7,8,10,12)),
                new Fixture("MALL", b, List.of(1,2,5,6,7,8), b, none, none),
                new Fixture("MREMOVE", b, none, none, b, b))) {
            // Prepare each independent confirmed fixture with the target draft's own revision.
            var start = form();
            rounds.submit(owner, start, Action.UPDATE_INPUT, null, new byte[0], command -> {
                var seed = new Input(players, a, fixture.oldB(), null, Stage.C_CONFIRMED,
                        start.version().revision() + 1, true);
                rounds.drafts().retainInput(command.update(), id, seed);
                return new Completion<>(CompletionKind.SUCCESS, null);
            });
            var stale = dialog(fixture.newA());
            var staleForm = form();
            assertThat(stale.removedB()).as(fixture.name()).extracting(Card::id).isEqualTo(fixture.removed());
            assertThat(stale.keptB()).extracting(Card::id).isEqualTo(fixture.kept());
            assertThat(stale.cTotal()).isEqualTo(48 - fixture.newA().size() - fixture.kept().size());
            // Cancel is the ordinary S02 GET. Neither applied data nor this pending edit changes.
            var pending = current();
            var cancelled = input.board(owner, id, "a");
            assertThat(cancelled.impact()).isNull();
            assertThat(cancelled.selected()).isEqualTo(fixture.newA());
            assertThat(current()).isEqualTo(pending);
            assertThat(pending.data().input().aCardIds()).isEqualTo(a);
            assertThat(pending.data().input().bCardIds()).isEqualTo(fixture.oldB());
            assertThat(pending.data().input().stage()).isEqualTo(Stage.C_CONFIRMED);
            blocked();
            var effect = dialog(fixture.newA());
            var latest = form();
            assertThatThrownBy(() -> input.approve(owner, staleForm, stale.approval())).isInstanceOf(UpdateRejectedException.class);
            assertThatThrownBy(() -> input.approve(owner, latest, stale.approval())).isInstanceOf(UpdateRejectedException.class);
            assertThat(input.approve(owner, latest, effect.approval()).destination()).isEqualTo("b");
            var after = current();
            assertThat(after.revision()).isEqualTo(latest.version().revision() + 1);
            var applied = after.data().input();
            assertThat(applied.stage()).isEqualTo(Stage.A_VALID);
            assertThat(applied.confirmedRevision()).isNull();
            assertThat(applied.aCardIds()).isEqualTo(fixture.newA());
            assertThat(applied.bCardIds()).isEqualTo(fixture.kept());
            assertThat(applied.pendingACardIds()).isNull();
            assertThat(applied.pendingBCardIds()).isNull();
            blocked();
            if (!fixture.kept().equals(fixture.corrected())) {
                assertThat(move("b", "c", raw(fixture.kept())).destination()).isEqualTo("b");
                var board = input.board(owner, id, "b");
                assertThat(board.selected()).isEqualTo(fixture.kept());
                assertThat(board.months().stream().filter(CardInputService.Month::odd))
                        .extracting(CardInputService.Month::number).containsExactly(fixture.name().equals("M1") ? 2 : 3);
                blocked();
            }
            assertThat(move("b", "c", raw(fixture.corrected())).destination()).isEqualTo("c");
            assertThat(current().data().input().stage()).isEqualTo(Stage.B_VALID);
            assertThatThrownBy(() -> input.board(owner, id, "confirm")).isInstanceOf(UpdateRejectedException.class);
            var review = confirm();
            assertThat(review.selected()).isEqualTo(IntStream.rangeClosed(1,48).boxed().filter(card ->
                    !fixture.newA().contains(card) && !fixture.corrected().contains(card)).toList());
            if (mode == Mode.EDIT) assertThat(rounds.view(owner).inputs().fresh()).isEqualTo(origin);
        }
        var removeAll = dialog(b);
        assertThat(removeAll.removedB()).extracting(Card::id).isEqualTo(b);
        input.approve(owner, form(), removeAll.approval());
        assertThat(current().data().input().bCardIds()).isEmpty();
        move("b", "c");
        assertThat(confirm().selected()).hasSize(44).contains(1, 2);
        if (mode == Mode.EDIT) assertThat(rounds.view(owner).inputs().fresh()).isEqualTo(origin);
    }

    @ParameterizedTest @EnumSource(Mode.class)
    void invalidOrPendingEditsBlockConfirmationAndOrderOnlyPreservesIt(Mode mode) throws Exception {
        if (mode == Mode.EDIT) edit();
        move("a", "b", "1", "2");
        move("b", "c", "5", "6", "7", "8");
        var original = confirm();
        for (var bad : List.of(List.of(49, 50), List.of(1, 1), List.of(1), List.of(1, 2, 3))) {
            var result = move("a", "b", raw(bad));
            assertThat(result.dialogVersion()).isNull();
            var board = input.board(owner, id, "a");
            assertThat(board.pendingError()).isNotBlank();
            var pending = current().data().input();
            assertThat(pending.pendingACardIds()).isEqualTo(bad);
            assertThat(pending.aCardIds()).containsExactly(1, 2);
            assertThat(pending.bCardIds()).containsExactly(5, 6, 7, 8);
            assertThat(pending.stage()).isEqualTo(Stage.C_CONFIRMED);
            assertThat(pending.confirmedRevision()).isEqualTo(original.draft().revision());
            assertThatThrownBy(() -> move("b", "c")).isInstanceOf(UpdateRejectedException.class);
            blocked();
        }
        assertThat(move("a", "b", "1.0").error()).contains("E04");
        blocked();
        assertThat(move("a", "b", "2", "1").dialogVersion()).isNull();
        var restored = input.board(owner, id, "confirm");
        assertThat(restored.selected()).isEqualTo(original.selected());
        assertThat(restored.draft().revision()).isGreaterThan(original.draft().revision());
        assertThat(restored.draft().data().input().confirmedRevision()).isEqualTo(restored.draft().revision());
        move("b", "a", "6", "5");
        blocked();
        move("b", "c", "8", "7", "6", "5");
        assertThat(input.board(owner, id, "confirm").hands()).isEqualTo(original.hands());
        move("b", "c", "5", "6");
        assertThat(current().data().input().confirmedRevision()).isNull();
        assertThatThrownBy(() -> input.board(owner, id, "confirm")).isInstanceOf(UpdateRejectedException.class);
        assertThat(confirm().selected()).hasSize(44).contains(7, 8);

        // Candidate IDs 3/4 and 7/8 are still distinct for a submitted edit.
        var change = dialog(List.of(1, 3));
        input.approve(owner, form(), change.approval());
        move("b", "c", "5", "7");
        confirm();
        var swap = dialog(List.of(1, 4));
        assertThat(swap.addedA()).extracting(Card::id).containsExactly(4);
        assertThat(swap.removedA()).extracting(Card::id).containsExactly(3);
        var old = form();
        move("a", "b", "1", "3");
        move("b", "c", "5", "8");
        assertThatThrownBy(() -> input.approve(owner, old, swap.approval())).isInstanceOf(UpdateRejectedException.class);
        assertThat(current().data().input().stage()).isEqualTo(Stage.B_VALID);
        assertThat(confirm().selected()).contains(4, 7).doesNotContain(3, 8);
    }

    @ParameterizedTest @EnumSource(Mode.class)
    void pendingThreeCardsSurviveApprovalUntilCorrected(Mode mode) throws Exception {
        var origin = current();
        if (mode == Mode.EDIT) edit();
        move("a", "b", "1", "2");
        move("b", "a", "5", "6", "7");
        var offer = dialog(List.of(1,2,9,10));
        assertThat(offer.removedB()).isEmpty();
        assertThat(offer.keptB()).extracting(Card::id).containsExactly(5,6,7);
        var old = form();
        input.approve(owner, old, offer.approval());
        var board = input.board(owner, id, "b");
        assertThat(board.selected()).containsExactly(5,6,7);
        assertThat(board.months().stream().filter(CardInputService.Month::odd))
                .extracting(CardInputService.Month::number).containsExactly(2);
        blocked();
        assertThatThrownBy(() -> input.confirmC(owner, old, offer.approval()))
                .isInstanceOf(UpdateRejectedException.class);
        assertThat(move("b", "c", "5", "6", "7", "8").destination()).isEqualTo("c");
        assertThat(confirm().selected()).hasSize(40).doesNotContain(1,2,5,6,7,8,9,10);
        if (mode == Mode.EDIT) assertThat(rounds.view(owner).inputs().fresh()).isEqualTo(origin);
    }

    @ParameterizedTest @EnumSource(Mode.class)
    void malformedHandsNeverReplaceConfirmedSplitOrN(Mode mode) throws Exception {
        if (mode == Mode.EDIT) edit();
        for (boolean split : List.of(false, true)) {
            var a = split ? IntStream.rangeClosed(1,48).filter(i -> (i-1)%4 < 2).boxed().toList() : List.of(1,2);
            var b = split ? IntStream.rangeClosed(1,48).filter(i -> (i-1)%4 >= 2).boxed().toList() : List.of(5,6,7,8);
            var start = form();
            rounds.submit(owner, start, Action.UPDATE_INPUT, null, new byte[0], command -> {
                rounds.drafts().retainInput(command.update(), id, new Input(players, a, b, null,
                        Stage.C_CONFIRMED, start.version().revision()+1, true));
                return new Completion<>(CompletionKind.SUCCESS, null);
            });
            assertThat(move("b", "c", "1", "2").error()).contains("E04");
            // No pending A yet. The unchanged confirmation follows the accepted B revision.
            var confirmed = current().data().input();
            assertThat(confirmed.confirmedRevision()).isEqualTo(start.version().revision()+2);
            assertThat(confirmed.confirmedRevision()).isEqualTo(current().revision());
            for (var bad : List.of(List.of("1","1"), List.of("0"), List.of("49"),
                    java.util.Collections.<String>singletonList(null), List.of("one"))) {
                var result = input.select(owner, form(), "a", "b", bad);
                assertThat(result.error()).contains("E04");
                var actual = current().data().input();
                assertThat(actual.aCardIds()).isEqualTo(a);
                assertThat(actual.bCardIds()).isEqualTo(b);
                assertThat(actual.stage()).isEqualTo(Stage.C_CONFIRMED);
                assertThat(actual.confirmedRevision()).isEqualTo(confirmed.confirmedRevision());
                blocked();
            }
        }
    }

    @Test void approvalIsBoundToOwnerGenerationInputAndDeadline() throws Exception {
        move("a", "b", "1", "2");
        move("b", "c", "5", "6");
        confirm();
        var first = dialog(List.of(5, 7));
        var offered = form();
        var other = caller(new MockHttpSession());
        assertThatThrownBy(() -> input.approve(other, offered, first.approval())).isInstanceOf(UpdateRejectedException.class);
        assertThatThrownBy(() -> input.confirmC(owner, offered, first.approval())).isInstanceOf(UpdateRejectedException.class);
        var next = dialog(List.of(6, 8));
        var latest = form();
        assertThatThrownBy(() -> input.approve(owner, latest, first.approval())).isInstanceOf(UpdateRejectedException.class);
        var setup = rounds.prepareSetup(owner);
        rounds.submit(owner, setup, Action.UPDATE_INPUT, null, new byte[0],
                command -> new Completion<>(CompletionKind.SUCCESS, null));
        assertThat(current().revision()).isEqualTo(latest.version().revision());
        assertThatThrownBy(() -> input.approve(owner, latest, next.approval())).isInstanceOf(UpdateRejectedException.class);
        assertThatThrownBy(() -> input.approve(owner, form(), next.approval())).isInstanceOf(UpdateRejectedException.class);
        assertThatThrownBy(() -> input.board(owner, id, "a", latest.version().revision(), latest.version().generation()))
                .isInstanceOf(UpdateRejectedException.class);
        var last = dialog(List.of(6, 8));
        var expiring = form();
        now = now.plusSeconds(1800);
        assertThatThrownBy(() -> input.approve(owner, expiring, last.approval()))
                .isInstanceOfSatisfying(UpdateRejectedException.class, e -> assertThat(e.reasonCode()).isEqualTo(EXPIRED));
        assertThat(rounds.view(owner).inputs().fresh()).isNull();
    }

    @ParameterizedTest @EnumSource(Mode.class)
    void noIntermediateDraftIsVisibleDuringApproval(Mode mode) throws Exception {
        var origin = current();
        if (mode == Mode.EDIT) edit();
        move("a", "b", "1", "2");
        move("b", "c", "5", "6", "7", "8");
        confirm();
        var oldTab = form();
        var offered = dialog(List.of(1, 2, 5, 6));
        var version = form();
        var pending = rounds.view(owner).inputs();
        var reached = IntStream.range(0, 3).mapToObj(i -> new CountDownLatch(1)).toList();
        var release = IntStream.range(0, 3).mapToObj(i -> new CountDownLatch(1)).toList();
        java.util.function.IntConsumer pause = i -> {
            reached.get(i).countDown();
            try { assertThat(release.get(i).await(30, TimeUnit.SECONDS)).isTrue(); }
            catch (InterruptedException ex) { throw new AssertionError(ex); }
        };
        // Observe the real coordinator before admission, after validation/version advance,
        // and after retention and S03 decision but before publishing the new input snapshot.
        onAdmission = () -> pause.accept(0);
        var snapshots = new java.util.concurrent.atomic.AtomicInteger();
        onSnapshot = () -> {
            int index = snapshots.getAndIncrement();
            if (index == 1 || index == 2) pause.accept(index);
        };
        try (var executor = Executors.newSingleThreadExecutor()) {
            var result = executor.submit(() -> input.approve(owner, version, offered.approval()));
            try {
                for (int i = 0; i < 3; i++) {
                    assertThat(reached.get(i).await(30, TimeUnit.SECONDS)).isTrue();
                    var view = rounds.view(owner);
                    assertThat(view.operation().inProgress()).isTrue();
                    assertThat(view.inputs().fresh()).isEqualTo(pending.fresh());
                    assertThat(view.inputs().edit()).isEqualTo(pending.edit());
                    assertThatThrownBy(() -> input.select(owner, oldTab, "a", "b", List.of("1","2")))
                            .isInstanceOfSatisfying(UpdateRejectedException.class, e -> assertThat(e.reasonCode()).isEqualTo(BUSY));
                    assertThatThrownBy(() -> input.select(owner, version, "a", "b", List.of()))
                            .isInstanceOfSatisfying(UpdateRejectedException.class, e -> assertThat(e.reasonCode()).isEqualTo(BUSY));
                    assertThatThrownBy(() -> input.approve(owner, version, offered.approval()))
                            .isInstanceOfSatisfying(UpdateRejectedException.class, e -> assertThat(e.reasonCode()).isEqualTo(BUSY));
                    release.get(i).countDown();
                }
            } finally { release.forEach(CountDownLatch::countDown); }
            assertThat(result.get(30, TimeUnit.SECONDS).destination()).isEqualTo("b");
        }
        assertThat(current().revision()).isEqualTo(version.version().revision() + 1);
        assertThat(current().data().input()).isEqualTo(new Input(players, List.of(1,2,5,6),
                List.of(7,8), null, Stage.A_VALID, null, true));
        if (mode == Mode.EDIT) assertThat(rounds.view(owner).inputs().fresh()).isEqualTo(origin);
        assertThatThrownBy(() -> input.approve(owner, version, offered.approval())).isInstanceOf(UpdateRejectedException.class);
    }

    @ParameterizedTest @EnumSource(Mode.class)
    void sharedInputAndBacktracking(Mode mode) throws Exception {
        var fresh = current();
        if (mode == Mode.EDIT) {
            edit();
            assertThatThrownBy(() -> move("a", "setup", "1")).isInstanceOf(UpdateRejectedException.class);
            var origin = rounds.prepareForm(owner, fresh.id());
            assertThatThrownBy(() -> input.select(owner, origin, "a", "b", List.of()))
                    .isInstanceOf(UpdateRejectedException.class);
        } else {
            assertThat(move("a", "setup", "1").destination()).isEqualTo("setup");
            assertThat(current().data().input().pendingACardIds()).containsExactly(1);
        }
        var board = input.board(owner, id, "a");
        assertThat(board.dealer()).isEqualTo(mode == Mode.NEW ? "A" : "B");
        assertThat(board.seats()).extracting("nameAtGame").containsExactly("丙", "甲", "乙");
        assertThat(board.months()).hasSize(12).allSatisfy(m -> assertThat(m.cards()).hasSize(4));
        assertThat(move("a", "b", "1", "5").destination()).isEqualTo("a");
        assertThat(input.board(owner, id, "a").months().stream().filter(CardInputService.Month::odd))
                .extracting(CardInputService.Month::number).containsExactly(1, 2);
        assertThat(move("a", "b", "1", "2").destination()).isEqualTo("b");
        assertThat(input.board(owner, id, "b").unavailable()).containsExactly(1, 2);
        for (var ids : List.of(List.of("1","3"), List.of("5","5"), List.of("49"), List.of("6.0"))) {
            var old = current();
            assertThat(input.select(owner, form(), "b", "c", ids).error()).contains("E04");
            assertThat(current().data()).isEqualTo(old.data());
        }
        assertThat(move("b", "c", "5", "6", "7").destination()).isEqualTo("b");
        assertThatThrownBy(() -> input.board(owner, id, "c")).isInstanceOf(UpdateRejectedException.class);
        assertThat(move("b", "a", "5", "6", "7").destination()).isEqualTo("a");
        assertThat(move("a", "b", "5", "6").destination()).isEqualTo("a");
        assertThat(input.board(owner, id, "a").needsApproval()).isTrue();
        assertThatThrownBy(() -> move("b", "c")).isInstanceOf(UpdateRejectedException.class);
        assertThat(move("a", "b", "2", "1").destination()).isEqualTo("b");
        assertThat(input.board(owner, id, "b").selected()).containsExactly(5, 6, 7);
        assertThat(move("b", "c", "5", "6").destination()).isEqualTo("c");
        var c = input.board(owner, id, "c");
        assertThat(c.selected()).hasSize(44).doesNotContain(1, 2, 5, 6);
        assertThat(c.draft().data().input().stage()).isEqualTo(Stage.B_VALID);
        assertThat(c.draft().data().input().confirmedRevision()).isNull();
        assertThat(move("a", "b", "7", "8").destination()).isEqualTo("a");
        assertThatThrownBy(() -> input.board(owner, id, "c")).isInstanceOf(UpdateRejectedException.class);
        assertThat(current().data().input().bCardIds()).containsExactly(5, 6);
        assertThat(move("a", "b", "2", "1").destination()).isEqualTo("b");
        assertThat(input.board(owner, id, "c").selected()).isEqualTo(c.selected());
        assertThat(current().data().baseSnapshot()).isEqualTo(fresh.data().baseSnapshot());
        if (mode == Mode.EDIT) assertThat(rounds.view(owner).inputs().fresh()).isEqualTo(fresh);
    }

    @Test void firstInputCanVisitGameListButHasNoRoundHistoryYet() throws Exception {
        var original = current();
        assertThatThrownBy(() -> move("a", "history", "1"))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(400));
        assertThat(current()).isEqualTo(original);
        assertThat(move("a", "games", "1").destination()).isEqualTo("games");
        assertThat(input.board(owner, id, "a").selected()).containsExactly(1);
    }

    @Test void noSkippingStageReplayCrossSessionOrRenewalByGet() throws Exception {
        var start = form();
        var other = caller(new MockHttpSession());
        assertThatThrownBy(() -> input.select(other, start, "a", "b", List.of())).isInstanceOf(UpdateRejectedException.class);
        assertThatThrownBy(() -> input.board(other, id, "a")).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> input.board(owner, id, "b")).isInstanceOf(UpdateRejectedException.class);
        assertThatThrownBy(() -> move("b", "c")).isInstanceOf(UpdateRejectedException.class);
        assertThatThrownBy(() -> move("a", "c")).isInstanceOf(ResponseStatusException.class);
        assertThat(form()).isEqualTo(start);
        var issued = rounds.issue(owner, start, Action.SAVE_NEW);
        assertThat(move("a", "b").destination()).isEqualTo("b");
        assertThat(rounds.view(owner).inputs().unaccepted()).isEmpty();
        assertThatThrownBy(() -> rounds.cancelUnaccepted(owner, issued)).isInstanceOf(UpdateRejectedException.class);
        var valid = form();
        var now = valid.version();
        for (var wrong : List.of(start.version(), new Version(now.bootId(), now.generation(), now.revision() - 1),
                new Version(now.bootId(), now.generation() - 1, now.revision()),
                new Version(UUID.randomUUID(), now.generation(), now.revision()))) {
            var stale = new FormStore.Form(id, valid.kind(), valid.target(), wrong);
            assertThatThrownBy(() -> input.select(owner, stale, "b", "c", List.of())).isInstanceOf(UpdateRejectedException.class);
        }
        this.now = Instant.EPOCH.plusSeconds(1799);
        assertThat(input.board(owner, id, "b").operation().lastUsedAt()).isEqualTo(Instant.EPOCH);
        assertThat(form()).isEqualTo(valid);
        this.now = Instant.EPOCH.plusSeconds(1800);
        assertThatThrownBy(() -> input.board(owner, id, "b")).isInstanceOf(UpdateRejectedException.class);
        assertThatThrownBy(() -> input.select(owner, valid, "b", "c", List.of()))
                .isInstanceOfSatisfying(UpdateRejectedException.class, e -> assertThat(e.reasonCode()).isEqualTo(EXPIRED));
        assertThat(rounds.view(owner).inputs().fresh()).isNull();
    }

    @Test void confirmationAndSeatMembershipCannotBeBypassed() throws Exception {
        for (var bad : List.of(new Input(players, List.of(), List.of(), null, Stage.NEW, null, false),
                new Input(players.reversed(), List.of(), List.of(), null, Stage.NEW, null, true))) {
            rounds.submit(owner, form(), Action.UPDATE_INPUT, null, new byte[0], command -> {
                rounds.drafts().retainInput(command.update(), id, bad);
                return new Completion<>(CompletionKind.SUCCESS, null);
            });
            var initial = current();
            for (String page : List.of("a","b","c"))
                assertThatThrownBy(() -> input.board(owner, id, page)).isInstanceOf(UpdateRejectedException.class);
            assertThatThrownBy(() -> move("a", "b")).isInstanceOf(UpdateRejectedException.class);
            assertThat(current()).isEqualTo(initial);
        }
    }

    @Test void missingAndCorruptPackagedImageBlockBothReadAndPost() throws Exception {
        for (Mode mode : Mode.values()) {
            if (mode == Mode.EDIT) edit();
            for (boolean corrupt : List.of(false, true)) {
                var file = root.resolve(mode + "-images-" + corrupt + ".jar");
                try (var jar = new JarOutputStream(Files.newOutputStream(file))) {
                    if (corrupt) {
                        jar.putNextEntry(new JarEntry("static/img/cards/01.png"));
                        jar.write(new byte[]{1, 2, 3});
                        jar.closeEntry();
                    }
                    for (int id = 2; id <= 48; id++) {
                        var path = "img/cards/%02d.png".formatted(id);
                        jar.putNextEntry(new JarEntry("static/" + path));
                        Files.copy(Path.of(path), jar);
                        jar.closeEntry();
                    }
                }
                try (var loader = new URLClassLoader(new URL[]{file.toUri().toURL()}, null)) {
                    var broken = new CardInputService(guard, rounds, new DefaultResourceLoader(loader));
                    var old = current();
                    assertThatThrownBy(() -> broken.board(owner, id, "a")).isInstanceOf(ResponseStatusException.class)
                            .hasMessageContainingAll("E06", "松に鶴", "札ID 1", "再取得");
                    assertThatThrownBy(() -> broken.select(owner, form(), "a", "b", List.of()))
                            .isInstanceOf(ResponseStatusException.class).hasMessageContaining("E06");
                    assertThat(current()).isEqualTo(old);
                }
            }
        }
    }
}
