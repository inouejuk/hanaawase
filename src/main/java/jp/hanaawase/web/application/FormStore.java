package jp.hanaawase.web.application;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import jp.hanaawase.web.application.UpdateCoordinator.AcceptedUpdate;
import jp.hanaawase.web.application.UpdateCoordinator.Preparation;
import jp.hanaawase.web.application.UpdateCoordinator.Revision;
import jp.hanaawase.web.application.UpdateCoordinator.Version;

import static jp.hanaawase.web.application.InputModels.*;
import static jp.hanaawase.web.application.UpdateRejectedException.Reason.STALE;

/** Server-held form identities. Looking up an unknown form never creates it. */
public final class FormStore {
    public enum Kind { SETUP, DRAFT, CONFIRMATION }
    public record Form(UUID id, Kind kind, Target target, Version version) { }
    private record Key(Action action, Target target) { }
    record RoundConfirmation(DraftRef previous, int totalRounds, BaseSnapshot base, ReturnContext back) { }
    record Entry(UUID id, Kind kind, Target target, Revision revision, Set<Action> allowed, RoundConfirmation round) {
        Entry(UUID id, Kind kind, Target target, Revision revision, Set<Action> allowed) {
            this(id, kind, target, revision, allowed, null);
        }
    }
    private static final Set<Action> SETUP_ACTIONS = Set.of(Action.UPDATE_INPUT, Action.REGISTER_PLAYER,
            Action.START_GAME, Action.END_SESSION);
    private static final Set<Action> NEW_ACTIONS = Set.of(Action.UPDATE_INPUT, Action.DISCARD_NEW,
            Action.SAVE_NEW, Action.SUBSTITUTE, Action.END_SESSION);
    private static final Set<Action> EDIT_ACTIONS = Set.of(Action.UPDATE_INPUT, Action.SAVE_EDIT, Action.CANCEL_EDIT);
    private final UpdateCoordinator control;
    private final DraftStore drafts;
    private final Map<Key, Entry> confirmations = new HashMap<>();
    private final Map<UUID, Version> displayed = new HashMap<>();
    private Entry setup;
    private GameSetupInput setupInput;

    FormStore(UpdateCoordinator control, DraftStore drafts) { this.control = control; this.drafts = drafts; }

    Form setup(Preparation context) {
        context.checkCoordinator(control);
        if (setup == null) {
            UUID id = UUID.randomUUID();
            setup = new Entry(id, Kind.SETUP, Target.setup(id), context.newRevision(), SETUP_ACTIONS);
            setupInput = new GameSetupInput(java.util.List.of(), 12);
        }
        return form(context, setup);
    }

    /** Target must already have been validated by the responsible business service. */
    Form confirmation(Preparation context, Action action, Target target) {
        context.checkCoordinator(control);
        Objects.requireNonNull(action);
        Objects.requireNonNull(target);
        var key = new Key(action, target);
        Entry entry = confirmations.computeIfAbsent(key,
                ignored -> new Entry(UUID.randomUUID(), Kind.CONFIRMATION, target, context.newRevision(), Set.of(action)));
        return form(context, entry);
    }

    /** A changed display must not silently rebind a previously issued S11 or D05 form. */
    Form confirmRound(Preparation context, Action action, Target target, RoundConfirmation round) {
        context.checkCoordinator(control);
        if (action != Action.START_EDIT && action != Action.DELETE_ROUND) throw new IllegalArgumentException();
        var key = new Key(action, target);
        var entry = confirmations.get(key);
        if (entry == null || !round.equals(entry.round())) {
            if (entry != null) displayed.remove(entry.id());
            entry = new Entry(UUID.randomUUID(), Kind.CONFIRMATION, target, context.newRevision(),
                    Set.of(action), round);
            confirmations.put(key, entry);
        }
        return form(context, entry);
    }

    Form playerConfirmation(Preparation context, Action action, Target target) {
        context.checkCoordinator(control);
        if (setup == null) throw new UpdateRejectedException(STALE);
        var key = new Key(action, target);
        var entry = new Entry(UUID.randomUUID(), Kind.CONFIRMATION, target, setup.revision(), Set.of(action));
        var previous = confirmations.put(key, entry);
        if (previous != null) displayed.remove(previous.id());
        return form(context, entry);
    }

    void checkSetup(UUID id, GameSetupInput expected) {
        control.checkLocked();
        if (setup == null || !setup.id().equals(id) || !setupInput.equals(expected)) throw new UpdateRejectedException(STALE);
    }

    void finishSetup(AcceptedUpdate update) {
        update.checkCommitted();
        update.checkTarget(setup.revision());
        setup = null;
        setupInput = null;
    }

    Form refresh(Preparation context, UUID id) {
        context.checkCoordinator(control);
        return form(context, resolve(id));
    }

    private Form form(Preparation context, Entry entry) {
        Version version = context.version(entry.revision());
        if (entry.kind() == Kind.CONFIRMATION) displayed.put(entry.id(), version);
        return new Form(entry.id(), entry.kind(), entry.target(), version);
    }

    Entry resolve(UUID id) {
        control.checkLocked();
        if (setup != null && setup.id().equals(id)) return setup;
        for (Entry entry : confirmations.values()) if (entry.id().equals(id)) return entry;
        DraftStore.Entry draft = drafts.find(id);
        if (draft != null) return new Entry(draft.id, Kind.DRAFT, draft.data.target(), draft.revision,
                draft.mode == Mode.NEW ? NEW_ACTIONS : EDIT_ACTIONS);
        throw new UpdateRejectedException(STALE);
    }

    void checkAction(Entry entry, Action action, Target target) {
        control.checkLocked();
        if (!entry.allowed().contains(action) || !entry.target().equals(target)) throw new UpdateRejectedException(STALE);
        drafts.checkAction(action, entry.id());
    }

    public void retainSetup(AcceptedUpdate update, UUID id, GameSetupInput input) {
        update.checkCoordinator(control);
        Entry entry = resolve(id);
        if (entry != setup) throw new UpdateRejectedException(STALE);
        update.checkTarget(entry.revision());
        setupInput = Objects.requireNonNull(input);
        confirmations.values().removeIf(confirmation -> {
            if (confirmation.revision() != setup.revision()) return false;
            displayed.remove(confirmation.id());
            return true;
        });
    }

    public void cancelConfirmation(AcceptedUpdate update, UUID id) {
        update.checkCoordinator(control);
        Entry entry = resolve(id);
        if (entry.kind() != Kind.CONFIRMATION) throw new UpdateRejectedException(STALE);
        update.checkTarget(entry.revision());
        confirmations.values().removeIf(value -> value.id().equals(id));
        displayed.remove(id);
    }

    /** Keep current form metadata, rather than accumulating old confirmation contexts as history. */
    void prune() {
        control.checkLocked();
        confirmations.values().removeIf(entry -> {
            Version shown = displayed.get(entry.id());
            Version current = control.versionOf(entry.revision());
            if (shown.generation() != current.generation() && shown.revision() == current.revision()) {
                displayed.remove(entry.id());
                return true;
            }
            displayed.put(entry.id(), current);
            return false;
        });
    }

    GameSetupState setupView() {
        control.checkLocked();
        return setup == null ? null : new GameSetupState(setup.id(), control.versionOf(setup.revision()).revision(), setupInput);
    }

    void clearForSession() {
        control.checkLocked();
        setup = null;
        setupInput = null;
        confirmations.clear();
        displayed.clear();
    }
}
