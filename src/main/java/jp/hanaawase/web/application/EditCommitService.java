package jp.hanaawase.web.application;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ConcurrentModificationException;
import java.util.Objects;
import java.util.UUID;
import jp.hanaawase.persistence.GameModels.Game;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.GameSnapshot;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.persistence.ValidatedDatabase;
import jp.hanaawase.scoring.CardMaster;
import jp.hanaawase.web.application.UpdateCoordinator.Caller;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import static jp.hanaawase.web.application.InputModels.*;
import static jp.hanaawase.web.application.UpdateRejectedException.Reason.*;

/** SAVE_EDIT only. Both entry points run inside ReadinessGuard.withUpdateDatabase. */
@Service
public class EditCommitService {
    private final RoundDraftService rounds;

    public EditCommitService(RoundDraftService rounds) { this.rounds = rounds; }

    public record Review(OperationTokens.Issued token, Discard discard) { }
    public record Response(OperationStore.Status status, ReturnContext vanished) { }
    public record Discard(int previousRound, Integer nextRound, boolean unavailable, String approval) { }
    private record Reflection(boolean discard, BaseSnapshot next, Input continued) { }

    private record Editing(DraftView edit, DraftView fresh) {
        Editing {
            var origin = edit.origin();
            if (fresh == null ? origin != null : origin == null || fresh.mode() != Mode.NEW
                    || !new DraftRef(fresh.id(), fresh.revision()).equals(origin.draft())
                    || !fresh.data().baseSnapshot().equals(origin.baseSnapshot()))
                throw new UpdateRejectedException(STALE);
            var back = edit.data().returnContext();
            if (back.screen() != Screen.S10 && (back.screen() != Screen.S02 || fresh == null
                    || fresh.data().gameId() != edit.data().gameId())
                    || !Objects.equals(back.originDraftId(), fresh == null ? null : fresh.id())
                    || !Objects.equals(back.gameId(), edit.data().gameId())
                    || !Objects.equals(back.roundNo(), edit.data().roundNo()))
                throw new UpdateRejectedException(STALE);
        }

        boolean sameGame() {
            return fresh != null && fresh.data().gameId() == edit.data().gameId();
        }

        // requireEditTarget verified the full game fingerprint on this connection.
        // Both snapshots cover exactly that game, including all rounds, memberships and master.
        Discard impact(Game game) {
            if (!sameGame()) return null;
            var old = fresh.data();
            if (old.totalRounds() != game.totalRounds() || !old.baseSnapshot().equals(edit.data().baseSnapshot()))
                throw new UpdateRejectedException(STALE);
            var input = old.input();
            var players = input.playersBySeat();
            boolean unavailable = false;
            for (int i = 0; i < 3; i++) {
                int seat = i + 1;
                long id = players.get(i);
                if (!input.participantsConfirmed() && id == 0) continue;
                if (game.participants().stream().noneMatch(p -> p.seatNo() == seat && p.playerId() == id))
                    unavailable = true;
            }
            if (!unavailable && Objects.equals(game.nextRoundNo(), old.roundNo())) return null;
            String binding = edit.id() + ":" + edit.revision() + ":" + edit.origin().draft().id() + ":"
                    + fresh.revision() + ":" + old.baseSnapshot().fingerprint() + ":" + old.roundNo()
                    + ":" + game.nextRoundNo() + ":" + unavailable;
            return new Discard(old.roundNo(), game.nextRoundNo(), unavailable,
                    OperationTokens.fingerprint(binding.getBytes(StandardCharsets.US_ASCII)));
        }

        ReturnContext destination(boolean discarded) {
            var back = edit.data().returnContext();
            return discarded ? new ReturnContext(back.screen(), null, back.gameId(), back.roundNo(), 0) : back;
        }
    }

    private static Editing confirmed(FormStore.Form form, DraftView edit, DraftView fresh) {
        if (form.kind() != FormStore.Kind.DRAFT || edit == null || edit.mode() != Mode.EDIT
                || !edit.id().equals(form.id()) || !edit.data().target().equals(form.target())
                || edit.revision() != form.version().revision()
                || !CardSelection.canOpen(edit.data().input(), "confirm", edit.revision()))
            throw new UpdateRejectedException(STALE);
        return new Editing(edit, fresh);
    }

    public Review issue(Caller caller, ValidatedDatabase db, FormStore.Form form) {
        var view = rounds.view(caller);
        var draft = CardInputService.activeDraft(view, form.id());
        var editing = confirmed(form, draft, view.inputs().fresh());
        var seed = draft.data();
        Discard discard;
        try {
            discard = new SqliteDatabase(db).transaction(false, c -> editing.impact(GameService.requireEditTarget(
                    c, seed.gameId(), seed.roundNo(), seed.totalRounds(), seed.baseSnapshot().fingerprint())));
        } catch (ConcurrentModificationException conflict) {
            throw new UpdateRejectedException(STALE);
        } catch (IOException | SQLException | IllegalStateException | IllegalArgumentException failure) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "修正対象を確認できません。");
        }
        return new Review(rounds.issue(caller, form, Action.SAVE_EDIT, discard == null ? null : discard.approval()), discard);
    }

    public Response commit(Caller caller, ValidatedDatabase db, FormStore.Form form,
            String token, UUID inquiry, String approval) {
        var drafts = rounds.drafts();
        var admitted = new Editing[1];
        var rejection = new ResponseStatusException[1];
        var vanished = new ReturnContext[1];
        var plan = new DatabaseUpdate<Reflection>(() -> {
            // Refuse missing or stale consent before consuming the token or opening a writer.
            checkApproval(rounds.checkInquiry(inquiry, token), approval);
            admitted[0] = confirmed(form, drafts.editView(), drafts.newView());
        }, () -> true, new JdbcUpdateTransaction(rounds.coordinator(), db), c -> {
            var editing = admitted[0];
            var seed = editing.edit().data();
            try {
                if (!exists(c, seed)) {
                    vanished[0] = seed.returnContext();
                    throw new UpdateRejectedException(STALE);
                }
                return save(c, editing, approval);
            } catch (ConcurrentModificationException stale) {
                rejection[0] = new UpdateRejectedException(STALE);
                throw stale;
            } catch (UpdateRejectedException rejected) {
                rejection[0] = rejected;
                throw rejected;
            } catch (IllegalArgumentException invalid) {
                rejection[0] = new ResponseStatusException(HttpStatus.BAD_REQUEST, "担当者と取り札を確認してください。");
                throw invalid;
            }
        }, result -> new OperationStore.Result(form.target().id(), admitted[0].destination(result.discard())),
                (update, result) -> drafts.finishEdit(update, form.id(), result.discard(), result.next(), result.continued()));
        byte[] content = (inquiry + ":" + (approval == null ? "-" : "+" + approval)).getBytes(StandardCharsets.UTF_8);
        var status = rounds.updateDatabase(caller, form, Action.SAVE_EDIT, token, content, plan, update -> {
            if (vanished[0] != null) drafts.cancelEdit(update, form.id());
        });
        if (status.state() == OperationStore.State.ROLLED_BACK) {
            if (vanished[0] != null) return new Response(status, vanished[0]);
            if (rejection[0] != null) throw rejection[0];
        }
        return new Response(status, null);
    }

    private static boolean exists(Connection c, DraftSeed seed) throws SQLException {
        try (var statement = c.prepareStatement("SELECT 1 FROM rounds WHERE game_id=? AND round_no=?")) {
            statement.setLong(1, seed.gameId());
            statement.setInt(2, seed.roundNo());
            try (var rows = statement.executeQuery()) { return rows.next(); }
        }
    }

    private static Reflection save(Connection c, Editing editing, String approval) throws SQLException {
        var seed = editing.edit().data();
        var saved = GameService.saveEditedRound(c, seed.gameId(), seed.roundNo(), seed.totalRounds(),
                seed.baseSnapshot().fingerprint(), (game, master) -> {
                    checkApproval(editing.impact(game), approval);
                    if (CardInputService.assigned(game.participants(), seed.input().playersBySeat()).size() != 3)
                        throw new UpdateRejectedException(PARTICIPANTS_REQUIRED);
                    return CardSelection.confirmedRound(master, editing.edit());
                });
        if (!editing.sameGame()) return new Reflection(false, null, null);
        // The verified summary was read after replacement, before COMMIT.
        var actual = editing.impact(saved.game());
        checkApproval(actual, approval);
        if (actual != null) return new Reflection(true, null, null);
        var old = editing.fresh().data();
        var next = new BaseSnapshot(GameSnapshot.fingerprint(c, old.gameId()));
        GameService.requireNewRoundTarget(c, old.gameId(), old.roundNo(), old.totalRounds(), next.fingerprint());
        return new Reflection(false, next, revalidate(SqliteDatabase.loadMaster(c), editing.fresh()));
    }

    private static void checkApproval(Discard discard, String approval) {
        checkApproval(discard == null ? null : discard.approval(), approval);
    }

    private static void checkApproval(String expected, String approval) {
        if (!Objects.equals(expected, approval))
            throw new UpdateRejectedException(expected != null && approval == null ? APPROVAL_REQUIRED : STALE);
    }

    private static Input revalidate(CardMaster master, DraftView fresh) {
        var input = fresh.data().input();
        if (input.stage() != Stage.B_VALID && input.stage() != Stage.C_CONFIRMED) return input;
        CardSelection.complement(master, input);
        if (input.stage() == Stage.C_CONFIRMED && input.pendingACardIds() == null
                && input.pendingBCardIds() == null && !CardSelection.canOpen(input, "confirm", fresh.revision()))
            return new Input(input.playersBySeat(), input.aCardIds(), input.bCardIds(), null,
                    Stage.B_VALID, null, input.participantsConfirmed());
        return input;
    }
}
