package jp.hanaawase.web.application;

import java.sql.SQLException;
import java.util.List;
import java.util.stream.IntStream;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.scoring.ScoreModels.PlayerCards;
import jp.hanaawase.scoring.ScoreModels.RoundInput;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class NewRoundRollbackTest extends RoundSaveFixture {
    private static final List<Integer> A = IntStream.rangeClosed(1, 16).boxed().toList();
    private static final List<Integer> B = IntStream.rangeClosed(17, 32).boxed().toList();

    // TEMP triggers are visible only to the caller's connection. Fail after actual writes.
    @ParameterizedTest
    @ValueSource(strings = {
            "INSERT ON rounds",
            "INSERT ON round_results WHEN NEW.seat_no=1",
            "INSERT ON round_results WHEN NEW.seat_no=2",
            "INSERT ON round_results WHEN NEW.seat_no=3",
            "INSERT ON captured_cards WHEN NEW.card_id=27",
            "INSERT ON round_yaku_results WHEN NEW.yaku_code='OMOTE_SUGAWARA'",
            "UPDATE ON games WHEN NEW.status='COMPLETED'"
    })
    void partialWriteOrStatusFailureRestoresBothEarlierRounds(String event) throws Exception {
        save(confirmed(A, B));
        var previous = save(confirmed(A, B));
        var third = confirmed(A, B);
        var cause = rolledBack(c -> {
            try (var statement = c.createStatement()) {
                statement.execute("CREATE TEMP TRIGGER fail AFTER " + event
                        + " BEGIN SELECT RAISE(ABORT, 'injected write failure'); END");
            }
            return NewRoundSave.save(c, third);
        });
        assertThat(cause).isInstanceOf(SQLException.class).hasMessageContaining("injected write failure");
        assertThat(games.summary(gameId, null)).isEqualTo(previous);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "UPDATE round_results SET round_score=round_score+CASE seat_no WHEN 1 THEN 1 ELSE -1 END WHERE seat_no IN (1,2)",
            "UPDATE round_yaku_results SET is_applied=1-is_applied WHERE yaku_code='SHIKO'",
            "UPDATE round_yaku_results SET yaku_name='changed' WHERE yaku_code='GOKO'"
    })
    void rejectsCorruptDetailsEvenWithUnchangedRowCountsAndZeroTotal(String damage) throws Exception {
        var draft = confirmed(List.of(), List.of());
        var cause = rolledBack(c -> {
            try (var statement = c.createStatement()) {
                statement.execute("CREATE TEMP TRIGGER corrupt AFTER UPDATE ON games BEGIN " + damage + "; END");
            }
            return NewRoundSave.save(c, draft);
        });
        assertThat(cause).isInstanceOf(IllegalStateException.class).hasMessageContaining("individual points/roles");
    }

    @Test void equivalentCardSwapStillFailsExactAllocationCheck() throws Exception {
        var draft = confirmed(List.of(1, 3), List.of(2, 4));
        var cause = rolledBack(c -> {
            try (var statement = c.createStatement()) {
                statement.execute("""
                        CREATE TEMP TRIGGER swap AFTER UPDATE ON games BEGIN
                            UPDATE captured_cards SET player_id=(SELECT player_id FROM round_results
                                WHERE seat_no=CASE captured_cards.card_id WHEN 3 THEN 2 ELSE 1 END)
                            WHERE card_id IN (3,4);
                        END
                        """);
            }
            return NewRoundSave.save(c, draft);
        });
        assertThat(cause).isInstanceOf(IllegalStateException.class).hasMessageContaining("card IDs differ");
    }

    @Test void workSeesUncommittedChangesButCannotCommitEvenAfterVerification() throws Exception {
        var draft = confirmed(A, B);
        var cause = rolledBack(c -> {
            var saved = NewRoundSave.save(c, draft);
            assertThat(GameService.game(c, gameId)).isEqualTo(saved.game());
            assertThat(saved.game().confirmedRoundCount()).isOne();
            try (var other = database.open(false)) {
                assertThat(GameService.game(other, gameId).confirmedRoundCount()).isZero();
            }
            throw new SQLException("abort in outer transaction");
        });
        assertThat(cause).hasMessage("abort in outer transaction");
        assertThat(games.summary(gameId, null).rounds()).isEmpty();
    }

    @Test void callerChangesBeforeSaveInvalidateTheOriginalSnapshot() throws Exception {
        var draft = confirmed(A, B);
        var cause = rolledBack(c -> {
            try (var statement = c.createStatement()) {
                statement.executeUpdate("UPDATE cards SET name='changed' WHERE card_id=4");
            }
            return NewRoundSave.save(c, draft);
        });
        assertThat(cause).isInstanceOfSatisfying(UpdateRejectedException.class,
                e -> assertThat(e.reasonCode()).isEqualTo(UpdateRejectedException.Reason.STALE));
    }

    @Test void phaseOneStillAcceptsOddMonthlyCountsAndUnorderedPlayers() throws Exception {
        var one = List.of(1);
        var rest = IntStream.rangeClosed(2, 48).boxed().toList();
        assertThat(rejected(confirmed(one, rest))).isInstanceOf(IllegalArgumentException.class);
        var input = new RoundInput(gameId, 1, List.of(new PlayerCards(players.get(2), List.of()),
                new PlayerCards(players.get(1), rest), new PlayerCards(players.get(0), one)));
        var saved = games.saveRound(input, false);
        assertThat(games.summary(gameId, null)).isEqualTo(saved);
        assertThat(saved.rounds().getFirst().results()).extracting(p -> p.cardIds())
                .containsExactly(one, rest, List.of());
    }
}
