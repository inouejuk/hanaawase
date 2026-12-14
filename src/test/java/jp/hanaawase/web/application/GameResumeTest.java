package jp.hanaawase.web.application;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import jp.hanaawase.persistence.GameSnapshot;
import jp.hanaawase.persistence.SqliteDatabase;
import org.junit.jupiter.api.Test;

import static jp.hanaawase.web.application.InputModels.*;
import static org.assertj.core.api.Assertions.assertThat;

class GameResumeTest extends RoundSaveFixture {
    private static final List<Integer> ALL = IntStream.rangeClosed(1, 48).boxed().toList();

    @Test void membershipChangeDuringCandidateReadIsInvisibleUntilSave() throws Exception {
        save(confirmed(ALL, List.of()));
        var other = games.registerPlayer("交代候補");
        var sql = new SqliteDatabase(database);
        String before = sql.transaction(false, c -> GameSnapshot.fingerprint(c, gameId));
        var reading = new CountDownLatch(1);
        var changed = new CountDownLatch(1);
        DraftSeed seed;
        try (var pool = Executors.newSingleThreadExecutor()) {
            var writer = pool.submit(() -> {
                assertThat(reading.await(30, TimeUnit.SECONDS)).isTrue();
                return sql.transaction(true, c -> {
                    try (var insert = c.prepareStatement("INSERT INTO game_players VALUES(?,?,?,?)")) {
                        insert.setLong(1, gameId);
                        insert.setLong(2, other.playerId());
                        insert.setInt(3, 2);
                        insert.setString(4, other.name());
                        int count = insert.executeUpdate();
                        changed.countDown();
                        return count;
                    }
                });
            });
            seed = sql.transaction(false, c -> {
                var reader = (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
                        new Class<?>[]{Connection.class}, (proxy, method, args) -> {
                            if (method.getName().equals("prepareStatement")
                                    && args[0].toString().startsWith("SELECT * FROM round_results WHERE")) {
                                reading.countDown();
                                assertThat(changed.await(30, TimeUnit.SECONDS)).isTrue();
                            }
                            try { return method.invoke(c, args); }
                            catch (InvocationTargetException failure) { throw failure.getCause(); }
                        });
                return GameResumeService.prepare(reader, gameId, 2, Screen.S07, true);
            });
            assertThat(writer.get(30, TimeUnit.SECONDS)).isOne();
        }
        assertThat(seed.roundNo()).isEqualTo(2);
        assertThat(seed.input().playersBySeat()).isEqualTo(players);
        assertThat(seed.baseSnapshot().fingerprint()).isEqualTo(before);
        var current = confirmed(ALL, List.of());
        assertThat(current.data().baseSnapshot()).isNotEqualTo(seed.baseSnapshot());
        var stale = new DraftSeed(gameId, 2, 3, current.data().input(), seed.baseSnapshot(), seed.returnContext());
        var failure = rejected(new DraftView(current.id(), Mode.NEW, current.revision(), stale, null));
        assertThat(failure).isInstanceOf(UpdateRejectedException.class);
        assertThat(games.game(gameId).nextRoundNo()).isEqualTo(2);
    }
}
