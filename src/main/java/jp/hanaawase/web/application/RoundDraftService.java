package jp.hanaawase.web.application;

import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Consumer;
import jp.hanaawase.web.application.UpdateCoordinator.AcceptedUpdate;
import jp.hanaawase.web.application.UpdateCoordinator.Caller;
import jp.hanaawase.web.application.UpdateCoordinator.Completion;
import jp.hanaawase.web.application.UpdateCoordinator.CompletionKind;

import static jp.hanaawase.web.application.InputModels.*;
import static jp.hanaawase.web.application.UpdateRejectedException.Reason.*;

/** Shared input/frame infrastructure only; publishes no business route and does no DB work. */
public final class RoundDraftService {
    public record Inputs(DraftView fresh, DraftView edit, GameSetupState setup,
            List<OperationTokens.UnacceptedStatus> unaccepted) {
        public Inputs { unaccepted = List.copyOf(unaccepted); }
    }
    public record View(UpdateView operation, Inputs inputs) { }
    public record Inquiry(OperationStore.Status status, View view) { }
    public record Command(AcceptedUpdate update, OperationTokens.Receipt receipt) { }
    private static final Inputs EMPTY = new Inputs(null, null, null, List.of());
    private final UpdateCoordinator control;
    private final DraftStore drafts;
    private final FormStore forms;
    private final OperationTokens tokens;
    private final OperationStore operations;
    private record PublishedInputs(UUID lease, Inputs inputs, OperationStore.Snapshot operations) implements SessionResources.ReadSnapshot { }
    private final AtomicReference<PublishedInputs> published = new AtomicReference<>(
            new PublishedInputs(null, EMPTY, OperationStore.Snapshot.EMPTY));

    public RoundDraftService(Clock clock) {
        this(clock, OperationStore::new);
    }

    RoundDraftService(Clock clock, Function<UpdateCoordinator, OperationStore> storeFactory) {
        control = new UpdateCoordinator(clock, new SessionResources() {
            @Override public void checkIntegrity() { operations.checkIntegrity(); }
            @Override public void checkEndAllowed() { drafts.checkEndAllowed(); }
            @Override public void clear(EndReason reason) {
                drafts.clearForSession(); forms.clearForSession(); tokens.clearForSession();
            }
            @Override public void publish() {
                forms.prune();
                tokens.prune();
                published.set(new PublishedInputs(control.leaseUnderLock(),
                        new Inputs(drafts.newView(), drafts.editView(), forms.setupView(), tokens.statuses()), operations.snapshot()));
            }
            @Override public ReadSnapshot snapshot() {
                PublishedInputs inputs = published.get();
                return new PublishedInputs(inputs.lease(), inputs.inputs(),
                        operations == null ? OperationStore.Snapshot.EMPTY : operations.snapshot());
            }
        });
        drafts = new DraftStore(control);
        forms = new FormStore(control, drafts);
        tokens = new OperationTokens(control);
        operations = Objects.requireNonNull(storeFactory.apply(control));
    }

    public UpdateCoordinator coordinator() { return control; }
    public DraftStore drafts() { return drafts; }
    public FormStore forms() { return forms; }

    /** Continuity is known only for the owner's retained committed save. */
    boolean followsSave(Caller caller, long gameId, int next) {
        if (next <= 1) return false;
        var inquiry = lastRoundInquiry(caller);
        if (inquiry == null) return false;
        var last = status(caller, inquiry);
        return last.action() == Action.SAVE_NEW && last.state() == OperationStore.State.COMMITTED
                && Target.round(gameId, next - 1).equals(last.target());
    }

    /** Pure manual inquiry: no locks, DB inference, cleanup, issuance, or lease renewal. */
    public OperationStore.Status status(Caller caller, UUID inquiryId) {
        return status(control.readState(caller), inquiryId);
    }

    /** Read the record and its publication state together, even across a failed reflection. */
    public Inquiry inquiry(Caller caller, UUID inquiryId) {
        var state = control.readState(caller);
        return new Inquiry(status(state, inquiryId), view(state));
    }

    private static OperationStore.Status status(UpdateCoordinator.ReadState state, UUID inquiryId) {
        Objects.requireNonNull(inquiryId);
        var snapshot = (PublishedInputs) state.resources();
        boolean recovery = state.operation().recoveryRequired();
        if (state.operation().ownership() == UpdateView.Ownership.OWNER) {
            var found = snapshot.operations().find(state.ownerLease(), inquiryId, recovery);
            if (found != null) return found;
            if (!state.operation().inProgress() && !recovery && Objects.equals(state.ownerLease(), snapshot.lease())) {
                for (var pending : snapshot.inputs().unaccepted()) {
                    if (pending.inquiryId().equals(inquiryId)) return new OperationStore.Status(inquiryId,
                            OperationStore.State.UNACCEPTED, null, null, null, false, null);
                }
            }
        }
        return new OperationStore.Status(inquiryId, OperationStore.State.RECORD_UNKNOWN, null, null, null, recovery, null);
    }

    /** S01 can recover the inquiry link after a lost POST response, even after draft release. */
    public UUID lastRoundInquiry(Caller caller) {
        var record = latest(caller).status();
        return record != null && (record.action() == Action.SAVE_NEW || record.action() == Action.SAVE_EDIT)
                ? record.inquiryId() : null;
    }

    /** Capture a notice together with the exact draft it describes. No record is visible to other owners. */
    public Inquiry latest(Caller caller) {
        var state = control.readState(caller);
        var view = view(state);
        if (state.operation().ownership() != UpdateView.Ownership.OWNER) return new Inquiry(null, view);
        var records = ((PublishedInputs) state.resources()).operations();
        var record = records.running() != null ? records.running() : records.last();
        return new Inquiry(record == null ? null : records.find(state.ownerLease(), record.inquiryId(),
                state.operation().recoveryRequired()), view);
    }

    /** Pure read, no issuance or expiry cleanup. Other owners receive no input or inquiry IDs. */
    public View view(Caller caller) {
        return view(control.readState(caller));
    }

    private static View view(UpdateCoordinator.ReadState state) {
        PublishedInputs snapshot = (PublishedInputs) state.resources();
        UpdateView operation = state.operation();
        Inputs visible = operation.ownership() == UpdateView.Ownership.OWNER
                && Objects.equals(state.ownerLease(), snapshot.lease()) ? snapshot.inputs() : EMPTY;
        // A prior snapshot's whitelist must not claim non-acceptance during execution/uncertainty.
        if (operation.inProgress() || operation.recoveryRequired()) {
            visible = new Inputs(visible.fresh(), visible.edit(), visible.setup(), List.of());
        }
        return new View(operation, visible);
    }

    public FormStore.Form prepareSetup(Caller caller) {
        return control.prepare(caller, context -> {
            drafts.checkAction(Action.UPDATE_INPUT, null);
            return forms.setup(context);
        });
    }

    public FormStore.Form prepareAction(Caller caller, Action action, Target target) {
        return control.prepare(caller, context -> {
            drafts.checkAction(action, null);
            return forms.confirmation(context, action, target);
        });
    }

    /** Retain the ordered setup and bind the confirmation token before publishing the new revision. */
    public OperationTokens.Issued prepareSetupCommand(Caller caller, FormStore.Form setup,
            GameSetupInput input, Action action, Target target) {
        return submit(caller, setup, Action.UPDATE_INPUT, null, new byte[0], command -> {
            var update = command.update();
            forms.retainSetup(update, setup.id(), input);
            var form = target.subject() == Subject.PLAYER
                    ? forms.playerConfirmation(update, action, target) : forms.setup(update);
            var entry = forms.resolve(form.id());
            forms.checkAction(entry, action, target);
            return new Completion<>(CompletionKind.SUCCESS, tokens.issue(update, entry, action));
        }).value();
    }

    public FormStore.Form prepareForm(Caller caller, UUID id) {
        return control.prepare(caller, context -> forms.refresh(context, id));
    }

    public OperationTokens.Issued issue(Caller caller, FormStore.Form form, Action action) {
        return issue(caller, form, action, null);
    }

    OperationTokens.Issued issue(Caller caller, FormStore.Form form, Action action, String discardApproval) {
        Objects.requireNonNull(form);
        return control.prepare(caller, context -> issue(context, form, action, discardApproval));
    }

    OperationTokens.Issued issue(UpdateCoordinator.Preparation context, FormStore.Form form,
            Action action, String discardApproval) {
        FormStore.Entry entry = forms.resolve(form.id());
        if (entry.kind() != form.kind()) throw new UpdateRejectedException(STALE);
        forms.checkAction(entry, action, form.target());
        if (!context.version(entry.revision()).equals(form.version())) throw new UpdateRejectedException(STALE);
        return tokens.issue(context, entry, action, discardApproval);
    }

    /**
     * Canonical bytes must be constructed server-side from the actual request by its mapper.
     * Memory-only callback. Receipt proves token consumption, never a DB outcome.
     * DB work must use updateDatabase, which observes transactions and retains accepted outcomes.
     */
    public <T> Completion<T> submit(Caller caller, FormStore.Form form, Action action, String operationToken,
            byte[] canonicalRequest, Function<Command, Completion<T>> work) {
        return submit(caller, form, action, operationToken, canonicalRequest, () -> { }, work);
    }

    public <T> Completion<T> submit(Caller caller, FormStore.Form form, Action action, String operationToken,
            byte[] canonicalRequest, UpdateCoordinator.AdmissionCheck admission, Function<Command, Completion<T>> work) {
        Objects.requireNonNull(form);
        Objects.requireNonNull(work);
        byte[] canonical = Objects.requireNonNull(canonicalRequest).clone();
        var selected = new FormStore.Entry[1];
        var validated = new OperationTokens.Validated[1];
        return control.post(caller, () -> {
            selected[0] = forms.resolve(form.id());
            return selected[0].revision();
        }, form.version(), () -> {
            if (selected[0].kind() != form.kind()) throw new UpdateRejectedException(STALE);
            forms.checkAction(selected[0], action, form.target());
            if (action.tokenRequired() || operationToken != null) {
                validated[0] = tokens.validate(selected[0], action, form.target(), form.version(), operationToken);
            }
            admission.check();
        }, update -> {
            OperationTokens.Receipt receipt = validated[0] == null ? null : tokens.consume(update, validated[0], canonical);
            return work.apply(new Command(update, receipt));
        });
    }

    public UUID cancelInquiry(Caller caller, UUID inquiryId) {
        var issued = control.prepare(caller, context -> tokens.pendingInquiry(inquiryId));
        cancelUnaccepted(caller, issued);
        return issued.action() == Action.SUBSTITUTE || issued.action() == Action.SAVE_EDIT ? issued.form().id() : null;
    }

    /** Admission only, after validation of the token against the current form and action. */
    String checkInquiry(UUID inquiryId, String operationToken) {
        return tokens.pendingApproval(inquiryId, operationToken);
    }

    public void cancelUnaccepted(Caller caller, OperationTokens.Issued issued) {
        Objects.requireNonNull(issued);
        cancelUnaccepted(caller, issued.form(), issued.action(), issued.value());
    }

    /** Shared DB entrance. CSRF has already been verified by Spring Security. */
    public <T> OperationStore.Status updateDatabase(Caller caller, FormStore.Form form, Action action,
            String operationToken, byte[] canonicalRequest, DatabaseUpdate<T> plan) {
        return updateDatabase(caller, form, action, operationToken, canonicalRequest, plan, ignored -> {});
    }

    /** A vanished edit target may be closed only after confirmed rollback and connection close. */
    <T> OperationStore.Status updateDatabase(Caller caller, FormStore.Form form, Action action,
            String operationToken, byte[] canonicalRequest, DatabaseUpdate<T> plan, Consumer<AcceptedUpdate> rolledBack) {
        Objects.requireNonNull(form);
        Objects.requireNonNull(plan);
        if (!action.tokenRequired()) throw new IllegalArgumentException("DB action required");
        String fingerprint = OperationTokens.fingerprint(Objects.requireNonNull(canonicalRequest).clone());
        var selected = new FormStore.Entry[1];
        var validated = new OperationTokens.Validated[1];
        return control.postWithReplay(caller, () -> {
            selected[0] = forms.resolve(form.id());
            return selected[0].revision();
        }, form.version(), () -> {
            if (selected[0].kind() != form.kind()) throw new UpdateRejectedException(STALE);
            forms.checkAction(selected[0], action, form.target());
            validated[0] = tokens.validate(selected[0], action, form.target(), form.version(), operationToken);
            plan.admission().check();
        }, () -> {
            var retained = operations.replay(control.leaseUnderLock(), form, action, operationToken, fingerprint,
                    control.recoveryUnderLock());
            return retained == null ? null : new Completion<>(CompletionKind.SUCCESS, retained);
        }, update -> {
            // The receipt stores only the digest; canonical bytes and the plan live for this call only.
            var receipt = tokens.consumeFingerprint(update, validated[0], fingerprint);
            try {
                operations.begin(update, receipt);
                update.publishProgress();
                if (!plan.validInput().getAsBoolean()) {
                    operations.finish(update, receipt, OperationStore.State.REJECTED_BEFORE_EXECUTION, null);
                    return new Completion<>(CompletionKind.INPUT_INVALID, terminal(receipt));
                }
                var outcome = plan.transaction().execute(update, plan.work());
                switch (outcome.state()) {
                    case NOT_STARTED -> operations.finish(update, receipt, OperationStore.State.REJECTED_BEFORE_EXECUTION, null);
                    case ROLLED_BACK -> {
                        operations.finish(update, receipt, OperationStore.State.ROLLED_BACK, null);
                        rolledBack.accept(update);
                    }
                    case UNKNOWN -> {
                        operations.unknown(update, receipt);
                        update.requireRecovery();
                    }
                    case COMMITTED -> {
                        operations.finish(update, receipt, OperationStore.State.COMMITTED, plan.result().apply(outcome.value()));
                        update.markCommitted();
                        update.publishProgress();
                        plan.reflect().accept(update, outcome.value());
                    }
                }
                return new Completion<>(outcome.state() == JdbcUpdateTransaction.State.ROLLED_BACK
                        ? CompletionKind.ROLLBACK_CONFIRMED : CompletionKind.SUCCESS, terminal(receipt));
            } catch (RuntimeException | Error failure) {
                operations.unknown(update, receipt);
                update.requireRecovery();
                throw failure;
            }
        }).value();
    }

    private OperationStore.Status terminal(OperationTokens.Receipt receipt) {
        return operations.snapshot().find(control.leaseUnderLock(), receipt.token().inquiryId(), control.recoveryUnderLock());
    }

    public void cancelUnaccepted(Caller caller, FormStore.Form form, Action action, String token) {
        Objects.requireNonNull(form);
        var selected = new FormStore.Entry[1];
        var validated = new OperationTokens.Validated[1];
        control.post(caller, () -> {
            selected[0] = forms.resolve(form.id());
            return selected[0].revision();
        }, form.version(), () -> {
            if (selected[0].kind() != form.kind()) throw new UpdateRejectedException(STALE);
            forms.checkAction(selected[0], action, form.target());
            validated[0] = tokens.validate(selected[0], action, form.target(), form.version(), token);
        }, update -> {
            tokens.invalidate(update, validated[0]);
            return new Completion<>(CompletionKind.SUCCESS, null);
        });
    }

    /** End approval is bound to the current NEW form/version, and disposal and end are atomic. */
    public boolean end(Caller caller, FormStore.Form form, boolean discardApproved) {
        return submit(caller, form, Action.END_SESSION, null, new byte[0], command -> {
            if (form.kind() == FormStore.Kind.DRAFT) {
                if (!drafts.discardNew(command.update(), form.id(), discardApproved)) {
                    return new Completion<>(CompletionKind.SUCCESS, false);
                }
            }
            command.update().endSession();
            return new Completion<>(CompletionKind.SUCCESS, true);
        }).value();
    }
}
