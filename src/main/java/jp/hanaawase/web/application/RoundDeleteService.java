package jp.hanaawase.web.application;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ConcurrentModificationException;
import java.util.UUID;
import jp.hanaawase.persistence.GameModels.Game;
import jp.hanaawase.persistence.GameModels.RoundView;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.GameSnapshot;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.persistence.ValidatedDatabase;
import jp.hanaawase.web.application.FormStore.RoundConfirmation;
import jp.hanaawase.web.application.UpdateCoordinator.Caller;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import static jp.hanaawase.web.application.InputModels.*;
import static jp.hanaawase.web.application.UpdateRejectedException.Reason.*;

/** D05 and, only when the bound NEW cannot continue, D04. Both endpoints run inside ReadinessGuard. */
@Service
public class RoundDeleteService {
    private final RoundDraftService rounds;

    public RoundDeleteService(RoundDraftService rounds) { this.rounds = rounds; }

    public record Discard(int previousRound, boolean unavailable, String approval) { }
    public record Review(Game game, RoundView round, int nextRound, FormStore.Form form,
            OperationTokens.Issued token, Discard discard, boolean continuing) { }
    private record Saved(Game game, RoundView round, BaseSnapshot base) { }

    private static int nextAfter(Game game, int number) {
        return game.nextRoundNo() == null ? number : Math.min(number, game.nextRoundNo());
    }

    private record Deletion(RoundConfirmation shown, DraftView fresh) {
        boolean sameGame() {
            return fresh != null && fresh.data().gameId() == shown.back().gameId();
        }

        Discard impact(Game game, int next) {
            if (!sameGame()) return null;
            var old = fresh.data();
            if (!old.baseSnapshot().equals(shown.base()) || old.totalRounds() != game.totalRounds())
                throw new UpdateRejectedException(STALE);
            boolean unavailable = RoundChange.unavailable(game, old.input());
            if (!unavailable && old.roundNo() == next) return null;
            String binding = "DELETE_ROUND:" + game.gameId() + ":" + shown.back().roundNo() + ":"
                    + fresh.id() + ":" + fresh.revision() + ":" + old.baseSnapshot().fingerprint() + ":"
                    + old.roundNo() + ":" + next + ":" + unavailable;
            return new Discard(old.roundNo(), unavailable,
                    OperationTokens.fingerprint(binding.getBytes(StandardCharsets.US_ASCII)));
        }

        void check(Game game, int next, String approval) {
            var discard = impact(game, next);
            RoundChange.checkApproval(discard == null ? null : discard.approval(), approval);
        }
    }

    public Review review(Caller caller, ValidatedDatabase db, long gameId, int number) {
        var before = rounds.view(caller);
        if (before.operation().inProgress()) throw new UpdateRejectedException(BUSY);
        if (before.inputs().edit() != null) throw new UpdateRejectedException(EDIT_BLOCKED);
        Saved saved;
        try {
            saved = new SqliteDatabase(db).transaction(false, c -> {
                var game = GameService.game(c, gameId);
                GameService.checkMembers(c, game);
                return new Saved(game, GameService.round(c, game, number),
                        new BaseSnapshot(GameSnapshot.fingerprint(c, gameId)));
            });
        } catch (ConcurrentModificationException stale) {
            throw new UpdateRejectedException(STALE);
        } catch (IllegalArgumentException missing) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        } catch (SQLException | IOException | IllegalStateException unavailable) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        }
        return rounds.coordinator().prepare(caller, context -> {
            if (before.operation().generation() != rounds.view(caller).operation().generation())
                throw new UpdateRejectedException(STALE);
            rounds.drafts().checkAction(Action.DELETE_ROUND, null);
            var fresh = rounds.drafts().newView();
            var ref = fresh == null ? null : new DraftRef(fresh.id(), fresh.revision());
            var back = new ReturnContext(Screen.S10, null, gameId, number, 0);
            var shown = new RoundConfirmation(ref, saved.game().totalRounds(), saved.base(), back);
            var deletion = new Deletion(shown, fresh);
            int next = nextAfter(saved.game(), number);
            var discard = deletion.impact(saved.game(), next);
            var form = rounds.forms().confirmRound(context, Action.DELETE_ROUND, Target.round(gameId, number), shown);
            var token = rounds.issue(context, form, Action.DELETE_ROUND, discard == null ? null : discard.approval());
            return new Review(saved.game(), saved.round(), next, form, token, discard, deletion.sameGame() && discard == null);
        });
    }

    public OperationStore.Status delete(Caller caller, ValidatedDatabase db, FormStore.Form form,
            String token, UUID inquiry, String approval) {
        var drafts = rounds.drafts();
        var admitted = new Deletion[1];
        var conflict = new UpdateRejectedException[1];
        var plan = new DatabaseUpdate<RoundChange>(() -> {
            RoundChange.checkApproval(rounds.checkInquiry(inquiry, token), approval);
            var shown = rounds.forms().resolve(form.id()).round();
            if (shown == null) throw new UpdateRejectedException(STALE);
            drafts.validateNewReference(shown.previous());
            admitted[0] = new Deletion(shown, drafts.newView());
        }, () -> true, new JdbcUpdateTransaction(rounds.coordinator(), db), c -> {
            var deletion = admitted[0];
            var shown = deletion.shown();
            long gameId = shown.back().gameId();
            int number = shown.back().roundNo();
            try {
                var saved = GameService.deleteRound(c, gameId, number, shown.totalRounds(), shown.base().fingerprint(),
                        game -> deletion.check(game, nextAfter(game, number), approval));
                var game = saved.game();
                if (game.nextRoundNo() == null) throw new UpdateRejectedException(STALE);
                deletion.check(game, game.nextRoundNo(), approval);
                return RoundChange.prepare(c, deletion.fresh(), gameId, approval != null);
            } catch (ConcurrentModificationException | UpdateRejectedException stale) {
                conflict[0] = new UpdateRejectedException(STALE);
                throw stale;
            }
        }, change -> new OperationStore.Result(form.target().id(), admitted[0].shown().back()), (update, change) -> {
            drafts.finishDeletion(update, admitted[0].shown(), change);
            rounds.forms().cancelConfirmation(update, form.id());
        });
        byte[] content = (inquiry + ":" + (approval == null ? "-" : "+" + approval)).getBytes(StandardCharsets.UTF_8);
        var status = rounds.updateDatabase(caller, form, Action.DELETE_ROUND, token, content, plan);
        if (status.state() == OperationStore.State.ROLLED_BACK && conflict[0] != null) throw conflict[0];
        return status;
    }
}
