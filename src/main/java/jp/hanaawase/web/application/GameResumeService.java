package jp.hanaawase.web.application;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ConcurrentModificationException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import jp.hanaawase.persistence.GameModels.Game;
import jp.hanaawase.persistence.GameModels.RoundPlayer;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.GameSnapshot;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.web.application.UpdateCoordinator.Caller;
import jp.hanaawase.web.application.UpdateCoordinator.Completion;
import jp.hanaawase.web.application.UpdateCoordinator.CompletionKind;
import jp.hanaawase.web.lifecycle.ReadinessGuard;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import static jp.hanaawase.web.application.InputModels.*;
import static jp.hanaawase.web.application.UpdateRejectedException.Reason.*;

@Service
public class GameResumeService {
    private final RoundDraftService rounds;
    private final ReadinessGuard guard;

    public GameResumeService(RoundDraftService rounds, ReadinessGuard guard) {
        this.rounds = rounds;
        this.guard = guard;
    }

    public record Destination(UUID draftId, boolean confirmed) { }

    private static Action action(boolean resume, boolean occupied) {
        if (resume) return Action.RESUME_GAME;
        return occupied ? Action.SWITCH_NEW : Action.NEXT_ROUND;
    }

    /** Prepare only form identities, never drafts. A concurrent update leaves the page read-only. */
    public Map<Long, FormStore.Form> forms(Caller caller, RoundDraftService.View view, List<Game> games,
            boolean resume) throws Exception {
        var fresh = view.inputs().fresh();
        var action = action(resume, fresh != null);
        try {
            return guard.withUpdateDatabase(db -> rounds.coordinator().prepare(caller, context -> {
                if (rounds.view(caller).operation().generation() != view.operation().generation()) return Map.of();
                rounds.drafts().checkAction(action, null);
                var forms = new HashMap<Long, FormStore.Form>();
                for (var game : games) {
                    if (game.nextRoundNo() == null) continue;
                    var target = Target.round(game.gameId(), game.nextRoundNo());
                    if (fresh == null || !fresh.data().target().equals(target)) {
                        forms.put(game.gameId(), rounds.forms().confirmation(context, action, target));
                    }
                }
                return forms;
            }));
        } catch (UpdateRejectedException unavailable) {
            return Map.of();
        }
    }

    public Destination open(Caller caller, long id, int number, boolean resume, FormStore.Form form,
            DraftRef previous, boolean approved) throws Exception {
        if (form.kind() != FormStore.Kind.CONFIRMATION || !form.target().equals(Target.round(id, number)))
            throw new UpdateRejectedException(STALE);
        var action = action(resume, previous != null);
        var drafts = rounds.drafts();
        var prepared = new DraftSeed[1];
        return guard.withUpdateDatabase(db -> rounds.submit(caller, form, action, null, new byte[0], () -> {
            drafts.validateNewReference(previous);
            if (previous != null && !approved) throw new UpdateRejectedException(APPROVAL_REQUIRED);
            // Finish the whole read (including connection close) before advancing any revision.
            boolean consecutive = action == Action.NEXT_ROUND && rounds.followsSave(caller, id, number);
            try {
                prepared[0] = new SqliteDatabase(db).transaction(false,
                        c -> prepare(c, id, number, resume ? Screen.S09 : Screen.S07, consecutive));
            } catch (IllegalArgumentException missing) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            } catch (ConcurrentModificationException stale) {
                throw new UpdateRejectedException(STALE);
            } catch (IOException | SQLException | IllegalStateException failure) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
            }
        }, command -> {
            var seed = prepared[0];
            if (seed == null) return new Completion<Destination>(CompletionKind.SUCCESS, null);
            var draftId = previous == null ? drafts.createNew(command.update(), () -> seed)
                    : drafts.replaceNew(command.update(), previous, seed.target(), approved, () -> seed);
            return new Completion<>(CompletionKind.SUCCESS,
                    new Destination(draftId, seed.input().participantsConfirmed()));
        }).value());
    }

    /** A completed game has no draft. The caller will open its final results. */
    static DraftSeed prepare(Connection c, long id, int expected, Screen source, boolean consecutive) throws SQLException {
        // Saving verifies every recorded round. Detect a broken destination before replacing the old NEW.
        var summary = GameService.history(c, id).summary();
        var game = summary.game();
        if (game.nextRoundNo() == null) return null;
        int number = game.nextRoundNo();
        if (number != expected) throw new UpdateRejectedException(STALE);
        GameService.checkMembers(c, game);
        List<Long> players;
        if (number == 1) {
            // Zero is the unselected value, never an assignment from a later round.
            players = List.of(1, 2, 3).stream().map(seat -> {
                var members = game.participants().stream().filter(m -> m.seatNo() == seat).toList();
                return members.size() == 1 ? members.getFirst().playerId() : 0L;
            }).toList();
        } else {
            // By minimality of the missing number, its immediate predecessor is the largest earlier round.
            var prior = summary.rounds().stream().filter(r -> r.roundNo() == number - 1)
                    .findFirst().orElseThrow(() -> new IllegalStateException("Missing preceding round"));
            players = prior.results().stream()
                    .map(RoundPlayer::playerId).toList();
            if (CardInputService.assigned(game.participants(), players).size() != 3)
                throw new UpdateRejectedException(PARTICIPANTS_REQUIRED);
        }
        boolean confirmed = source == Screen.S07 && consecutive && number > 1
                && game.confirmedRoundCount() == number - 1;
        return new DraftSeed(id, number, game.totalRounds(),
                new Input(players, List.of(), List.of(), null, Stage.NEW, null, confirmed),
                new BaseSnapshot(GameSnapshot.fingerprint(c, id)), new ReturnContext(source, null, id, null, 0));
    }
}
