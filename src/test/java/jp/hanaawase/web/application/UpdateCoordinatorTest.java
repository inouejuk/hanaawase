package jp.hanaawase.web.application;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpSession;
import jp.hanaawase.web.application.UpdateCoordinator.Preparation;

import static jp.hanaawase.web.application.UpdateCoordinator.*;
import static jp.hanaawase.web.application.UpdateRejectedException.Reason.*;
import static org.assertj.core.api.Assertions.*;

class UpdateCoordinatorTest {
    private static final Instant ZERO = Instant.parse("2026-12-07T00:00:00Z");
    private final MutableClock clock = new MutableClock();
    private final UpdateCoordinator control = new UpdateCoordinator(clock);
    private final Caller owner = caller(new MockHttpSession());
    private final Caller other = caller(new MockHttpSession());

    private static final class MutableClock extends Clock {
        private volatile Instant now = ZERO;
        void minutes(long value) { now = ZERO.plusSeconds(value * 60); }
        void millis(long value) { now = ZERO.plusMillis(value); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    private record Form(Revision revision, Version version) { }

    private Form form(UpdateCoordinator coordinator, Caller who) {
        return coordinator.prepare(who, p -> {
            Revision revision = p.newRevision();
            return new Form(revision, p.version(revision));
        });
    }

    private Form start() {
        control.start(owner);
        return form(control, owner);
    }

    private Version latest(Form form) {
        return control.prepare(owner, p -> p.version(form.revision()));
    }

    private Completion<String> post(Form form, CompletionKind kind) {
        return control.post(owner, form.revision(), form.version(), () -> { }, u -> new Completion<>(kind, "kept"));
    }

    private void rejects(UpdateRejectedException.Reason reason, Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(UpdateRejectedException.class,
                failure -> {
                    assertThat(failure.reasonCode()).isEqualTo(reason);
                    assertThat(failure.getStatusCode().value()).isEqualTo(409);
                });
    }

    @Test
    void acquisitionAndExplicitEndAreIndependentOfHttpSession() {
        MockHttpSession http = new MockHttpSession();
        Caller firstTab = caller(http);
        Caller secondTab = caller(http);
        assertThat(control.view(firstTab).ownership()).isEqualTo(UpdateView.Ownership.NONE);
        SessionVersion version = control.start(firstTab);
        assertThat(control.view(secondTab).ownership()).isEqualTo(UpdateView.Ownership.OWNER);
        assertThat(control.view(firstTab).acquiredAt()).isEqualTo(ZERO);
        rejects(ALREADY_OWNED, () -> control.start(secondTab));
        rejects(OTHER_OWNER, () -> control.start(other));
        rejects(OTHER_OWNER, () -> control.end(other, version));
        control.end(secondTab, version);
        assertThat(http.isInvalid()).isFalse();
        assertThat(control.view(firstTab).ownership()).isEqualTo(UpdateView.Ownership.NONE);
        assertThat(control.start(other).generation()).isGreaterThan(version.generation());
    }

    @Test
    void noOwnerOrForgedBodyIdentityCanAuthorizeAnUpdate() {
        rejects(NO_OWNER, () -> control.prepare(owner, p -> "no"));
        Form form = start();
        clock.minutes(10);
        rejects(OTHER_OWNER, () -> control.prepare(other, p -> p.version(form.revision())));
        rejects(OTHER_OWNER, () -> control.post(other, form.revision(), form.version(), () -> { },
                u -> new Completion<>(CompletionKind.SUCCESS, "no")));
        var read = control.view(other);
        assertThat(read.ownership()).isEqualTo(UpdateView.Ownership.OTHER);
        assertThat(read.acquiredAt()).isNull();
        assertThat(read.lastUsedAt()).isNull();
        assertThat(control.view(owner).lastUsedAt()).isEqualTo(ZERO);
    }

    @ParameterizedTest
    @EnumSource(CompletionKind.class)
    void acceptedPostUsesFinishTimeAndDoesNotRewindVersions(CompletionKind kind) {
        Form form = start();
        clock.minutes(10);
        var result = control.post(owner, form.revision(), form.version(), () -> { }, u -> {
            clock.minutes(12);
            return new Completion<>(kind, List.of("input retained"));
        });
        assertThat(result.kind()).isEqualTo(kind);
        assertThat(result.value()).containsExactly("input retained");
        assertThat(control.view(owner).lastUsedAt()).isEqualTo(ZERO.plusSeconds(720));
        Version current = latest(form);
        assertThat(current.generation()).isEqualTo(form.version().generation() + 1);
        assertThat(current.revision()).isEqualTo(form.version().revision() + 1);
        rejects(STALE, () -> post(form, CompletionKind.SUCCESS));
        assertThat(latest(form)).isEqualTo(current);
    }

    @Test
    void oldRevisionAndOldGenerationAreIndependentlyRejected() {
        Form first = start();
        Form second = form(control, owner);
        post(first, CompletionKind.SUCCESS);
        Version current = latest(first);
        rejects(STALE, () -> control.post(owner, first.revision(),
                new Version(current.bootId(), current.generation(), first.version().revision()), () -> { },
                u -> new Completion<>(CompletionKind.SUCCESS, "no")));
        // Revision on a different resource is still current, but its old global generation is not.
        rejects(STALE, () -> post(second, CompletionKind.SUCCESS));
        assertThat(latest(second).revision()).isEqualTo(0);
    }

    @Test
    void oldBootAndOldLeaseCannotBeReusedEvenByTheSameBrowser() {
        Form form = start();
        rejects(STALE, () -> control.post(owner, form.revision(),
                new Version(UUID.randomUUID(), form.version().generation(), 0), () -> { },
                u -> new Completion<>(CompletionKind.SUCCESS, "no")));
        var view = control.view(owner);
        control.end(owner, new SessionVersion(view.bootId(), view.generation()));
        control.start(owner);
        rejects(STALE, () -> control.prepare(owner, p -> p.version(form.revision())));
        assertThat(control.view(owner).recoveryRequired()).isFalse();
        form(control, owner);
    }

    @Test
    void staleEndIsRejectedWithoutLeaseExtension() {
        SessionVersion initial = control.start(owner);
        Form form = form(control, owner);
        post(form, CompletionKind.SUCCESS);
        clock.minutes(5);
        rejects(STALE, () -> control.end(owner, initial));
        assertThat(control.view(owner).lastUsedAt()).isEqualTo(ZERO);
    }

    @Test
    void currentVersionCanBeSubmittedAgainOnlyAfterExplicitRefresh() {
        Form form = start();
        post(form, CompletionKind.SUCCESS);
        Form refreshed = new Form(form.revision(), latest(form));
        post(refreshed, CompletionKind.SUCCESS);
        assertThat(latest(form).revision()).isEqualTo(2);
    }

    @Test
    void admissionRejectionDoesNotChangeVersionsOrDeadline() {
        Form form = start();
        clock.minutes(10);
        rejects(STALE, () -> control.post(owner, form.revision(), form.version(),
                () -> { throw new UpdateRejectedException(STALE); },
                u -> { throw new AssertionError("must not execute"); }));
        assertThat(latest(form)).isEqualTo(form.version());
        assertThat(control.view(owner).lastUsedAt()).isEqualTo(ZERO);
        assertThat(control.view(owner).recoveryRequired()).isFalse();
        post(form, CompletionKind.SUCCESS);
    }

    @Test
    void readsAndSerializedFormPreparationNeverRenewOrAdvanceGeneration() {
        Form form = start();
        var before = control.view(owner);
        clock.minutes(20);
        for (int i = 0; i < 5; i++) {
            control.view(owner);
            control.view(other);
            form(control, owner);
            latest(form);
        }
        assertThat(control.view(owner)).isEqualTo(before);
    }

    @Test
    void formIssuanceAlsoHoldsTheCommonLockWhilePureReadsRemainAvailable() throws Exception {
        Form form = start();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var issuance = executor.submit(() -> control.prepare(owner, p -> {
                entered.countDown();
                await(release);
                return p.newRevision();
            }));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            executor.submit(() -> {
                assertThat(control.view(owner).inProgress()).isTrue();
                assertThat(control.view(other).ownership()).isEqualTo(UpdateView.Ownership.OTHER);
                rejects(BUSY, () -> post(form, CompletionKind.SUCCESS));
                rejects(BUSY, () -> control.prepare(owner, p -> p.newRevision()));
            }).get(3, TimeUnit.SECONDS);
            release.countDown();
            assertThat(issuance.get(5, TimeUnit.SECONDS)).isNotNull();
            assertThat(latest(form)).isEqualTo(form.version());
            assertThat(control.view(owner).lastUsedAt()).isEqualTo(ZERO);
            assertThat(control.view(owner).inProgress()).isFalse();
        } finally { release.countDown(); executor.shutdownNow(); }
    }

    @Test
    void lastInstantBeforeThirtyMinutesIsAccepted() {
        Form form = start();
        clock.millis(1_799_999);
        post(form, CompletionKind.SUCCESS);
        assertThat(control.view(owner).lastUsedAt()).isEqualTo(ZERO.plusMillis(1_799_999));
    }

    @ParameterizedTest
    @ValueSource(longs = {1_800_000, 1_800_001, 1_860_000})
    void atOrAfterThirtyMinutesThePostCannotRescueItself(long elapsed) {
        Form form = start();
        clock.millis(elapsed);
        var expired = control.view(owner);
        assertThat(expired.ownership()).isEqualTo(UpdateView.Ownership.EXPIRED);
        assertThat(expired.lastUsedAt()).isEqualTo(ZERO);
        rejects(EXPIRED, () -> control.prepare(owner, p -> p.newRevision()));
        assertThat(control.view(owner).generation()).isEqualTo(form.version().generation());
        rejects(EXPIRED, () -> post(form, CompletionKind.SUCCESS));
        assertThat(control.view(owner).ownership()).isEqualTo(UpdateView.Ownership.NONE);
        assertThat(control.view(owner).generation()).isEqualTo(form.version().generation() + 1);
        control.start(other);
    }

    @Test
    void expiredLeaseIsCleanedOnAcquisitionNotOnRead() {
        control.start(owner);
        clock.minutes(30);
        assertThat(control.view(other).ownership()).isEqualTo(UpdateView.Ownership.EXPIRED);
        assertThat(control.view(other).generation()).isEqualTo(1);
        assertThat(control.start(other).generation()).isEqualTo(3);
    }

    @Test
    void aThirtyOneMinuteOperationKeepsItsLockAndRenewsAtCompletion() throws Exception {
        Form form = start();
        withPausedPost(form, () -> {
            clock.minutes(31);
            assertThat(control.view(owner).inProgress()).isTrue();
            assertThat(control.view(owner).ownership()).isEqualTo(UpdateView.Ownership.OWNER);
            rejects(BUSY, () -> control.start(other));
            rejects(BUSY, () -> control.end(owner, new SessionVersion(form.version().bootId(), 1)));
        });
        assertThat(control.view(owner).lastUsedAt()).isEqualTo(ZERO.plusSeconds(1860));
        assertThat(control.view(owner).ownership()).isEqualTo(UpdateView.Ownership.OWNER);
        assertThat(control.view(owner).inProgress()).isFalse();
    }

    @Test
    void postStartEndAndIssuanceAllRejectImmediatelyAndNeverAutoRun() throws Exception {
        Form form = start();
        AtomicInteger executed = new AtomicInteger();
        withPausedPost(form, () -> {
            rejects(BUSY, () -> control.post(owner, form.revision(), form.version(), () -> { }, u -> {
                executed.incrementAndGet();
                return new Completion<>(CompletionKind.SUCCESS, "no");
            }));
            rejects(BUSY, () -> control.prepare(owner, p -> { executed.incrementAndGet(); return "no"; }));
            rejects(BUSY, () -> control.start(other));
            rejects(BUSY, () -> control.end(owner, new SessionVersion(form.version().bootId(), 1)));
        });
        assertThat(executed).hasValue(0);
        rejects(STALE, () -> post(form, CompletionKind.SUCCESS));
        assertThat(latest(form).revision()).isEqualTo(1);
    }

    private void withPausedPost(Form form, Runnable during) throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(() -> control.post(owner, form.revision(), form.version(), () -> { }, u -> {
                entered.countDown();
                await(release);
                return new Completion<>(CompletionKind.SUCCESS, "first");
            }));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            // Must complete while the first request still owns the lock. No sleep-based race.
            executor.submit(during).get(3, TimeUnit.SECONDS);
            release.countDown();
            assertThat(first.get(5, TimeUnit.SECONDS).value()).isEqualTo("first");
        } finally {
            release.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) throw new AssertionError("latch timeout");
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError(failure);
        }
    }

    @Test
    void readViewIsOneImmutableSnapshotAndHidesWorkingInput() throws Exception {
        Form form = start();
        UpdateView old = control.view(owner);
        withPausedPost(form, () -> {
            UpdateView running = control.view(owner);
            assertThat(running.inProgress()).isTrue();
            assertThat(running.generation()).isEqualTo(old.generation() + 1);
            assertThat(running.lastUsedAt()).isEqualTo(old.lastUsedAt());
            assertThat(old.inProgress()).isFalse();
            assertThat(control.view(other).lastUsedAt()).isNull();
        });
        assertThat(control.view(owner).inProgress()).isFalse();
        assertThat(old.generation()).isEqualTo(1);
    }

    @Test
    void sameRevisionRacingRequestsExecuteOnlyOnce() throws Exception {
        Form form = start();
        AtomicInteger attempted = new AtomicInteger();
        withPausedPost(form, () -> rejects(BUSY, () -> control.post(owner, form.revision(), form.version(), () -> { }, u -> {
            attempted.incrementAndGet();
            return new Completion<>(CompletionKind.SUCCESS, "no");
        })));
        rejects(STALE, () -> post(form, CompletionKind.SUCCESS));
        assertThat(attempted).hasValue(0);
    }

    @Test
    void unclassifiedExecutionExceptionUnlocksButPermanentlyStopsUpdates() {
        Form form = start();
        assertThatThrownBy(() -> control.post(owner, form.revision(), form.version(), () -> { }, u -> {
            throw new IllegalStateException("test-only uncertainty");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(control.view(owner).inProgress()).isFalse();
        assertThat(control.view(owner).recoveryRequired()).isTrue();
        assertThat(control.view(owner).generation()).isEqualTo(2);
        clock.minutes(90);
        rejects(RECOVERY_REQUIRED, () -> control.start(other));
        rejects(RECOVERY_REQUIRED, () -> control.prepare(owner, p -> "no"));
        rejects(RECOVERY_REQUIRED, () -> post(form, CompletionKind.SUCCESS));
        rejects(RECOVERY_REQUIRED, () -> control.end(owner, new SessionVersion(form.version().bootId(), 2)));
        assertThat(control.view(owner).ownership()).isEqualTo(UpdateView.Ownership.OWNER);
        assertThat(control.view(owner).lastUsedAt()).isEqualTo(ZERO);
    }

    @Test
    void reportedRecoveryDoesNotBecomeNormalThroughTimeOrNewHttpSession() {
        Form form = start();
        rejects(RECOVERY_REQUIRED, () -> control.post(owner, form.revision(), form.version(), () -> { }, u -> {
            clock.minutes(31);
            u.requireRecovery();
            assertThat(control.view(owner).recoveryRequired()).isTrue();
            return new Completion<>(CompletionKind.SUCCESS, "execution stopped");
        }));
        clock.minutes(120);
        rejects(RECOVERY_REQUIRED, () -> control.start(other));
        assertThat(control.view(owner).lastUsedAt()).isEqualTo(ZERO);
    }

    @Test
    void httpSessionLossDoesNotReleaseRunningExecution() throws Exception {
        MockHttpSession http = new MockHttpSession();
        Caller original = caller(http);
        var separate = new UpdateCoordinator(clock);
        separate.start(original);
        Form form = form(separate, original);
        rejects(RECOVERY_REQUIRED, () -> separate.post(original, form.revision(), form.version(), () -> { }, u -> {
            http.invalidate();
            clock.minutes(31);
            rejects(BUSY, () -> separate.start(other));
            u.requireRecovery();
            return new Completion<>(CompletionKind.SUCCESS, "stopped");
        }));
        rejects(RECOVERY_REQUIRED, () -> separate.start(caller(new MockHttpSession())));
    }

    @Test
    void recursiveUpdateIsRejectedWithoutUnlockingTheOuterRequest() {
        Form form = start();
        control.post(owner, form.revision(), form.version(), () -> { }, u -> {
            rejects(BUSY, () -> control.start(other));
            rejects(BUSY, () -> control.prepare(owner, p -> "no"));
            return new Completion<>(CompletionKind.SUCCESS, "done");
        });
        assertThat(control.view(owner).recoveryRequired()).isFalse();
        latest(form);
    }

    @Test
    void callbackCapabilityCannotEscapeItsLockOrThread() throws Exception {
        AtomicReference<Preparation> escaped = new AtomicReference<>();
        control.start(owner);
        control.prepare(owner, p -> { escaped.set(p); return "ok"; });
        assertThatThrownBy(() -> escaped.get().newRevision()).isInstanceOf(IllegalStateException.class);
        var executor = Executors.newSingleThreadExecutor();
        try {
            control.prepare(owner, p -> {
                try {
                    executor.submit(() -> assertThatThrownBy(p::newRevision)
                            .isInstanceOf(IllegalStateException.class)).get(3, TimeUnit.SECONDS);
                } catch (Exception failure) { throw new AssertionError(failure); }
                return "ok";
            });
        } finally { executor.shutdownNow(); }
    }

    @Test
    void endGuardAndCleanupContractPreservesFutureResourcesOnRejection() {
        AtomicInteger cleared = new AtomicInteger();
        AtomicReference<Boolean> blocked = new AtomicReference<>(true);
        var resources = new SessionResources() {
            @Override public void checkEndAllowed() { if (blocked.get()) throw new UpdateRejectedException(END_BLOCKED); }
            @Override public void clear(EndReason reason) { cleared.incrementAndGet(); }
        };
        var separate = new UpdateCoordinator(clock, resources);
        SessionVersion version = separate.start(owner);
        rejects(END_BLOCKED, () -> separate.end(owner, version));
        assertThat(cleared).hasValue(0);
        assertThat(separate.view(owner).generation()).isEqualTo(version.generation());
        blocked.set(false);
        separate.end(owner, version);
        assertThat(cleared).hasValue(1);
        assertThat(separate.view(owner).ownership()).isEqualTo(UpdateView.Ownership.NONE);
    }

    @Test
    void expiryCleanupRunsUnderTheSameLockAndBypassesExplicitEndGuard() {
        AtomicReference<SessionResources.EndReason> cleared = new AtomicReference<>();
        AtomicReference<UpdateCoordinator> ref = new AtomicReference<>();
        var resources = new SessionResources() {
            @Override public void checkEndAllowed() { throw new AssertionError("expiry is not explicit end"); }
            @Override public void clear(EndReason reason) {
                rejects(BUSY, () -> ref.get().start(other));
                cleared.set(reason);
            }
        };
        var separate = new UpdateCoordinator(clock, resources);
        ref.set(separate);
        separate.start(owner);
        clock.minutes(30);
        separate.start(other);
        assertThat(cleared.get()).isEqualTo(SessionResources.EndReason.EXPIRED);
    }

    @Test
    void cleanupFailureDoesNotTransferOwnershipOrRollBackGeneration() {
        var separate = new UpdateCoordinator(clock, new SessionResources() {
            @Override public void checkEndAllowed() { }
            @Override public void clear(EndReason reason) { throw new IllegalStateException("cleanup failed"); }
        });
        SessionVersion version = separate.start(owner);
        assertThatThrownBy(() -> separate.end(owner, version)).isInstanceOf(IllegalStateException.class);
        assertThat(separate.view(owner).generation()).isEqualTo(version.generation() + 1);
        assertThat(separate.view(owner).recoveryRequired()).isTrue();
        rejects(RECOVERY_REQUIRED, () -> separate.start(other));
    }

    @Test
    void staleFormRejectionNearExpiryDoesNotRenewTheLease() {
        Form form = start();
        clock.minutes(5);
        post(form, CompletionKind.SUCCESS);
        clock.millis(2_099_999);
        rejects(STALE, () -> post(form, CompletionKind.SUCCESS));
        assertThat(control.view(owner).lastUsedAt()).isEqualTo(ZERO.plusSeconds(300));
        clock.minutes(35);
        rejects(EXPIRED, () -> post(new Form(form.revision(), latestBeforeExpiry(form)), CompletionKind.SUCCESS));
    }

    private Version latestBeforeExpiry(Form form) {
        return new Version(form.version().bootId(), form.version().generation() + 1, form.version().revision() + 1);
    }

    @Test
    void simultaneousAcquisitionHasOnlyOneOwner() throws Exception {
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger accepted = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();
        var executor = Executors.newFixedThreadPool(2);
        try {
            var attempts = List.of(owner, other).stream().map(who -> executor.submit(() -> {
                ready.countDown();
                await(go);
                try { control.start(who); accepted.incrementAndGet(); }
                catch (UpdateRejectedException failure) {
                    assertThat(failure.reasonCode()).isIn(BUSY, OTHER_OWNER);
                    rejected.incrementAndGet();
                }
            })).toList();
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            for (var attempt : attempts) attempt.get(5, TimeUnit.SECONDS);
            assertThat(accepted).hasValue(1);
            assertThat(rejected).hasValue(1);
            assertThat(control.view(owner).generation()).isEqualTo(1);
        } finally { go.countDown(); executor.shutdownNow(); }
    }
}
