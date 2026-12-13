package jp.hanaawase.web.application;

import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Supplier;

import static jp.hanaawase.web.application.UpdateRejectedException.Reason.*;

/**
 * One application-wide, non-waiting update entrance. Callbacks run synchronously while locked.
 * Callers must finish transactions/connections and publish immutable business views before
 * returning. This class does not perform DB work, readiness checks, or operation recording.
 */
public final class UpdateCoordinator {
    private static final Duration IDLE_LIMIT = Duration.ofMinutes(30);
    private final Clock clock;
    private final SessionResources resources;
    private final UUID bootId = UUID.randomUUID();
    private final ReentrantLock lock = new ReentrantLock();
    private final AtomicReference<Published> published = new AtomicReference<>();
    // Mutable fields below are exclusively accessed under lock.
    private OperationSession session;
    private long generation;
    private boolean recoveryRequired;
    private boolean renewOnExit;
    // Once immutable publication fails, never retry the callback or partial reflection.
    private boolean publicationFailed;

    /** Trusted identity adapter: never construct an owner from request parameters. */
    public static final class Caller {
        private final String httpSessionId;

        private Caller(String httpSessionId) { this.httpSessionId = httpSessionId; }
        String httpSessionId() { return httpSessionId; }
    }

    public static Caller caller(HttpSession session) {
        return new Caller(Objects.requireNonNull(session).getId());
    }

    /** Per-resource handle kept on the server, not deserialized from an HTTP body. */
    public static final class Revision {
        private final UpdateCoordinator coordinator;
        private final UUID leaseId;
        private long value;

        private Revision(UpdateCoordinator coordinator, UUID leaseId) {
            this.coordinator = coordinator;
            this.leaseId = leaseId;
        }
    }

    public record Version(UUID bootId, long generation, long revision) { }
    public record SessionVersion(UUID bootId, long generation) { }

    /** Only outcomes with a known, completed processing/transaction boundary. */
    public enum CompletionKind { SUCCESS, INPUT_INVALID, ROLLBACK_CONFIRMED }
    public record Completion<T>(CompletionKind kind, T value) {
        public Completion { Objects.requireNonNull(kind); }
    }

    /** Runs additional read-only admission checks (future token, stage, D04, etc.). */
    @FunctionalInterface
    public interface AdmissionCheck { void check(); }

    /** Short-lived capability: cannot be reused outside its callback or on another thread. */
    public class Preparation {
        private final Thread thread = Thread.currentThread();
        private boolean active = true;

        private Preparation() { }

        final void checkActive() {
            if (!active || Thread.currentThread() != thread || !lock.isHeldByCurrentThread()) {
                throw new IllegalStateException("Coordinator callback is no longer active");
            }
        }

        final void checkCoordinator(UpdateCoordinator expected) {
            checkActive();
            if (UpdateCoordinator.this != expected) throw new IllegalStateException("Wrong coordinator");
        }

        final UUID leaseId() { checkActive(); return session.id; }

        public final Revision newRevision() {
            checkActive();
            return new Revision(UpdateCoordinator.this, session.id);
        }

        public final Version version(Revision revision) {
            checkActive();
            checkRevision(revision);
            return new Version(bootId, generation, revision.value);
        }
    }

    public final class AcceptedUpdate extends Preparation {
        private final Revision target;
        private final Version original;
        private boolean committed;

        private AcceptedUpdate(Revision target, Version original) {
            this.target = target;
            this.original = original;
        }

        final void checkTarget(Revision revision) {
            checkActive();
            if (target != revision) reject(STALE);
        }

        final Version previousOrCurrent(Revision revision) {
            checkActive();
            return target == revision ? original : version(revision);
        }

        /** Atomic business end after the caller has explicitly disposed of approved input. */
        final void endSession() {
            checkActive();
            resources.checkEndAllowed();
            clearResources(SessionResources.EndReason.EXPLICIT);
            session = null;
        }

        /** Work D reports uncertainty here; no automatic recovery or DB inference. */
        public void requireRecovery() {
            checkActive();
            recoveryRequired = true;
            publish(true);
        }

        /** Publish IN_PROGRESS or a terminal record without exposing mutable draft data. */
        final void publishProgress() { checkActive(); publish(true); }

        final void markCommitted() { checkActive(); committed = true; }

        final void checkCommitted() {
            checkActive();
            if (!committed) throw new IllegalStateException("Confirmed commit and operation result required");
        }

        final void advanceRelated(Revision revision) {
            checkCommitted();
            checkRevision(revision);
            if (revision != target) revision.value = Math.incrementExact(revision.value);
        }
    }

    private record Published(OperationSession session, long generation,
            boolean inProgress, boolean recoveryRequired, SessionResources.ReadSnapshot resources) { }

    record ReadState(UpdateView operation, UUID ownerLease, SessionResources.ReadSnapshot resources) { }

    public UpdateCoordinator(Clock clock) { this(clock, SessionResources.NONE); }

    public UpdateCoordinator(Clock clock, SessionResources resources) {
        this.clock = Objects.requireNonNull(clock);
        this.resources = Objects.requireNonNull(resources);
        publish(false);
    }

    /** Pure read: no lock, expiry cleanup, lease renewal, or mutable business data. */
    public boolean recoveryRequired() { return published.get().recoveryRequired(); }

    /** S06 may be opened without a session, including between COMMIT and publication. */
    public boolean inProgress() { return published.get().inProgress(); }

    /** Pure read: no lock, expiry cleanup, lease renewal, or mutable business data. */
    public UpdateView view(Caller caller) {
        return readState(caller).operation();
    }

    final ReadState readState(Caller caller) {
        Objects.requireNonNull(caller);
        Published state = published.get();
        OperationSession lease = state.session();
        boolean owner = lease != null && lease.owns(caller);
        var ownership = lease == null ? UpdateView.Ownership.NONE
                : !state.inProgress() && !state.recoveryRequired() && expired(lease, clock.instant())
                        ? UpdateView.Ownership.EXPIRED
                        : owner ? UpdateView.Ownership.OWNER : UpdateView.Ownership.OTHER;
        var operation = new UpdateView(bootId, state.generation(), ownership, state.inProgress(),
                state.recoveryRequired(), owner ? lease.acquiredAt : null, owner ? lease.lastUsedAt : null);
        return new ReadState(operation, owner ? lease.id : null, state.resources());
    }

    public SessionVersion start(Caller caller) {
        Objects.requireNonNull(caller);
        return locked(() -> {
            ensureRunning();
            cleanExpired();
            if (session != null) reject(session.owns(caller) ? ALREADY_OWNED : OTHER_OWNER);
            long next = Math.incrementExact(generation);
            session = new OperationSession(caller.httpSessionId(), clock.instant());
            generation = next;
            return new SessionVersion(bootId, generation);
        });
    }

    public void end(Caller caller, SessionVersion expected) {
        locked(() -> {
            ensureOwner(caller, true);
            if (expected == null || !bootId.equals(expected.bootId()) || generation != expected.generation()) {
                reject(STALE);
            }
            resources.checkEndAllowed();
            generation = Math.incrementExact(generation);
            clearResources(SessionResources.EndReason.EXPLICIT);
            session = null;
            return null;
        });
    }

    /**
     * Form issuance is serialized but does not renew the lease or advance versions.
     * Expected rejection must precede mutation; other failures stop updates conservatively.
     */
    public <T> T prepare(Caller caller, Function<Preparation, T> action) {
        Objects.requireNonNull(action);
        return locked(() -> {
            ensureOwner(caller, false);
            var context = new Preparation();
            try { return action.apply(context); }
            catch (UpdateRejectedException rejection) { throw rejection; }
            catch (RuntimeException | Error failure) {
                recoveryRequired = true;
                throw failure;
            } finally { context.active = false; }
        });
    }

    /** CSRF is validated by Spring Security before reaching this entrance. */
    public <T> Completion<T> post(Caller caller, Revision revision, Version expected,
            AdmissionCheck admission, Function<AcceptedUpdate, Completion<T>> action) {
        return post(caller, () -> revision, expected, admission, action);
    }

    /** Resolve server-held form/draft identity inside the same admission lock. */
    public <T> Completion<T> post(Caller caller, Supplier<Revision> resolver, Version expected,
            AdmissionCheck admission, Function<AcceptedUpdate, Completion<T>> action) {
        return postWithReplay(caller, resolver, expected, admission, null, action);
    }

    /** Result-only replay is checked after ownership and before resolving a possibly released draft. */
    final <T> Completion<T> postWithReplay(Caller caller, Supplier<Revision> resolver, Version expected,
            AdmissionCheck admission, Supplier<Completion<T>> replay, Function<AcceptedUpdate, Completion<T>> action) {
        Objects.requireNonNull(resolver);
        Objects.requireNonNull(admission);
        Objects.requireNonNull(action);
        return locked(() -> {
            if (replay != null) {
                ensureReplayOwner(caller);
                Completion<T> retained = replay.get();
                if (retained != null) return retained;
            }
            ensureOwner(caller, true);
            Revision revision = resolver.get();
            checkRevision(revision);
            if (expected == null || !bootId.equals(expected.bootId())
                    || generation != expected.generation() || revision.value != expected.revision()) reject(STALE);
            admission.check();
            long nextGeneration = Math.incrementExact(generation);
            long nextRevision = Math.incrementExact(revision.value);
            generation = nextGeneration;
            revision.value = nextRevision;
            // DB acceptance publishes the new generation together with its consumed receipt/record.
            if (replay == null) publish(true);
            var context = new AcceptedUpdate(revision, expected);
            try {
                Completion<T> result = Objects.requireNonNull(action.apply(context));
                if (recoveryRequired) reject(RECOVERY_REQUIRED);
                renewOnExit = session != null;
                return result;
            } catch (RuntimeException | Error failure) {
                // A thrown exception is not evidence of rollback. Never transfer ownership.
                recoveryRequired = true;
                throw failure;
            } finally { ((Preparation) context).active = false; }
        });
    }

    private <T> T locked(Supplier<T> action) {
        // ReentrantLock itself permits recursion; a second request/callback must not.
        if (lock.isHeldByCurrentThread() || !lock.tryLock()) {
            throw new UpdateRejectedException(BUSY);
        }
        try {
            renewOnExit = false;
            publish(true);
            return action.get();
        }
        finally {
            try {
                if (!recoveryRequired) {
                    resources.publish();
                    if (renewOnExit) session = session.usedAt(clock.instant());
                }
            } catch (RuntimeException | Error failure) {
                recoveryRequired = true;
                throw failure;
            } finally {
                renewOnExit = false;
                try { publish(false); }
                finally { lock.unlock(); }
            }
        }
    }

    final void checkLocked() {
        if (!lock.isHeldByCurrentThread()) throw new IllegalStateException("Coordinator lock required");
    }

    final Version versionOf(Revision revision) {
        checkLocked();
        checkRevision(revision);
        return new Version(bootId, generation, revision.value);
    }

    final boolean isCurrent(Revision revision, Version version) {
        checkLocked();
        return session != null && revision.coordinator == this && revision.leaseId.equals(session.id)
                && bootId.equals(version.bootId()) && generation == version.generation()
                && revision.value == version.revision();
    }

    final UUID leaseUnderLock() { checkLocked(); return session == null ? null : session.id; }

    final boolean recoveryUnderLock() { checkLocked(); return recoveryRequired; }

    private void ensureRunning() {
        if (recoveryRequired) reject(RECOVERY_REQUIRED);
        try { resources.checkIntegrity(); }
        catch (RuntimeException | Error failure) {
            recoveryRequired = true;
            reject(RECOVERY_REQUIRED);
        }
    }

    private void ensureReplayOwner(Caller caller) {
        Objects.requireNonNull(caller);
        // Check protection before expiry cleanup; lost required records must never release input.
        try { resources.checkIntegrity(); }
        catch (RuntimeException | Error failure) {
            recoveryRequired = true;
            reject(RECOVERY_REQUIRED);
        }
        if (!recoveryRequired && session != null && expired(session, clock.instant())) {
            cleanExpired();
            reject(EXPIRED);
        }
        if (session == null) reject(NO_OWNER);
        if (!session.owns(caller)) reject(OTHER_OWNER);
    }

    private void ensureOwner(Caller caller, boolean cleanup) {
        Objects.requireNonNull(caller);
        ensureRunning();
        if (session != null && expired(session, clock.instant())) {
            if (cleanup) cleanExpired();
            reject(EXPIRED);
        }
        if (session == null) reject(NO_OWNER);
        if (!session.owns(caller)) reject(OTHER_OWNER);
    }

    private void checkRevision(Revision revision) {
        if (revision == null || revision.coordinator != this || !revision.leaseId.equals(session.id)) reject(STALE);
    }

    private void cleanExpired() {
        if (session != null && expired(session, clock.instant())) {
            generation = Math.incrementExact(generation);
            clearResources(SessionResources.EndReason.EXPIRED);
            session = null;
        }
    }

    private void clearResources(SessionResources.EndReason reason) {
        try { resources.clear(reason); }
        catch (RuntimeException | Error failure) {
            recoveryRequired = true;
            throw failure;
        }
    }

    private static boolean expired(OperationSession session, Instant now) {
        return !now.isBefore(session.lastUsedAt.plus(IDLE_LIMIT));
    }

    private void publish(boolean inProgress) {
        if (publicationFailed) {
            Published previous = published.get();
            published.set(new Published(session, generation, inProgress, true, previous.resources()));
            return;
        }
        SessionResources.ReadSnapshot snapshot;
        try { snapshot = resources.snapshot(); }
        catch (RuntimeException | Error failure) {
            recoveryRequired = true;
            publicationFailed = true;
            Published previous = published.get();
            published.set(new Published(session, generation, inProgress, true,
                    previous == null ? SessionResources.EMPTY_SNAPSHOT : previous.resources()));
            throw failure;
        }
        published.set(new Published(session, generation, inProgress, recoveryRequired, snapshot));
    }

    private static void reject(UpdateRejectedException.Reason reason) {
        throw new UpdateRejectedException(reason);
    }
}
