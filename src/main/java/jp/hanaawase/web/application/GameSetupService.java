package jp.hanaawase.web.application;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.GameSnapshot;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.web.lifecycle.ReadinessGuard;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import static jp.hanaawase.web.application.InputModels.*;
import static jp.hanaawase.web.application.UpdateRejectedException.Reason.*;

@Service
public class GameSetupService {
    private final ReadinessGuard guard;
    private final RoundDraftService service;

    public GameSetupService(ReadinessGuard guard, RoundDraftService service) {
        this.guard = guard;
        this.service = service;
    }

    public List<GameService.PlayerSummary> players(boolean includeInactive) throws Exception {
        return guard.withDatabase(db -> new SqliteDatabase(db).transaction(false,
                c -> GameService.playerSummaries(c, !includeInactive)));
    }

    public PlayerHistory playerHistory(long playerId) throws Exception {
        return guard.withDatabase(db -> new SqliteDatabase(db).transaction(false,
                c -> PlayerHistory.read(c, playerId)));
    }

    public static GameSetupInput selection(List<Long> ids, int rounds) {
        if (ids == null) ids = List.of();
        if (ids.stream().anyMatch(id -> id == null || id <= 0) || new HashSet<>(ids).size() != ids.size())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        try { return new GameSetupInput(ids, rounds); }
        catch (IllegalArgumentException invalid) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST); }
    }

    public record Request(UUID setupId, FormStore.Form form, Action action, String token,
            GameSetupInput input, String name, DraftRef previous, boolean approved) {
        public Request {
            if (!List.of(Action.START_GAME, Action.REGISTER_PLAYER, Action.RENAME_PLAYER, Action.DEACTIVATE_PLAYER).contains(action))
                throw new IllegalArgumentException("Unknown setup command");
        }

        @Override public String toString() { return "SetupRequest[redacted]"; }

        byte[] content() {
            // All fields preceding the free-form name are canonical typed scalars or ordered numeric IDs.
            return (setupId + "|" + input.selectedPlayerIds() + "|" + input.totalRounds() + "|"
                    + previous + "|" + approved + "|" + name.strip()).getBytes(StandardCharsets.UTF_8);
        }
    }

    record Changed(long id, BaseSnapshot snapshot) { }
    public record Reply(OperationStore.Status operation, HttpStatus http, String message) { }

    private void checkReplacement(Request request) {
        service.drafts().checkAction(Action.START_GAME, request.form().id());
        service.drafts().validateNewReference(request.previous());
        if (request.previous() != null && !request.approved()) throw new UpdateRejectedException(APPROVAL_REQUIRED);
    }

    public Reply execute(UpdateCoordinator.Caller caller, Request request) throws Exception {
        return guard.withUpdateDatabase(db -> {
            boolean start = request.action() == Action.START_GAME;
            var input = request.input();
            var error = new String[] { "保存データを更新できませんでした。入力を確認してください。" };
            var status = new HttpStatus[] { HttpStatus.SERVICE_UNAVAILABLE };
            var plan = new DatabaseUpdate<Changed>(() -> {
                service.forms().checkSetup(request.setupId(), input);
                if (start) checkReplacement(request);
            }, () -> {
                if (start && input.selectedPlayerIds().size() != 3) {
                    status[0] = HttpStatus.BAD_REQUEST;
                    error[0] = "異なる有効な3人を選択してください。";
                    return false;
                }
                if (request.action() == Action.REGISTER_PLAYER || request.action() == Action.RENAME_PLAYER) {
                    try { GameService.validName(request.name()); }
                    catch (IllegalArgumentException invalid) {
                        status[0] = HttpStatus.BAD_REQUEST;
                        error[0] = "名前は前後の空白を除いて1～255文字で入力してください。";
                        return false;
                    }
                }
                return true;
            }, new JdbcUpdateTransaction(service.coordinator(), db), c -> {
                try {
                    if (start) {
                        var game = GameService.startGame(c, input.totalRounds(), input.selectedPlayerIds(),
                                () -> checkReplacement(request));
                        return new Changed(game.gameId(), new BaseSnapshot(GameSnapshot.fingerprint(c, game.gameId())));
                    }
                    if (request.action() == Action.REGISTER_PLAYER)
                        return new Changed(GameService.registerPlayer(c, request.name()).playerId(), null);
                    long id = Long.parseLong(request.form().target().id());
                    GameService.activePlayer(c, id);
                    if (request.action() == Action.RENAME_PLAYER) GameService.renamePlayer(c, id, request.name());
                    else GameService.deactivatePlayer(c, id);
                    return new Changed(id, null);
                } catch (GameService.PlayerChangeBlockedException blocked) {
                    status[0] = HttpStatus.CONFLICT;
                    error[0] = "E21 進行中の試合に参加しています。対象の試合番号 " + blocked.gameIds();
                    throw blocked;
                } catch (IllegalArgumentException invalid) {
                    status[0] = "Unknown player ID".equals(invalid.getMessage()) ? HttpStatus.NOT_FOUND : HttpStatus.BAD_REQUEST;
                    error[0] = "人物の登録番号と有効状態を確認してください。";
                    throw invalid;
                }
            }, change -> new OperationStore.Result(Long.toString(change.id()), new ReturnContext(
                    start ? Screen.S02 : Screen.S01, null, start ? change.id() : null, start ? 1 : null, 0)),
            (update, change) -> reflect(update, request, change));
            var result = service.updateDatabase(caller, request.form(), request.action(), request.token(), request.content(), plan);
            return new Reply(result, status[0], error[0]);
        });
    }

    void reflect(UpdateCoordinator.AcceptedUpdate update, Request request, Changed change) {
        var input = request.input();
        if (request.action() == Action.START_GAME) {
            var participants = new Input(input.selectedPlayerIds(), List.of(), List.of(), null, Stage.NEW, null, true);
            var seed = new DraftSeed(change.id(), 1, input.totalRounds(), participants, change.snapshot(),
                    new ReturnContext(Screen.S01, null, null, null, 0));
            service.drafts().replaceNew(update, request.previous(), seed.target(), request.approved(), () -> seed);
            service.forms().finishSetup(update);
        } else if (request.action() == Action.DEACTIVATE_PLAYER) {
            var remaining = input.selectedPlayerIds().stream().filter(id -> id != change.id()).toList();
            service.forms().retainSetup(update, request.setupId(), new GameSetupInput(remaining, input.totalRounds()));
        }
    }
}
