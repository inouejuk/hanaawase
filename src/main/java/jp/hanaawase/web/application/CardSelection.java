package jp.hanaawase.web.application;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import jp.hanaawase.scoring.Card;
import jp.hanaawase.scoring.CardMaster;
import jp.hanaawase.scoring.ScoreModels.PlayerCards;
import jp.hanaawase.scoring.ScoreModels.RoundInput;

import static jp.hanaawase.web.application.InputModels.*;

/** Phase2 only. A null pending list means no pending edit, an empty list means zero selected. */
final class CardSelection {
    private CardSelection() { }

    record Change(Input input, String destination, String error, List<Integer> rejectedA) {
        Change(Input input, String destination, String error) { this(input, destination, error, null); }

        // Invalid IDs never enter the applied allocation. Keep the exact numeric edit for correction.
        Input retained() {
            if (rejectedA == null) return input;
            return new Input(input.playersBySeat(), input.aCardIds(), input.bCardIds(), rejectedA,
                    input.pendingBCardIds(), input.stage(), input.confirmedRevision(), input.participantsConfirmed(), error);
        }

        boolean needsDialog() {
            return error == null && "a".equals(destination) && input.pendingACardIds() != null
                    && input.pendingAError() == null && hasDependentInput(input);
        }
    }

    record Correction(List<Integer> addedA, List<Integer> removedA, List<Integer> removedB,
            Input updated, List<Integer> remaining) { }

    static boolean canOpen(Input input, String page, long revision) {
        if (!page.equals("confirm")) return canOpen(input, page);
        return canOpen(input, "c") && input.stage() == Stage.C_CONFIRMED
                && input.confirmedRevision() != null && input.confirmedRevision() == revision;
    }

    static boolean canOpen(Input input, String page) {
        if (!input.participantsConfirmed()) return false;
        return switch (page) {
            case "a" -> true;
            case "b" -> input.stage() != Stage.NEW && input.pendingACardIds() == null;
            case "c" -> bValidated(input)
                    && input.pendingACardIds() == null && input.pendingBCardIds() == null;
            default -> false;
        };
    }

    static boolean hasDependentInput(Input input) {
        return input.pendingBCardIds() != null || !input.bCardIds().isEmpty() || bValidated(input);
    }

    private static boolean bValidated(Input input) {
        return input.stage() == Stage.B_VALID || input.stage() == Stage.C_CONFIRMED;
    }

    static List<Integer> displayed(Input input, boolean a) {
        if (a) return input.pendingACardIds() == null ? input.aCardIds() : input.pendingACardIds();
        return input.pendingBCardIds() == null ? input.bCardIds() : input.pendingBCardIds();
    }

    static int[] counts(CardMaster master, List<Integer> ids) {
        int[] counts = new int[13];
        for (int id : ids) counts[master.card(id).month()]++;
        return counts;
    }

    private static boolean complete(CardMaster master, List<Integer> ids) {
        for (int count : counts(master, ids)) if (count % 2 != 0) return false;
        return true;
    }

    // The intermediate complement can have odd months while B is being corrected.
    private static List<Integer> remaining(CardMaster master, Input input) {
        if (!complete(master, input.aCardIds())) throw new IllegalArgumentException("Invalid allocation");
        return unassigned(master, input.aCardIds(), input.bCardIds());
    }

    private static List<Integer> unassigned(CardMaster master, List<Integer> first, List<Integer> second) {
        var a = master.validateCapturedCards(first);
        var b = master.validateCapturedCards(second);
        if (!Collections.disjoint(a, b)) throw new IllegalArgumentException("Invalid allocation");
        return master.cards().stream().map(Card::id).filter(id -> !a.contains(id) && !b.contains(id)).toList();
    }

    /** Phase1 could store odd monthly counts. Keep those hands intact for manual correction. */
    static Input savedInput(CardMaster master, List<Long> players, List<Integer> a, List<Integer> b, List<Integer> c) {
        if (!unassigned(master, a, b).equals(c)) throw new IllegalStateException("Invalid saved complement");
        Stage stage = !complete(master, a) ? Stage.NEW
                : !complete(master, b) || !complete(master, c) ? Stage.A_VALID : Stage.B_VALID;
        // When odd A blocks B validation, even a saved zero-card B needs D04 before changing C.
        var pendingB = stage == Stage.NEW && b.isEmpty() ? b : null;
        return new Input(players, a, b, null, pendingB, stage, null, true);
    }

    static List<Integer> complement(CardMaster master, Input input) {
        var c = remaining(master, input);
        if (input.aCardIds().size() + input.bCardIds().size() + c.size() != 48
                || !complete(master, input.bCardIds()) || !complete(master, c))
            throw new IllegalArgumentException("Incomplete allocation");
        return c;
    }

    // Pure conversion of the server draft. The caller must resolve the current version and
    // check the game, membership and base snapshot in the save transaction before use.
    static RoundInput confirmedRound(CardMaster master, DraftView draft) {
        var seed = draft.data();
        var input = seed.input();
        if (!canOpen(input, "confirm", draft.revision()))
            throw new UpdateRejectedException(UpdateRejectedException.Reason.STALE);
        var players = input.playersBySeat();
        if (players.stream().distinct().count() != 3)
            throw new UpdateRejectedException(UpdateRejectedException.Reason.PARTICIPANTS_REQUIRED);
        var c = complement(master, input);
        return new RoundInput(seed.gameId(), seed.roundNo(), List.of(
                new PlayerCards(players.get(0), input.aCardIds()),
                new PlayerCards(players.get(1), input.bCardIds()),
                new PlayerCards(players.get(2), c)));
    }

    private static List<Integer> minus(List<Integer> left, List<Integer> right) {
        return left.stream().filter(id -> !right.contains(id)).toList();
    }

    // Used both to display D04 and, under the update lock, to revalidate its entire effect.
    static Correction correction(CardMaster master, Input input) {
        var nextA = input.pendingACardIds();
        if (nextA == null || input.pendingAError() != null || !hasDependentInput(input))
            throw new UpdateRejectedException(UpdateRejectedException.Reason.STALE);
        var oldA = master.validateCapturedCards(input.aCardIds());
        var checked = master.validateCapturedCards(nextA);
        if (oldA.equals(checked) || !complete(master, nextA))
            throw new UpdateRejectedException(UpdateRejectedException.Reason.STALE);
        var oldB = displayed(input, false);
        if (!Collections.disjoint(oldA, master.validateCapturedCards(oldB)))
            throw new IllegalArgumentException("Invalid previous B");
        var removed = oldB.stream().filter(checked::contains).toList();
        var updated = new Input(input.playersBySeat(), nextA, minus(oldB, nextA), null,
                Stage.A_VALID, null, input.participantsConfirmed());
        return new Correction(minus(nextA, input.aCardIds()), minus(input.aCardIds(), nextA),
                removed, updated, remaining(master, updated));
    }

    static Change select(CardMaster master, Input old, boolean a, String destination, List<String> raw) {
        var ids = new ArrayList<Integer>();
        var previous = a ? old.aCardIds() : old.bCardIds();
        Set<Integer> checked;
        try {
            if (raw.size() > 48) return invalid(old, a, null, "48枚まで選べます。");
            for (String value : raw) {
                int id = Integer.parseInt(value);
                if (!Integer.toString(id).equals(value)) return invalid(old, a, null, "札IDは整数で指定してください。");
                ids.add(id);
            }
            master.validateCapturedCards(ids);
            checked = master.validateCapturedCards(previous);
            if (!a) {
                master.validateCapturedCards(old.aCardIds());
                for (int id : ids) if (old.aCardIds().contains(id))
                    return invalid(old, false, null, "札ID " + id + " はAの札です。");
                if (!complete(master, old.aCardIds()) || old.stage() == Stage.NEW)
                    return invalid(old, false, null, "Aの取り札を確認してください。");
            }
        } catch (NumberFormatException malformed) {
            return invalid(old, a, null, "札IDは整数で指定してください。");
        } catch (IllegalArgumentException badId) {
            return invalid(old, a, ids, "札IDが不明または重複しています。選択を確認してください。入力した札ID " + ids);
        }
        if (a && (destination.equals("substitute") || destination.equals("edit-rounds"))) {
            // An unchanged S02 form must not normalize a rejected edit or create a pending empty hand.
            var displayed = displayed(old, true);
            var visible = master.cards().stream().map(Card::id).filter(displayed::contains).toList();
            if (visible.size() == ids.size() && visible.containsAll(ids)) return new Change(old, destination, null);
        }
        boolean same = checked.size() == ids.size() && checked.containsAll(ids);
        boolean keepStage = same && (a ? old.stage() != Stage.NEW : bValidated(old));
        boolean next = destination.equals(a ? "b" : "c");
        boolean blocked = a && !same && hasDependentInput(old);
        boolean odd = !complete(master, ids);
        if (!next || odd || blocked) {
            // Only the pending side changes. Do not clear B or reuse an old C while A differs.
            List<Integer> pending = keepStage ? null : ids;
            var retained = new Input(old.playersBySeat(), old.aCardIds(), old.bCardIds(),
                    a ? pending : old.pendingACardIds(), a ? old.pendingBCardIds() : pending,
                    old.stage(), old.confirmedRevision(), old.participantsConfirmed(),
                    a && next && odd ? "各月の取り札を0枚・2枚・4枚にそろえてください。" : null);
            return new Change(retained, next ? (a ? "a" : "b") : destination, null);
        }
        var updated = new Input(old.playersBySeat(), a && !same ? ids : old.aCardIds(),
                !a && !same ? ids : old.bCardIds(), null, a ? old.pendingBCardIds() : null,
                keepStage ? old.stage() : a ? Stage.A_VALID : Stage.B_VALID,
                keepStage ? old.confirmedRevision() : null, old.participantsConfirmed());
        if (!a) complement(master, updated);
        return new Change(updated, destination, null);
    }

    private static Change invalid(Input old, boolean a, List<Integer> ids, String message) {
        return new Change(old, null, "E04 " + message,
                a ? (ids == null ? displayed(old, true) : List.copyOf(ids)) : null);
    }
}
