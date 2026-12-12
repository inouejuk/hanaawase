package jp.hanaawase.web.application;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import jp.hanaawase.scoring.Card;
import jp.hanaawase.scoring.CardMaster;

import static jp.hanaawase.web.application.InputModels.*;

/** Phase2 only. A null pending list means no pending edit, an empty list means zero selected. */
final class CardSelection {
    private CardSelection() { }

    record Change(Input input, String destination, String error) { }

    static boolean canOpen(Input input, String page) {
        if (!input.participantsConfirmed()) return false;
        return switch (page) {
            case "a" -> true;
            case "b" -> input.stage() != Stage.NEW && input.pendingACardIds() == null;
            case "c" -> (input.stage() == Stage.B_VALID || input.stage() == Stage.C_CONFIRMED)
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

    static List<Integer> complement(CardMaster master, Input input) {
        var a = master.validateCapturedCards(input.aCardIds());
        var b = master.validateCapturedCards(input.bCardIds());
        if (!Collections.disjoint(a, b) || !complete(master, input.aCardIds()) || !complete(master, input.bCardIds()))
            throw new IllegalArgumentException("Invalid allocation");
        return master.cards().stream().map(Card::id).filter(id -> !a.contains(id) && !b.contains(id)).toList();
    }

    static Change select(CardMaster master, Input old, boolean a, String destination, List<String> raw) {
        var ids = new ArrayList<Integer>();
        var previous = a ? old.aCardIds() : old.bCardIds();
        Set<Integer> checked;
        try {
            if (raw.size() > master.cards().size()) return invalid(old, "48枚まで選べます。");
            for (String value : raw) {
                int id = Integer.parseInt(value);
                if (!Integer.toString(id).equals(value)) return invalid(old, "札IDは整数で指定してください。");
                master.card(id);
                if (ids.contains(id)) return invalid(old, "札ID " + id + " が重複しています。");
                if (!a && old.aCardIds().contains(id)) return invalid(old, "札ID " + id + " はAの札です。");
                ids.add(id);
            }
            checked = master.validateCapturedCards(previous);
            if (!a) {
                master.validateCapturedCards(old.aCardIds());
                if (!complete(master, old.aCardIds()) || old.stage() == Stage.NEW)
                    return invalid(old, "Aの取り札を確認してください。");
            }
        } catch (IllegalArgumentException badId) {
            return invalid(old, "札IDはマスタにある整数で指定してください。");
        }
        boolean same = checked.size() == ids.size() && checked.containsAll(ids);
        boolean keepStage = same && (a ? old.stage() != Stage.NEW : bValidated(old));
        boolean next = destination.equals(a ? "b" : "c");
        boolean blocked = a && !same && hasDependentInput(old);
        if (!next || !complete(master, ids) || blocked) {
            // Only the pending side changes. Do not clear B or reuse an old C while A differs.
            List<Integer> pending = keepStage ? null : ids;
            var retained = new Input(old.playersBySeat(), old.aCardIds(), old.bCardIds(),
                    a ? pending : old.pendingACardIds(), a ? old.pendingBCardIds() : pending,
                    old.stage(), old.confirmedRevision(), old.participantsConfirmed());
            return new Change(retained, next ? (a ? "a" : "b") : destination, null);
        }
        var updated = new Input(old.playersBySeat(), a && !same ? ids : old.aCardIds(),
                !a && !same ? ids : old.bCardIds(), null, a ? old.pendingBCardIds() : null,
                keepStage ? old.stage() : a ? Stage.A_VALID : Stage.B_VALID,
                keepStage ? old.confirmedRevision() : null, old.participantsConfirmed());
        if (!a) complement(master, updated);
        return new Change(updated, destination, null);
    }

    private static Change invalid(Input old, String message) {
        return new Change(old, null, "E04 " + message);
    }
}
