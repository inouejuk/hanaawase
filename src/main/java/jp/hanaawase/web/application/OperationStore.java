package jp.hanaawase.web.application;

import java.util.Objects;
import java.util.UUID;

import static jp.hanaawase.web.application.InputModels.*;
import static jp.hanaawase.web.application.UpdateRejectedException.Reason.INVALID_TOKEN;

/** Two accepted records only. Mutations are confined to the one coordinator lock. */
public class OperationStore {
    public enum State {
        UNACCEPTED, REJECTED_BEFORE_EXECUTION, IN_PROGRESS, COMMITTED, ROLLED_BACK, UNKNOWN, RECORD_UNKNOWN
    }

    /** Server-derived IDs and permitted screen only; no arbitrary redirect URL or business input. */
    public record Result(String id, ReturnContext destination) {
        public Result {
            if (id == null || id.isBlank() || id.length() > 128) throw new IllegalArgumentException("Result ID required");
            Objects.requireNonNull(destination);
        }
    }

    /** Public inquiry projection contains neither the secret token nor the request fingerprint. */
    public record Status(UUID inquiryId, State state, Action action, Target target, Result result,
            boolean recoveryRequired, FormStore.Form form) { }

    private record Record(UUID owner, OperationTokens.Receipt receipt, State state, Result result) {
        UUID inquiryId() { return receipt.token().inquiryId(); }
        Status status(boolean recovery) {
            var form = receipt.token().form();
            return new Status(inquiryId(), state, receipt.token().action(), form.target(), result, recovery, form);
        }
        @Override public String toString() { return "OperationRecord[redacted]"; }
    }

    /** Safe immutable projection captured with the coordinator's input/ownership view. */
    record Snapshot(UUID runningOwner, Status running, UUID lastOwner, Status last) {
        static final Snapshot EMPTY = new Snapshot(null, null, null, null);
        Status find(UUID owner, UUID inquiry, boolean recovery) {
            Status found = Objects.equals(owner, runningOwner) && running != null && running.inquiryId().equals(inquiry)
                    ? running : Objects.equals(owner, lastOwner) && last != null && last.inquiryId().equals(inquiry) ? last : null;
            return found == null ? null : new Status(found.inquiryId(), found.state(), found.action(), found.target(),
                    found.result(), recovery, found.form());
        }
    }

    private final UpdateCoordinator control;
    private Record running;
    private Record last;
    // These scalar references detect accidental loss of a required record, without keeping history.
    private UUID requiredRunning;
    private UUID requiredLast;

    OperationStore(UpdateCoordinator control) { this.control = control; }

    void checkIntegrity() {
        control.checkLocked();
        if (!Objects.equals(requiredRunning, running == null ? null : running.inquiryId())
                || !Objects.equals(requiredLast, last == null ? null : last.inquiryId())) {
            throw new IllegalStateException("Required operation record unavailable");
        }
    }

    void begin(UpdateCoordinator.AcceptedUpdate update, OperationTokens.Receipt receipt) {
        update.checkCoordinator(control);
        checkIntegrity();
        if (running != null) throw new IllegalStateException("Operation already running");
        running = new Record(update.leaseId(), Objects.requireNonNull(receipt), State.IN_PROGRESS, null);
        requiredRunning = running.inquiryId();
    }

    void finish(UpdateCoordinator.AcceptedUpdate update, OperationTokens.Receipt receipt, State state, Result result) {
        update.checkCoordinator(control);
        requireRunning(receipt);
        if (state != State.COMMITTED && state != State.ROLLED_BACK && state != State.REJECTED_BEFORE_EXECUTION) {
            throw new IllegalArgumentException("Known terminal outcome required");
        }
        if (state == State.COMMITTED) Objects.requireNonNull(result);
        last = new Record(running.owner(), receipt, state, result);
        requiredLast = last.inquiryId();
        running = null;
        requiredRunning = null;
    }

    /** Used only by the original execution thread, never by an inquiry or a retry. */
    final void unknown(UpdateCoordinator.AcceptedUpdate update, OperationTokens.Receipt receipt) {
        update.checkCoordinator(control);
        // Preserve a completed COMMITTED record if subsequent draft reflection failed.
        if (last != null && last.receipt() == receipt && last.state() == State.COMMITTED) return;
        last = new Record(update.leaseId(), receipt, State.UNKNOWN, null);
        requiredLast = last.inquiryId();
        running = null;
        requiredRunning = null;
    }

    private void requireRunning(OperationTokens.Receipt receipt) {
        checkIntegrity();
        if (running == null || running.receipt() != receipt) throw new IllegalStateException("Running operation unavailable");
    }

    Status replay(UUID owner, FormStore.Form form, Action action, String token, String fingerprint, boolean recovery) {
        control.checkLocked();
        checkIntegrity();
        Record record = last != null && Objects.equals(last.receipt().token().value(), token) ? last
                : running != null && Objects.equals(running.receipt().token().value(), token) ? running : null;
        if (record == null) return null;
        var accepted = record.receipt();
        if (!record.owner().equals(owner) || !accepted.token().form().equals(form)
                || accepted.token().action() != action || !accepted.requestFingerprint().equals(fingerprint)
                || record.state() != State.COMMITTED) throw new UpdateRejectedException(INVALID_TOKEN);
        return record.status(recovery);
    }

    Snapshot snapshot() {
        return new Snapshot(running == null ? null : running.owner(), running == null ? null : running.status(false),
                last == null ? null : last.owner(), last == null ? null : last.status(false));
    }
}
