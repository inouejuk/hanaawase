package jp.hanaawase.web.application;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpSession;
import jp.hanaawase.web.application.UpdateCoordinator.Preparation;

import static jp.hanaawase.web.application.InputModels.*;
import static jp.hanaawase.web.application.UpdateCoordinator.*;
import static jp.hanaawase.web.application.UpdateRejectedException.Reason.*;
import static org.assertj.core.api.Assertions.*;

class RoundDraftServiceTest {
    private static final Instant ZERO = Instant.parse("2026-12-07T00:00:00Z");
    private static final byte[] BODY = "server-canonical-request".getBytes(StandardCharsets.UTF_8);
    private final MutableClock clock = new MutableClock();
    private final RoundDraftService service = new RoundDraftService(clock);
    private final UpdateCoordinator control = service.coordinator();
    private final Caller owner = caller(new MockHttpSession());
    private final Caller other = caller(new MockHttpSession());

    private static final class MutableClock extends Clock {
        volatile Instant now = ZERO;
        void millis(long millis) { now = ZERO.plusMillis(millis); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    @BeforeEach void acquire() { control.start(owner); }

    private Input input(int card) {
        return new Input(List.of(1L, 2L, 3L), List.of(1, 2), List.of(5, 6, 7), List.of(card),
                Stage.A_VALID, null, true);
    }

    private DraftSeed seed(long game, int round) {
        return new DraftSeed(game, round, 12, input(3), new BaseSnapshot("a".repeat(64)),
                new ReturnContext(Screen.S02, null, game, round, 120));
    }

    private <T> T perform(Action action, Target target, Function<RoundDraftService.Command, T> work) {
        var form = service.prepareAction(owner, action, target);
        String token = action.tokenRequired() ? service.issue(owner, form, action).value() : null;
        return service.submit(owner, form, action, token, BODY,
                command -> new Completion<>(CompletionKind.SUCCESS, work.apply(command))).value();
    }

    private UUID newDraft(long game) {
        return perform(Action.NEXT_ROUND, Target.round(game, 1),
                command -> service.drafts().createNew(command.update(), () -> seed(game, 1)));
    }

    private DraftRef newRef() {
        DraftView value = service.view(owner).inputs().fresh();
        return value == null ? null : new DraftRef(value.id(), value.revision());
    }

    private UUID editDraft() {
        DraftRef origin = newRef();
        return perform(Action.START_EDIT, Target.round(10, 2),
                command -> service.drafts().createEdit(command.update(), origin, () -> seed(10, 2)));
    }

    private FormStore.Form draftForm(UUID id) { return service.prepareForm(owner, id); }

    private void retain(UUID id, Input input) {
        service.submit(owner, draftForm(id), Action.UPDATE_INPUT, null, BODY, command -> {
            service.drafts().retainInput(command.update(), id, input);
            return new Completion<>(CompletionKind.SUCCESS, null);
        });
    }

    private void rejects(UpdateRejectedException.Reason reason, Runnable request) {
        assertThatThrownBy(request::run).isInstanceOfSatisfying(UpdateRejectedException.class, failure -> {
            assertThat(failure.reasonCode()).isEqualTo(reason);
            assertThat(failure.getStatusCode().value()).isEqualTo(409);
        });
    }

    @Test void readsDoNotCreateInputSlotsFormsOrTokens() {
        var before = service.view(owner);
        clock.millis(300_000);
        for (int i = 0; i < 10; i++) {
            assertThat(service.view(owner).inputs()).isEqualTo(before.inputs());
            assertThat(service.view(other).inputs()).isEqualTo(before.inputs());
        }
        assertThat(service.view(owner).inputs().fresh()).isNull();
        assertThat(service.view(owner).inputs().edit()).isNull();
        assertThat(control.view(owner).lastUsedAt()).isEqualTo(ZERO);
        assertThat(control.view(owner).generation()).isEqualTo(1);
    }

    @Test void newIsOneSlotAndSecondCreationIsRejectedBeforeAcceptance() {
        UUID id = newDraft(1);
        var before = service.view(owner);
        rejects(SLOT_OCCUPIED, () -> newDraft(2));
        assertThat(service.view(owner)).isEqualTo(before);
        assertThat(service.view(owner).inputs().fresh().id()).isEqualTo(id);
        assertThat(service.view(owner).inputs().edit()).isNull();
        assertThat(control.view(owner).recoveryRequired()).isFalse();
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void editSupportsZeroOrOneNewButNeverAnotherEdit(boolean withNew) {
        if (withNew) newDraft(1);
        DraftView origin = service.view(owner).inputs().fresh();
        UUID edit = editDraft();
        assertThat(service.view(owner).inputs().fresh()).isEqualTo(origin);
        assertThat(service.view(owner).inputs().edit().id()).isEqualTo(edit);
        assertThat(service.view(owner).inputs().edit().origin()).isEqualTo(origin == null ? null
                : new Origin(new DraftRef(origin.id(), origin.revision()), origin.data().baseSnapshot()));
        rejects(EDIT_BLOCKED, this::editDraft);
        assertThat(service.view(owner).inputs().edit().id()).isEqualTo(edit);
    }

    @Test void cancelledNewSwitchDoesNotPrepareOrDiscardTheOldInput() {
        newDraft(1);
        DraftView before = service.view(owner).inputs().fresh();
        DraftRef expected = newRef();
        AtomicInteger calls = new AtomicInteger();
        UUID result = perform(Action.SWITCH_NEW, Target.round(2, 1), command ->
                service.drafts().replaceNew(command.update(), expected, Target.round(2, 1), false, () -> {
                    calls.incrementAndGet(); return seed(2, 1);
                }));
        assertThat(result).isEqualTo(before.id());
        assertThat(calls).hasValue(0);
        assertThat(service.view(owner).inputs().fresh()).isEqualTo(before);
    }

    @ParameterizedTest @EnumSource(value = CompletionKind.class, names = {"INPUT_INVALID", "ROLLBACK_CONFIRMED"})
    void knownPreparationFailureOrRollbackKeepsTheWholeNew(CompletionKind failure) {
        newDraft(1);
        var before = service.view(owner).inputs().fresh();
        DraftRef expected = newRef();
        var form = service.prepareAction(owner, Action.SWITCH_NEW, Target.round(2, 1));
        service.submit(owner, form, Action.SWITCH_NEW, null, BODY, command -> {
            try {
                service.drafts().replaceNew(command.update(), expected, Target.round(2, 1), true,
                        () -> { throw new IllegalArgumentException("test known preparation failure"); });
                throw new AssertionError("must fail");
            } catch (IllegalArgumentException knownBeforeDb) {
                return new Completion<>(failure, null);
            }
        });
        assertThat(service.view(owner).inputs().fresh()).isEqualTo(before);
        assertThat(control.view(owner).recoveryRequired()).isFalse();
        assertThat(service.prepareForm(owner, form.id()).version().revision()).isEqualTo(form.version().revision() + 1);
        rejects(STALE, () -> service.submit(owner, form, Action.SWITCH_NEW, null, BODY, c -> new Completion<>(failure, null)));
    }

    @Test void successfulSwitchReplacesExactlyOneSlotAfterPreparationAndReusesTheSameTarget() {
        newDraft(1);
        DraftView old = service.view(owner).inputs().fresh();
        DraftRef expected = newRef();
        UUID next = perform(Action.SWITCH_NEW, Target.round(2, 1), command ->
                service.drafts().replaceNew(command.update(), expected, Target.round(2, 1), true, () -> {
                    assertThat(service.view(owner).inputs().fresh()).isEqualTo(old);
                    return seed(2, 1);
                }));
        assertThat(next).isNotEqualTo(old.id());
        assertThat(service.view(owner).inputs().fresh().data().gameId()).isEqualTo(2);
        assertThat(service.view(owner).inputs().edit()).isNull();
        DraftRef current = newRef();
        UUID reused = perform(Action.SWITCH_NEW, Target.round(2, 1), command ->
                service.drafts().replaceNew(command.update(), current, Target.round(2, 1), true,
                        () -> { throw new AssertionError("same target must not be reinitialized"); }));
        assertThat(reused).isEqualTo(next);
        rejects(STALE, () -> draftForm(old.id()));
    }

    @Test void editInputIsIndependentAndCancelPreservesOriginIncludingItsBaseAndReturnContext() {
        UUID fresh = newDraft(1);
        var original = service.view(owner).inputs().fresh();
        UUID edit = editDraft();
        retain(edit, input(12));
        assertThat(service.view(owner).inputs().fresh()).isEqualTo(original);
        assertThat(service.view(owner).inputs().edit().data().input().pendingACardIds()).containsExactly(12);
        service.submit(owner, draftForm(edit), Action.CANCEL_EDIT, null, BODY, command -> {
            service.drafts().cancelEdit(command.update(), edit);
            return new Completion<>(CompletionKind.SUCCESS, null);
        });
        assertThat(service.view(owner).inputs().edit()).isNull();
        assertThat(service.view(owner).inputs().fresh()).isEqualTo(original);
        assertThat(service.view(owner).inputs().fresh().id()).isEqualTo(fresh);
        rejects(STALE, () -> draftForm(edit));
    }

    @ParameterizedTest @EnumSource(value = Action.class, names = {"SWITCH_NEW", "START_EDIT", "START_GAME", "RESUME_GAME", "NEXT_ROUND", "DELETE_ROUND", "SUBSTITUTE"})
    void editBlocksProhibitedExternalActionsAtAdmission(Action action) {
        var form = service.prepareAction(owner, action, Target.round(2, 1));
        newDraft(1);
        editDraft();
        var before = service.view(owner);
        rejects(EDIT_BLOCKED, () -> service.prepareAction(owner, action, Target.round(2, 1)));
        rejects(STALE, () -> service.submit(owner, form, action, null, BODY,
                command -> { throw new AssertionError("prohibited update must not execute"); }));
        assertThat(service.view(owner)).isEqualTo(before);
    }

    @ParameterizedTest @EnumSource(value = Action.class, names = {"UPDATE_INPUT", "SAVE_NEW", "DISCARD_NEW", "END_SESSION"})
    void editFreezesNewRegardlessOfWhichNewActionWasRequested(Action action) {
        UUID fresh = newDraft(1);
        editDraft();
        var form = draftForm(fresh);
        var before = service.view(owner);
        rejects(EDIT_BLOCKED, () -> service.submit(owner, form, action, null, BODY,
                command -> { throw new AssertionError("frozen NEW must not change"); }));
        assertThat(service.view(owner)).isEqualTo(before);
    }

    @Test void pendingOddAndDuplicateIdsAreRetainedWithoutImplementingMonthlyBusinessValidation() {
        var source = new ArrayList<>(List.of(1, 1, 3));
        Input pending = new Input(List.of(1L, 2L, 3L), source, List.of(5), List.of(1, 2, 3), Stage.NEW, null, false);
        source.clear();
        UUID id = newDraft(1);
        retain(id, pending);
        assertThat(service.view(owner).inputs().fresh().data().input().aCardIds()).containsExactly(1, 1, 3);
        assertThat(service.view(owner).inputs().fresh().data().input().bCardIds()).containsExactly(5);
        assertThatThrownBy(() -> pending.aCardIds().add(4)).isInstanceOf(UnsupportedOperationException.class);
        var before = service.view(owner).inputs().fresh();
        service.view(owner); service.view(other);
        assertThat(service.view(owner).inputs().fresh()).isEqualTo(before);
    }

    @Test void staleDraftFormsAndDiscardedDraftsCannotOverwriteOrResurrectInput() {
        UUID id = newDraft(1);
        var old = draftForm(id);
        retain(id, input(4));
        var before = service.view(owner).inputs().fresh();
        rejects(STALE, () -> service.submit(owner, old, Action.UPDATE_INPUT, null, BODY,
                command -> { throw new AssertionError("stale form"); }));
        assertThat(service.view(owner).inputs().fresh()).isEqualTo(before);
        var current = draftForm(id);
        service.submit(owner, current, Action.DISCARD_NEW, null, BODY, command -> {
            service.drafts().discardNew(command.update(), id, true);
            return new Completion<>(CompletionKind.SUCCESS, null);
        });
        rejects(STALE, () -> service.submit(owner, current, Action.UPDATE_INPUT, null, BODY,
                command -> { throw new AssertionError("discarded draft"); }));
        assertThat(service.view(owner).inputs().fresh()).isNull();
    }

    @Test void oldSetupAndWrongResourceIdentifiersAreRejectedAndSelectionIsRetained() {
        var form = service.prepareSetup(owner);
        service.submit(owner, form, Action.UPDATE_INPUT, null, BODY, command -> {
            service.forms().retainSetup(command.update(), form.id(), new GameSetupInput(List.of(3L, 1L, 2L), 9));
            return new Completion<>(CompletionKind.SUCCESS, null);
        });
        var current = service.prepareForm(owner, form.id());
        rejects(STALE, () -> service.submit(owner, form, Action.UPDATE_INPUT, null, BODY,
                command -> { throw new AssertionError("old setup"); }));
        var forged = new FormStore.Form(UUID.randomUUID(), current.kind(), current.target(), current.version());
        rejects(STALE, () -> service.submit(owner, forged, Action.UPDATE_INPUT, null, BODY, c -> null));
        assertThat(service.view(owner).inputs().setup().input()).isEqualTo(new GameSetupInput(List.of(3L, 1L, 2L), 9));
    }

    @Test void newOriginIsValidatedInsideAdmissionBeforeVersionsAreAdvanced() {
        newDraft(1);
        var form = service.prepareAction(owner, Action.SWITCH_NEW, Target.round(2, 1));
        var before = service.view(owner);
        rejects(STALE, () -> service.submit(owner, form, Action.SWITCH_NEW, null, BODY,
                () -> service.drafts().validateNewReference(new DraftRef(UUID.randomUUID(), 0)), c -> null));
        assertThat(service.view(owner)).isEqualTo(before);
    }

    @Test void endCancellationRetainsNewAndApprovedEndClearsAllResourcesAtomically() {
        UUID id = newDraft(1);
        var token = service.issue(owner, draftForm(id), Action.SAVE_NEW);
        var setup = service.prepareSetup(owner);
        var beforeWrongEnd = service.view(owner);
        rejects(APPROVAL_REQUIRED, () -> service.end(owner, setup, true));
        assertThat(service.view(owner)).isEqualTo(beforeWrongEnd);
        var before = service.view(owner).inputs().fresh();
        rejects(END_BLOCKED, () -> control.end(owner, new SessionVersion(control.view(owner).bootId(), control.view(owner).generation())));
        assertThat(service.end(owner, draftForm(id), false)).isFalse();
        assertThat(service.view(owner).inputs().fresh().data()).isEqualTo(before.data());
        assertThat(control.view(owner).ownership()).isEqualTo(UpdateView.Ownership.OWNER);
        assertThat(service.end(owner, draftForm(id), true)).isTrue();
        control.start(other);
        assertThat(service.view(other).inputs().fresh()).isNull();
        assertThat(service.view(other).inputs().setup()).isNull();
        assertThat(service.view(other).inputs().unaccepted()).isEmpty();
        rejects(OTHER_OWNER, () -> service.cancelUnaccepted(owner, token));
    }

    @ParameterizedTest @ValueSource(longs = {1_799_999, 1_800_000, 1_800_001})
    void expiryUsesTheSessionBoundaryAndClearsBothSlotsAndTokensOnlyAtAnUpdate(long millis) {
        newDraft(1);
        UUID edit = editDraft();
        var form = draftForm(edit);
        service.issue(owner, form, Action.SAVE_EDIT);
        long generation = control.view(owner).generation();
        clock.millis(millis);
        service.view(owner); service.view(other);
        assertThat(control.view(owner).generation()).isEqualTo(generation);
        if (millis < 1_800_000) {
            retain(edit, input(9));
            assertThat(control.view(owner).lastUsedAt()).isEqualTo(clock.now);
            assertThat(service.view(owner).inputs().fresh()).isNotNull();
        } else {
            rejects(EXPIRED, () -> service.submit(owner, form, Action.UPDATE_INPUT, null, BODY, c -> null));
            control.start(other);
            assertThat(service.view(other).inputs().fresh()).isNull();
            assertThat(service.view(other).inputs().edit()).isNull();
            assertThat(service.view(other).inputs().unaccepted()).isEmpty();
            rejects(STALE, () -> service.prepareForm(other, edit));
        }
    }

    @Test void allInputWritesRemainHiddenUntilNormalCompletionAndLongExecutionDoesNotExpire() throws Exception {
        UUID id = newDraft(1);
        var form = draftForm(id);
        var before = service.view(owner).inputs();
        paused(() -> service.submit(owner, form, Action.UPDATE_INPUT, null, BODY, command -> {
            service.drafts().retainInput(command.update(), id, input(33));
            pausePoint();
            return new Completion<>(CompletionKind.SUCCESS, null);
        }), () -> {
            clock.millis(1_860_000);
            assertThat(service.view(owner).inputs()).isEqualTo(before);
            assertThat(service.view(owner).operation().inProgress()).isTrue();
            rejects(BUSY, () -> control.start(other));
            rejects(BUSY, () -> service.end(owner, form, true));
        });
        assertThat(service.view(owner).inputs().fresh().data().input().pendingACardIds()).containsExactly(33);
        assertThat(control.view(owner).lastUsedAt()).isEqualTo(clock.now);
    }

    @Test void recoveryPreservesPublishedInputAndDoesNotPermitTimeoutOrEndToReleaseProtection() {
        UUID id = newDraft(1);
        var form = draftForm(id);
        var before = service.view(owner).inputs();
        rejects(RECOVERY_REQUIRED, () -> service.submit(owner, form, Action.UPDATE_INPUT, null, BODY, command -> {
            service.drafts().retainInput(command.update(), id, input(44));
            command.update().requireRecovery();
            return new Completion<>(CompletionKind.SUCCESS, null);
        }));
        clock.millis(7_200_000);
        assertThat(service.view(owner).inputs()).isEqualTo(before);
        rejects(RECOVERY_REQUIRED, () -> control.start(other));
        rejects(RECOVERY_REQUIRED, () -> service.end(owner, form, true));
        assertThat(control.view(owner).lastUsedAt()).isEqualTo(ZERO);
    }

    @Test void restartDoesNotRestoreInputFormsOrTokensAndOtherOwnersCannotReadThem() {
        UUID id = newDraft(1);
        var token = service.issue(owner, draftForm(id), Action.SAVE_NEW);
        assertThat(service.view(other).inputs().fresh()).isNull();
        assertThat(service.view(other).inputs().unaccepted()).isEmpty();
        var restarted = new RoundDraftService(clock);
        restarted.coordinator().start(owner);
        assertThat(restarted.view(owner).inputs().fresh()).isNull();
        rejects(STALE, () -> restarted.submit(owner, token.form(), token.action(), token.value(), BODY, c -> null));
    }

    @Test void issuedTokensAreReusedForCurrentFormsAndAreNotChangedByStatusReadsOrGetPreparation() {
        var form = service.prepareSetup(owner);
        var first = service.issue(owner, form, Action.REGISTER_PLAYER);
        var before = service.view(owner);
        clock.millis(300_000);
        for (int i = 0; i < 10; i++) {
            service.view(owner);
            assertThat(service.issue(owner, form, Action.REGISTER_PLAYER)).isSameAs(first);
            assertThat(service.prepareSetup(owner)).isEqualTo(form);
        }
        assertThat(service.view(owner)).isEqualTo(before);
        assertThat(first.inquiryId().toString()).isNotEqualTo(first.value());
        assertThat(first.toString()).doesNotContain(first.value());
    }

    @ParameterizedTest @ValueSource(strings = {"", "not-issued", "unknown-opaque-token"})
    void missingOrUnknownOperationTokensAreRejectedWithoutRegistrationOrDeadlineExtension(String value) {
        var form = service.prepareSetup(owner);
        var issued = service.issue(owner, form, Action.REGISTER_PLAYER);
        clock.millis(300_000);
        var before = service.view(owner);
        rejects(INVALID_TOKEN, () -> service.submit(owner, form, Action.REGISTER_PLAYER, value, BODY, c -> null));
        rejects(INVALID_TOKEN, () -> service.submit(owner, form, Action.REGISTER_PLAYER, null, BODY, c -> null));
        assertThat(service.view(owner)).isEqualTo(before);
        assertThat(service.issue(owner, form, Action.REGISTER_PLAYER)).isSameAs(issued);
    }

    @Test void tokensRejectOtherOwnerOtherTargetOtherKindAndOtherForm() {
        var setup = service.prepareSetup(owner);
        var issued = service.issue(owner, setup, Action.REGISTER_PLAYER);
        rejects(OTHER_OWNER, () -> service.submit(other, setup, Action.REGISTER_PLAYER, issued.value(), BODY, c -> null));
        var otherTarget = new FormStore.Form(setup.id(), setup.kind(), Target.player(999), setup.version());
        rejects(STALE, () -> service.submit(owner, otherTarget, Action.REGISTER_PLAYER, issued.value(), BODY, c -> null));
        rejects(INVALID_TOKEN, () -> service.submit(owner, setup, Action.START_GAME, issued.value(), BODY, c -> null));
        var another = service.prepareAction(owner, Action.REGISTER_PLAYER, Target.player(1));
        rejects(INVALID_TOKEN, () -> service.submit(owner, another, Action.REGISTER_PLAYER, issued.value(), BODY, c -> null));
        var forgedKind = new FormStore.Form(setup.id(), FormStore.Kind.DRAFT, setup.target(), setup.version());
        rejects(STALE, () -> service.submit(owner, forgedKind, Action.REGISTER_PLAYER, issued.value(), BODY, c -> null));
    }

    @Test void consumingATokenReturnsOnlyAMinimalReceiptAndNeverAllowsSameOrDifferentPayloadReuse() {
        var form = service.prepareSetup(owner);
        var issued = service.issue(owner, form, Action.REGISTER_PLAYER);
        AtomicInteger executed = new AtomicInteger();
        var receipt = service.submit(owner, form, Action.REGISTER_PLAYER, issued.value(), BODY, command -> {
            executed.incrementAndGet();
            return new Completion<>(CompletionKind.SUCCESS, command.receipt());
        }).value();
        assertThat(receipt.requestFingerprint()).matches("[0-9a-f]{64}");
        assertThat(receipt.token()).isSameAs(issued);
        assertThat(receipt.toString()).doesNotContain(issued.value());
        assertThat(service.view(owner).inputs().unaccepted()).isEmpty();
        var latest = service.prepareForm(owner, form.id());
        for (byte[] body : List.of(BODY, "different content".getBytes(StandardCharsets.UTF_8))) {
            rejects(INVALID_TOKEN, () -> service.submit(owner, latest, Action.REGISTER_PLAYER, issued.value(), body,
                    command -> { executed.incrementAndGet(); return new Completion<>(CompletionKind.SUCCESS, null); }));
        }
        assertThat(executed).hasValue(1);
    }

    @ParameterizedTest @EnumSource(value = CompletionKind.class, names = {"INPUT_INVALID", "ROLLBACK_CONFIRMED"})
    void consumedTokensAreNotRestoredForKnownFailures(CompletionKind kind) {
        var form = service.prepareSetup(owner);
        var issued = service.issue(owner, form, Action.REGISTER_PLAYER);
        service.submit(owner, form, Action.REGISTER_PLAYER, issued.value(), BODY, c -> new Completion<>(kind, null));
        var latest = service.prepareForm(owner, form.id());
        rejects(INVALID_TOKEN, () -> service.submit(owner, latest, Action.REGISTER_PLAYER, issued.value(), BODY, c -> null));
        assertThat(service.issue(owner, latest, Action.REGISTER_PLAYER).value()).isNotEqualTo(issued.value());
    }

    @Test void anyAcceptedUpdateInvalidatesOldPendingTokensAcrossAllForms() {
        var setup = service.prepareSetup(owner);
        var issued = service.issue(owner, setup, Action.REGISTER_PLAYER);
        perform(Action.SWITCH_NEW, Target.round(1, 1), c -> null);
        assertThat(service.view(owner).inputs().unaccepted()).isEmpty();
        rejects(STALE, () -> service.submit(owner, setup, Action.REGISTER_PLAYER, issued.value(), BODY, c -> null));
        rejects(INVALID_TOKEN, () -> service.submit(owner, service.prepareForm(owner, setup.id()),
                Action.REGISTER_PLAYER, issued.value(), BODY, c -> null));
    }

    @Test void explicitUnacceptedInvalidationAdvancesGenerationAndRejectsLateOldRequests() {
        var form = service.prepareSetup(owner);
        var issued = service.issue(owner, form, Action.REGISTER_PLAYER);
        long before = control.view(owner).generation();
        service.view(owner); service.view(owner);
        assertThat(service.issue(owner, form, Action.REGISTER_PLAYER)).isSameAs(issued);
        service.cancelUnaccepted(owner, form, issued.action(), issued.value());
        assertThat(control.view(owner).generation()).isEqualTo(before + 1);
        assertThat(service.view(owner).inputs().unaccepted()).isEmpty();
        rejects(STALE, () -> service.submit(owner, form, issued.action(), issued.value(), BODY, c -> null));
        rejects(STALE, () -> service.cancelUnaccepted(owner, issued));
        var latest = service.prepareForm(owner, form.id());
        var next = service.issue(owner, latest, issued.action());
        assertThat(next.value()).isNotEqualTo(issued.value());
    }

    @Test void sameTokenConcurrentRequestsAreRejectedWhileTheFirstStillOwnsTheLock() throws Exception {
        var form = service.prepareSetup(owner);
        var issued = service.issue(owner, form, Action.REGISTER_PLAYER);
        AtomicInteger executed = new AtomicInteger();
        paused(() -> service.submit(owner, form, issued.action(), issued.value(), BODY, command -> {
            executed.incrementAndGet(); pausePoint();
            return new Completion<>(CompletionKind.SUCCESS, null);
        }), () -> {
            rejects(BUSY, () -> service.submit(owner, form, issued.action(), issued.value(), BODY, c -> null));
            rejects(BUSY, () -> service.cancelUnaccepted(owner, issued));
            rejects(BUSY, () -> service.issue(owner, form, issued.action()));
            assertThat(service.view(owner).operation().inProgress()).isTrue();
            assertThat(service.view(owner).inputs().unaccepted()).isEmpty();
        });
        rejects(STALE, () -> service.cancelUnaccepted(owner, issued));
        assertThat(executed).hasValue(1);
    }

    @Test void whenInvalidationWinsTheOldRequestIsNeverExecuted() throws Exception {
        var coordinator = new UpdateCoordinator(clock);
        var draftStore = new DraftStore(coordinator);
        var formStore = new FormStore(coordinator, draftStore);
        var registry = new OperationTokens(coordinator);
        coordinator.start(owner);
        var form = coordinator.prepare(owner, formStore::setup);
        var entry = new FormStore.Entry[1];
        var issued = coordinator.prepare(owner, context -> {
            entry[0] = formStore.resolve(form.id());
            return registry.issue(context, entry[0], Action.REGISTER_PLAYER);
        });
        var checked = new OperationTokens.Validated[1];
        AtomicInteger executed = new AtomicInteger();
        Runnable oldRequest = () -> coordinator.post(owner, () -> formStore.resolve(form.id()).revision(),
                form.version(), () -> registry.validate(entry[0], issued.action(), form.target(), form.version(), issued.value()),
                c -> { executed.incrementAndGet(); return new Completion<>(CompletionKind.SUCCESS, null); });
        paused(() -> coordinator.post(owner, () -> entry[0].revision(), form.version(),
                () -> checked[0] = registry.validate(entry[0], issued.action(), form.target(), form.version(), issued.value()),
                update -> {
                    registry.invalidate(update, checked[0]);
                    pausePoint();
                    return new Completion<>(CompletionKind.SUCCESS, null);
                }), () -> rejects(BUSY, oldRequest));
        rejects(STALE, oldRequest);
        assertThat(executed).hasValue(0);
    }

    @Test void cancellingAConfirmationFormInvalidatesItsTokensAndDoesNotAffectNew() {
        newDraft(1);
        DraftView before = service.view(owner).inputs().fresh();
        var confirmation = service.prepareAction(owner, Action.DELETE_ROUND, Target.round(1, 2));
        var token = service.issue(owner, confirmation, Action.DELETE_ROUND);
        service.submit(owner, confirmation, Action.DELETE_ROUND, token.value(), BODY, command -> {
            service.forms().cancelConfirmation(command.update(), confirmation.id());
            return new Completion<>(CompletionKind.INPUT_INVALID, null);
        });
        assertThat(service.view(owner).inputs().fresh()).isEqualTo(before);
        rejects(STALE, () -> service.prepareForm(owner, confirmation.id()));
        assertThat(service.view(owner).inputs().unaccepted()).isEmpty();
    }

    @Test void capabilitiesFromAnotherCoordinatorCannotMutateTheseStores() {
        var alien = new UpdateCoordinator(clock);
        alien.start(owner);
        var revision = alien.prepare(owner, Preparation::newRevision);
        var version = alien.prepare(owner, p -> p.version(revision));
        assertThatThrownBy(() -> alien.post(owner, revision, version, () -> { }, u -> {
            service.drafts().createNew(u, () -> seed(1, 1));
            return new Completion<>(CompletionKind.SUCCESS, null);
        })).isInstanceOf(IllegalStateException.class);
        assertThat(service.view(owner).inputs().fresh()).isNull();
    }

    @Test void confirmationRevisionRemainsValidWhenCancellationOnlyAdvancesTheFormRevision() {
        UUID id = perform(Action.NEXT_ROUND, Target.round(1, 1), command -> service.drafts().createNew(command.update(), () -> {
            Input confirmed = new Input(List.of(1L, 2L, 3L), List.of(1, 2), List.of(5, 6), null,
                    Stage.C_CONFIRMED, 0L, true);
            return new DraftSeed(1, 1, 12, confirmed, new BaseSnapshot("a".repeat(64)),
                    new ReturnContext(Screen.S02, null, 1L, 1, 0));
        }));
        assertThat(service.end(owner, draftForm(id), false)).isFalse();
        DraftView latest = service.view(owner).inputs().fresh();
        assertThat(latest.data().input().confirmedRevision()).isEqualTo(latest.revision());
        assertThat(latest.data().input().stage()).isEqualTo(Stage.C_CONFIRMED);
        assertThat(latest.data().input().aCardIds()).containsExactly(1, 2);
    }

    @Test void inputPublicationFailureStopsUpdatesAndDoesNotRenewTheLease() {
        AtomicReference<Boolean> fail = new AtomicReference<>(false);
        var coordinator = new UpdateCoordinator(clock, new SessionResources() {
            @Override public void checkEndAllowed() { }
            @Override public void clear(EndReason reason) { }
            @Override public void publish() { if (fail.get()) throw new IllegalStateException("test publication failure"); }
        });
        coordinator.start(owner);
        var revision = coordinator.prepare(owner, Preparation::newRevision);
        var version = coordinator.prepare(owner, p -> p.version(revision));
        fail.set(true);
        clock.millis(300_000);
        assertThatThrownBy(() -> coordinator.post(owner, revision, version, () -> { },
                u -> new Completion<>(CompletionKind.SUCCESS, null))).isInstanceOf(IllegalStateException.class);
        assertThat(coordinator.view(owner).recoveryRequired()).isTrue();
        assertThat(coordinator.view(owner).inProgress()).isFalse();
        assertThat(coordinator.view(owner).lastUsedAt()).isEqualTo(ZERO);
        rejects(RECOVERY_REQUIRED, () -> coordinator.start(other));
    }

    @Test void resourceSnapshotAndOperationMetadataComeFromTheSameAtomicPublication() throws Exception {
        record Payload(int value) implements SessionResources.ReadSnapshot { }
        AtomicReference<Payload> input = new AtomicReference<>(new Payload(0));
        AtomicReference<Thread> blockedReader = new AtomicReference<>();
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch resumeRead = new CountDownLatch(1);
        AtomicBoolean once = new AtomicBoolean();
        Clock controlled = new Clock() {
            @Override public ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(ZoneId zone) { return this; }
            @Override public Instant instant() {
                if (Thread.currentThread() == blockedReader.get() && once.compareAndSet(false, true)) {
                    reading.countDown(); await(resumeRead);
                }
                return ZERO;
            }
        };
        var coordinator = new UpdateCoordinator(controlled, new SessionResources() {
            @Override public void checkEndAllowed() { }
            @Override public void clear(EndReason reason) { }
            @Override public ReadSnapshot snapshot() { return input.get(); }
        });
        coordinator.start(owner);
        var revision = coordinator.prepare(owner, Preparation::newRevision);
        var version = coordinator.prepare(owner, p -> p.version(revision));
        var executor = Executors.newSingleThreadExecutor();
        try {
            var read = executor.submit(() -> {
                blockedReader.set(Thread.currentThread());
                return coordinator.readState(owner);
            });
            assertThat(reading.await(5, TimeUnit.SECONDS)).isTrue();
            coordinator.post(owner, revision, version, () -> { }, u -> {
                input.set(new Payload(1));
                return new Completion<>(CompletionKind.SUCCESS, null);
            });
            resumeRead.countDown();
            var earlier = read.get(5, TimeUnit.SECONDS);
            assertThat(earlier.operation().generation()).isEqualTo(version.generation());
            assertThat(((Payload) earlier.resources()).value()).isEqualTo(0);
            var latest = coordinator.readState(owner);
            assertThat(latest.operation().generation()).isEqualTo(version.generation() + 1);
            assertThat(((Payload) latest.resources()).value()).isEqualTo(1);
        } finally { resumeRead.countDown(); executor.shutdownNow(); }
    }

    private CountDownLatch entered;
    private CountDownLatch release;

    private void pausePoint() { entered.countDown(); await(release); }

    private void paused(Runnable first, Runnable during) throws Exception {
        entered = new CountDownLatch(1); release = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var running = executor.submit(first);
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            executor.submit(during).get(3, TimeUnit.SECONDS);
            release.countDown();
            running.get(5, TimeUnit.SECONDS);
        } finally {
            release.countDown(); executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) throw new AssertionError("latch timeout");
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt(); throw new AssertionError(failure);
        }
    }
}
