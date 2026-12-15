package jp.hanaawase.web.application;

import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import jp.hanaawase.web.application.UpdateCoordinator.AcceptedUpdate;
import jp.hanaawase.web.application.UpdateCoordinator.Revision;

import static jp.hanaawase.web.application.InputModels.*;
import static jp.hanaawase.web.application.UpdateRejectedException.Reason.*;

/** Application-wide NEW/EDIT slots. All writes require a live coordinator capability. */
public final class DraftStore {
    private final UpdateCoordinator control;
    private Entry fresh;
    private Entry edit;

    static final class Entry {
        final UUID id = UUID.randomUUID();
        final Mode mode;
        final Revision revision;
        final Origin origin;
        DraftSeed data;
        long appliedRevision;
        boolean contentChanged;

        Entry(Mode mode, Revision revision, DraftSeed data, Origin origin) {
            this.mode = mode;
            this.revision = revision;
            this.data = data;
            this.origin = origin;
        }
    }

    DraftStore(UpdateCoordinator control) { this.control = control; }

    public UUID createNew(AcceptedUpdate update, Supplier<DraftSeed> preparation) {
        update.checkCoordinator(control);
        requireNoEdit();
        if (fresh != null) reject(SLOT_OCCUPIED);
        DraftSeed prepared = Objects.requireNonNull(preparation.get());
        fresh = new Entry(Mode.NEW, update.newRevision(), prepared, null);
        return fresh.id;
    }

    /** Caller connects confirmed preparation/DB success here; no reservation or prior discard. */
    public UUID replaceNew(AcceptedUpdate update, DraftRef expected, Target target,
            boolean discardApproved, Supplier<DraftSeed> preparation) {
        update.checkCoordinator(control);
        requireNoEdit();
        checkExpectedNew(update, expected);
        if (fresh != null && fresh.data.target().equals(target)) return fresh.id;
        if (fresh != null && !discardApproved) return fresh.id;
        DraftSeed prepared = Objects.requireNonNull(preparation.get());
        if (!prepared.target().equals(target)) reject(STALE);
        // Only this assignment replaces the slot, after every preparation step has succeeded.
        fresh = new Entry(Mode.NEW, update.newRevision(), prepared, null);
        return fresh.id;
    }

    public UUID createEdit(AcceptedUpdate update, DraftRef expectedOrigin, Supplier<DraftSeed> preparation) {
        update.checkCoordinator(control);
        requireNoEdit();
        checkExpectedNew(update, expectedOrigin);
        DraftSeed prepared = Objects.requireNonNull(preparation.get());
        Origin origin = fresh == null ? null : new Origin(reference(update, fresh), fresh.data.baseSnapshot());
        edit = new Entry(Mode.EDIT, update.newRevision(), prepared, origin);
        return edit.id;
    }

    /** The input service supplies the complete validated transition, including pending selections. */
    public void retainInput(AcceptedUpdate update, UUID id, Input input) {
        update.checkCoordinator(control);
        Entry entry = entry(id);
        update.checkTarget(entry.revision);
        if (entry.mode == Mode.NEW) requireNoEdit();
        DraftSeed old = entry.data;
        // Pending edits block progression but do not replace the confirmed allocation.
        Input previous = old.input();
        entry.contentChanged |= !previous.playersBySeat().equals(input.playersBySeat())
                || !previous.aCardIds().equals(input.aCardIds()) || !previous.bCardIds().equals(input.bCardIds())
                || previous.stage() != input.stage() || previous.participantsConfirmed() != input.participantsConfirmed();
        entry.data = new DraftSeed(old.gameId(), old.roundNo(), old.totalRounds(), input,
                old.baseSnapshot(), old.returnContext());
    }

    public boolean discardNew(AcceptedUpdate update, UUID id, boolean approved) {
        update.checkCoordinator(control);
        requireNoEdit();
        Entry entry = entry(id);
        if (entry != fresh) reject(STALE);
        update.checkTarget(entry.revision);
        if (!approved) return false;
        fresh = null;
        return true;
    }

    public void cancelEdit(AcceptedUpdate update, UUID id) {
        update.checkCoordinator(control);
        Entry entry = entry(id);
        if (entry != edit) reject(STALE);
        update.checkTarget(entry.revision);
        edit = null;
    }

    /** Only after confirmed commit and operation finalization. Saved content is not kept as history. */
    public void releaseSaved(AcceptedUpdate update, UUID id) {
        update.checkCoordinator(control);
        update.checkCommitted();
        Entry entry = entry(id);
        update.checkTarget(entry.revision);
        if (entry == fresh) { requireNoEdit(); fresh = null; }
        else edit = null;
    }

    /** Business service supplies a snapshot obtained in the same write transaction, never a later read. */
    public void applyNextBase(AcceptedUpdate update, DraftRef expected, BaseSnapshot nextBaseSnapshot) {
        update.checkCoordinator(control);
        update.checkCommitted();
        Entry entry = entry(expected.id());
        if (!reference(update, entry).equals(expected)) reject(STALE);
        DraftSeed old = entry.data;
        Objects.requireNonNull(nextBaseSnapshot);
        update.advanceRelated(entry.revision);
        entry.data = new DraftSeed(old.gameId(), old.roundNo(), old.totalRounds(), old.input(),
                nextBaseSnapshot, old.returnContext());
    }

    /** Reflect only the NEW bound at edit start. Never infer consent from a missing snapshot. */
    void finishEdit(AcceptedUpdate update, UUID editId, boolean discard, BaseSnapshot next, Input continued) {
        update.checkCoordinator(control);
        update.checkCommitted();
        Entry saved = entry(editId);
        if (saved != edit) reject(STALE);
        update.checkTarget(saved.revision);
        reflectOrigin(update, saved.data.gameId(), saved.origin, discard, next, continued);
        releaseSaved(update, editId);
    }

    void finishDeletion(AcceptedUpdate update, FormStore.RoundConfirmation shown, RoundChange change) {
        update.checkCoordinator(control);
        update.checkCommitted();
        requireNoEdit();
        Origin origin = shown.previous() == null ? null : new Origin(shown.previous(), shown.base());
        reflectOrigin(update, shown.back().gameId(), origin, change.discard(), change.next(), change.continued());
    }

    private void reflectOrigin(AcceptedUpdate update, long gameId, Origin origin, boolean discard,
            BaseSnapshot next, Input continued) {
        checkExpectedNew(update, origin == null ? null : origin.draft());
        if (fresh != null && fresh.data.gameId() == gameId) {
            if (!fresh.data.baseSnapshot().equals(origin.baseSnapshot())) reject(STALE);
            if (discard) {
                fresh = null;
            } else {
                applyNextBase(update, origin.draft(), next);
                // view() rebinds a still valid C confirmation to the advanced revision.
                var old = fresh.data;
                fresh.data = new DraftSeed(old.gameId(), old.roundNo(), old.totalRounds(),
                        continued, next, old.returnContext());
            }
        }
    }

    void checkAction(Action action, UUID formId) {
        control.checkLocked();
        if (edit != null && !(edit.id.equals(formId)
                && (action == Action.UPDATE_INPUT || action == Action.SAVE_EDIT || action == Action.CANCEL_EDIT))) {
            reject(EDIT_BLOCKED);
        }
        if (action == Action.NEXT_ROUND && fresh != null) reject(SLOT_OCCUPIED);
        if (action == Action.END_SESSION && fresh != null && !fresh.id.equals(formId)) reject(APPROVAL_REQUIRED);
    }

    /** Additional request-origin check for use in the coordinator's read-only admission phase. */
    public void validateNewReference(DraftRef expected) {
        control.checkLocked();
        DraftRef current = fresh == null ? null
                : new DraftRef(fresh.id, control.versionOf(fresh.revision).revision());
        if (!Objects.equals(current, expected)) reject(STALE);
    }

    void checkEndAllowed() {
        control.checkLocked();
        if (edit != null || fresh != null) reject(END_BLOCKED);
    }

    void clearForSession() {
        control.checkLocked();
        fresh = null;
        edit = null;
    }

    Entry find(UUID id) {
        control.checkLocked();
        if (fresh != null && fresh.id.equals(id)) return fresh;
        if (edit != null && edit.id.equals(id)) return edit;
        return null;
    }

    private Entry entry(UUID id) {
        Entry result = find(id);
        if (result == null) reject(STALE);
        return result;
    }

    private void requireNoEdit() { if (edit != null) reject(EDIT_BLOCKED); }

    private void checkExpectedNew(AcceptedUpdate update, DraftRef expected) {
        if (fresh == null ? expected != null : !reference(update, fresh).equals(expected)) reject(STALE);
    }

    private DraftRef reference(AcceptedUpdate update, Entry entry) {
        return new DraftRef(entry.id, update.previousOrCurrent(entry.revision).revision());
    }

    DraftView newView() { control.checkLocked(); return view(fresh); }
    DraftView editView() { control.checkLocked(); return view(edit); }

    private DraftView view(Entry entry) {
        if (entry == null) return null;
        long revision = control.versionOf(entry.revision).revision();
        Input input = entry.data.input();
        boolean pending = input.pendingACardIds() != null || input.pendingBCardIds() != null;
        if (!pending && !entry.contentChanged && input.confirmedRevision() != null
                && input.confirmedRevision() == entry.appliedRevision && revision != entry.appliedRevision) {
            // Rebind only after the same confirmed allocation is current again. A pending edit
            // advances the form revision but leaves the original confirmation record untouched.
            Input rebound = new Input(input.playersBySeat(), input.aCardIds(), input.bCardIds(), input.pendingACardIds(),
                    input.pendingBCardIds(), input.stage(), revision, input.participantsConfirmed());
            DraftSeed old = entry.data;
            entry.data = new DraftSeed(old.gameId(), old.roundNo(), old.totalRounds(), rebound, old.baseSnapshot(), old.returnContext());
        }
        if (!pending || entry.contentChanged) entry.appliedRevision = revision;
        entry.contentChanged = false;
        return new DraftView(entry.id, entry.mode, revision, entry.data, entry.origin);
    }

    private static void reject(UpdateRejectedException.Reason reason) { throw new UpdateRejectedException(reason); }
}
