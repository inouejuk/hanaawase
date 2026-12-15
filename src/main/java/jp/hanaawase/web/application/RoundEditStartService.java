package jp.hanaawase.web.application;

import java.io.IOException;
import java.sql.SQLException;
import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import jp.hanaawase.persistence.GameModels.Game;
import jp.hanaawase.persistence.GameModels.Membership;
import jp.hanaawase.persistence.GameModels.Player;
import jp.hanaawase.persistence.GameModels.RoundView;
import jp.hanaawase.persistence.GameModels.Summary;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.GameSnapshot;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.persistence.ValidatedDatabase;
import jp.hanaawase.scoring.CardMaster;
import jp.hanaawase.web.application.UpdateCoordinator.Caller;
import jp.hanaawase.web.application.UpdateCoordinator.Completion;
import jp.hanaawase.web.application.UpdateCoordinator.CompletionKind;
import jp.hanaawase.web.lifecycle.ReadinessGuard;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import static jp.hanaawase.web.application.InputModels.*;
import static jp.hanaawase.web.application.UpdateRejectedException.Reason.*;

/** S11. Only the three-seat POST creates an EDIT. All reads finish before the slots change. */
@Service
public class RoundEditStartService {
    private final RoundDraftService rounds;
    private final ReadinessGuard guard;
    private final CardInputService cards;

    public RoundEditStartService(RoundDraftService rounds, ReadinessGuard guard, CardInputService cards) {
        this.rounds = rounds;
        this.guard = guard;
        this.cards = cards;
    }

    public record Choices(Summary summary, UUID originId) { }
    public record Board(Game game, RoundView round, List<CardInputService.Hand> hands, Set<Long> inactive,
            FormStore.Form entry, ReturnContext back) {
        public List<Membership> options(int seat) {
            return game.participants().stream().filter(m -> m.seatNo() == seat).toList();
        }
    }
    public record Destination(UUID draftId, Screen source) { }

    private static <T> T read(ValidatedDatabase db, SqliteDatabase.Work<T> work) {
        try {
            return new SqliteDatabase(db).transaction(false, work);
        } catch (ConcurrentModificationException stale) {
            throw new UpdateRejectedException(STALE);
        } catch (IllegalArgumentException missing) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        } catch (SQLException | IOException | IllegalStateException unavailable) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    private DraftRef origin(long gameId, boolean fromInput) {
        rounds.drafts().checkAction(Action.START_EDIT, null);
        var fresh = rounds.drafts().newView();
        if (fromInput && (fresh == null || fresh.data().gameId() != gameId
                || !fresh.data().input().participantsConfirmed())) throw new UpdateRejectedException(STALE);
        return fresh == null ? null : new DraftRef(fresh.id(), fresh.revision());
    }

    public Choices choices(Caller owner, long gameId) throws Exception {
        return guard.withUpdateDatabase(db -> {
            var ref = rounds.coordinator().prepare(owner, context -> origin(gameId, true));
            return new Choices(read(db, c -> GameService.history(c, gameId).summary()), ref.id());
        });
    }

    public Board board(Caller owner, long gameId, int number, boolean fromInput) throws Exception {
        return guard.withUpdateDatabase(db -> {
            var before = rounds.view(owner);
            if (before.operation().inProgress()) throw new UpdateRejectedException(BUSY);
            if (before.inputs().edit() != null) throw new UpdateRejectedException(EDIT_BLOCKED);
            record Saved(Game game, RoundView round, CardMaster master, Set<Long> inactive, BaseSnapshot base) { }
            var saved = read(db, c -> {
                var game = GameService.game(c, gameId);
                GameService.checkMembers(c, game);
                var round = GameService.round(c, game, number);
                var inactive = GameService.players(c, false).stream().filter(p -> !p.active())
                        .map(Player::playerId).collect(Collectors.toUnmodifiableSet());
                return new Saved(game, round, SqliteDatabase.loadMaster(c), inactive,
                        new BaseSnapshot(GameSnapshot.fingerprint(c, gameId)));
            });
            cards.requireImages(saved.master());
            var hands = saved.round().results().stream().map(p -> new CardInputService.Hand(
                    "ABC".substring(p.seatNo() - 1, p.seatNo()),
                    new Membership(p.playerId(), p.seatNo(), p.nameAtGame()),
                    CardInputService.months(saved.master(), p.cardIds(), List.of(), true), p.cardIds().size())).toList();
            return rounds.coordinator().prepare(owner, context -> {
                if (rounds.view(owner).operation().generation() != before.operation().generation())
                    throw new UpdateRejectedException(STALE);
                var ref = origin(gameId, fromInput);
                var back = new ReturnContext(fromInput ? Screen.S02 : Screen.S10,
                        ref == null ? null : ref.id(), gameId, number, 0);
                var confirmation = new FormStore.RoundConfirmation(ref, saved.game().totalRounds(), saved.base(), back);
                var form = rounds.forms().confirmRound(context, Action.START_EDIT, Target.round(gameId, number), confirmation);
                return new Board(saved.game(), saved.round(), hands, saved.inactive(), form, back);
            });
        });
    }

    public Destination start(Caller owner, long gameId, int number, FormStore.Form form, List<Long> players)
            throws Exception {
        if (form.kind() != FormStore.Kind.CONFIRMATION || !form.target().equals(Target.round(gameId, number)))
            throw new UpdateRejectedException(STALE);
        var drafts = rounds.drafts();
        var selected = List.copyOf(players);
        var prepared = new DraftSeed[1];
        return guard.withUpdateDatabase(db -> rounds.submit(owner, form, Action.START_EDIT, null, new byte[0], () -> {
            var shown = rounds.forms().resolve(form.id()).round();
            if (shown == null) throw new UpdateRejectedException(STALE);
            drafts.validateNewReference(shown.previous());
            var fresh = drafts.newView();
            if (fresh != null && fresh.data().gameId() == gameId && !fresh.data().baseSnapshot().equals(shown.base()))
                throw new UpdateRejectedException(STALE);
            prepared[0] = read(db, c -> {
                var game = GameService.requireEditTarget(c, gameId, number, shown.totalRounds(), shown.base().fingerprint());
                if (CardInputService.assigned(game.participants(), selected).size() != 3) return null;
                var seats = GameService.round(c, game, number).results();
                var input = CardSelection.savedInput(SqliteDatabase.loadMaster(c), selected,
                        seats.get(0).cardIds(), seats.get(1).cardIds(), seats.get(2).cardIds());
                return new DraftSeed(gameId, number, game.totalRounds(), input, shown.base(), shown.back());
            });
        }, command -> {
            var shown = rounds.forms().resolve(form.id()).round();
            if (prepared[0] == null)
                return new Completion<>(CompletionKind.INPUT_INVALID, new Destination(null, shown.back().screen()));
            var id = drafts.createEdit(command.update(), shown.previous(), () -> prepared[0]);
            rounds.forms().cancelConfirmation(command.update(), form.id());
            return new Completion<>(CompletionKind.SUCCESS, new Destination(id, shown.back().screen()));
        }).value());
    }
}
