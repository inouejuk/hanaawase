package jp.hanaawase.web.application;

import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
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
    public record Command(AcceptedUpdate update, OperationTokens.Receipt receipt) { }
    private static final Inputs EMPTY = new Inputs(null, null, null, List.of());
    private final UpdateCoordinator control;
    private final DraftStore drafts;
    private final FormStore forms;
    private final OperationTokens tokens;
    private record PublishedInputs(UUID lease, Inputs inputs) implements SessionResources.ReadSnapshot { }
    private final AtomicReference<PublishedInputs> published = new AtomicReference<>(new PublishedInputs(null, EMPTY));

    public RoundDraftService(Clock clock) {
        control = new UpdateCoordinator(clock, new SessionResources() {
            @Override public void checkEndAllowed() { drafts.checkEndAllowed(); }
            @Override public void clear(EndReason reason) {
                drafts.clearForSession(); forms.clearForSession(); tokens.clearForSession();
            }
            @Override public void publish() {
                forms.prune();
                tokens.prune();
                published.set(new PublishedInputs(control.leaseUnderLock(),
                        new Inputs(drafts.newView(), drafts.editView(), forms.setupView(), tokens.statuses())));
            }
            @Override public ReadSnapshot snapshot() { return published.get(); }
        });
        drafts = new DraftStore(control);
        forms = new FormStore(control, drafts);
        tokens = new OperationTokens(control);
    }

    public UpdateCoordinator coordinator() { return control; }
    public DraftStore drafts() { return drafts; }
    public FormStore forms() { return forms; }

    /** Pure read, no issuance or expiry cleanup. Other owners receive no input or inquiry IDs. */
    public View view(Caller caller) {
        UpdateCoordinator.ReadState state = control.readState(caller);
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

    public FormStore.Form prepareForm(Caller caller, UUID id) {
        return control.prepare(caller, context -> forms.refresh(context, id));
    }

    public OperationTokens.Issued issue(Caller caller, FormStore.Form form, Action action) {
        Objects.requireNonNull(form);
        return control.prepare(caller, context -> {
            FormStore.Entry entry = forms.resolve(form.id());
            if (entry.kind() != form.kind()) throw new UpdateRejectedException(STALE);
            forms.checkAction(entry, action, form.target());
            if (!context.version(entry.revision()).equals(form.version())) throw new UpdateRejectedException(STALE);
            return tokens.issue(context, entry, action);
        });
    }

    /**
     * Canonical bytes must be constructed server-side from the actual request by its mapper.
     * Work D must inspect a retained COMMITTED receipt before form lookup for result-only resend.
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

    public void cancelUnaccepted(Caller caller, OperationTokens.Issued issued) {
        Objects.requireNonNull(issued);
        cancelUnaccepted(caller, issued.form(), issued.action(), issued.value());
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
