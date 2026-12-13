package jp.hanaawase.web.application;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import jp.hanaawase.io.CsvCardMasterReader;
import jp.hanaawase.lifecycle.DatabaseProcessLock;
import jp.hanaawase.lifecycle.LifecycleProcessLock;
import jp.hanaawase.persistence.*;
import jp.hanaawase.persistence.GameModels.Summary;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpSession;

import static jp.hanaawase.web.application.InputModels.*;
import static jp.hanaawase.web.application.OperationStore.State.*;
import static org.assertj.core.api.Assertions.assertThat;

/** Isolated database and observed write boundary. No HTTP route or production draft lifecycle. */
abstract class RoundSaveFixture {
    @TempDir Path root;
    private LifecycleProcessLock lifecycle;
    private DatabaseProcessLock lock;
    private final RoundDraftService service = new RoundDraftService(Clock.systemUTC());
    private final UpdateCoordinator.Caller owner = UpdateCoordinator.caller(new MockHttpSession());
    ValidatedDatabase database;
    GameService games;
    long gameId;
    List<Long> players;

    @BeforeEach void prepareDatabase() throws Exception {
        var path = root.resolve("round.db");
        lifecycle = LifecycleProcessLock.acquire(Files.createDirectory(root.resolve("home")));
        lock = DatabaseProcessLock.acquire(path);
        SqliteDatabase.initialize(path, Path.of(".")).transaction(true, c -> {
            long b = GameService.registerPlayer(c, "B").playerId();
            long cId = GameService.registerPlayer(c, "C").playerId();
            long a = GameService.registerPlayer(c, "A").playerId();
            players = List.of(a, b, cId);
            gameId = GameService.startGame(c, 3, players, () -> {}).gameId();
            return null;
        });
        var verifier = new DatabaseVerifier(Files.readString(Path.of("hanafuda_cards.sql")),
                Files.readString(Path.of("db/migrations/001_add_game_tables.sql")),
                CsvCardMasterReader.read(Path.of("hanafuda_cards.csv")));
        var validation = verifier.verify(lifecycle, lock);
        database = validation.database();
        assertThat(validation.verdict()).isEqualTo(DatabaseVerifier.Verdict.VALID);
        games = new GameService(database);
        service.coordinator().start(owner);
    }

    @AfterEach void closeDatabase() throws Exception {
        try (var life = lifecycle; var held = lock; var db = database) {
            if (db != null) assertThat(db.hasOpenConnections()).isFalse();
        }
    }

    DraftView confirmed(List<Integer> a, List<Integer> b) throws Exception {
        return new SqliteDatabase(database).transaction(false, c -> confirmed(c, a, b));
    }

    DraftView confirmed(Connection c, List<Integer> a, List<Integer> b) throws SQLException {
        var game = GameService.game(c, gameId);
        var input = new Input(players, a, b, null, Stage.C_CONFIRMED, 7L, true);
        var seed = new DraftSeed(gameId, game.nextRoundNo(), game.totalRounds(), input,
                new BaseSnapshot(GameSnapshot.fingerprint(c, gameId)), new ReturnContext(Screen.S01, null, null, null, 0));
        return new DraftView(UUID.randomUUID(), Mode.NEW, 7, seed, null);
    }

    void execute(String sql) throws Exception {
        new SqliteDatabase(database).transaction(true, c -> {
            try (var statement = c.createStatement()) { statement.execute(sql); }
            return null;
        });
    }

    Summary save(DraftView draft) {
        return committed(c -> NewRoundSave.save(c, draft));
    }

    <T> T committed(SqliteDatabase.Work<T> work) {
        var value = new AtomicReference<T>();
        var failure = attempt(work, COMMITTED, value);
        assertThat(failure).isNull();
        return value.get();
    }

    Throwable rejected(DraftView draft) throws Exception {
        return rolledBack(c -> NewRoundSave.save(c, draft));
    }

    Throwable rolledBack(SqliteDatabase.Work<Summary> work) throws Exception {
        var before = Files.readAllBytes(lock.database());
        var result = new AtomicReference<Summary>();
        var failure = attempt(work, ROLLED_BACK, result);
        assertThat(result.get()).isNull();
        assertThat(failure).isNotNull();
        assertThat(Files.readAllBytes(lock.database())).isEqualTo(before);
        return failure;
    }

    // A fixture action drives the real coordinator and OperationStore. Capture the cause
    // only inside the test: JdbcUpdateTransaction deliberately returns just the outcome.
    private <T> Throwable attempt(SqliteDatabase.Work<T> work, OperationStore.State expected, AtomicReference<T> result) {
        var form = service.prepareAction(owner, Action.SAVE_NEW, Target.game(gameId));
        var token = service.issue(owner, form, Action.SAVE_NEW);
        var cause = new AtomicReference<Exception>();
        var plan = new DatabaseUpdate<T>(() -> {}, () -> true,
                new JdbcUpdateTransaction(service.coordinator(), database), c -> {
                    try { return work.run(c); }
                    catch (Exception failure) { cause.set(failure); throw failure; }
                }, value -> new OperationStore.Result(form.target().id(), new ReturnContext(Screen.S01, null, null, null, 0)),
                (update, value) -> result.set(value));
        var status = service.updateDatabase(owner, form, Action.SAVE_NEW, token.value(), new byte[0], plan);
        assertThat(database.hasOpenConnections()).isFalse();
        assertThat(status.state()).as("work failure: %s", cause.get()).isEqualTo(expected);
        assertThat(service.status(owner, token.inquiryId())).isEqualTo(status);
        return cause.get();
    }
}
