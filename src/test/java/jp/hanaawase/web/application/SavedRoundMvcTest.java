package jp.hanaawase.web.application;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.stream.IntStream;
import jp.hanaawase.persistence.GameModels.RoundView;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.GameSnapshot;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.scoring.ScoreModels.PlayerCards;
import jp.hanaawase.scoring.ScoreModels.RoundInput;
import jp.hanaawase.web.WebApplication;
import jp.hanaawase.web.application.InputModels.Mode;
import jp.hanaawase.web.lifecycle.ReadinessGuard;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** S06 only. Seed the dedicated READY database independently of any form, owner or draft. */
@SpringBootTest(classes = {WebApplication.class, RoundCommitMvcTest.Fixture.class})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class SavedRoundMvcTest {
    private static final List<Long> PLAYERS = List.of(1L, 2L, 3L);
    private static final List<Integer> ALL = IntStream.rangeClosed(1, 48).boxed().toList();
    @Autowired MockMvc mvc;
    @Autowired ReadinessGuard guard;
    @Autowired RoundDraftService drafts;

    private static MockHttpServletRequestBuilder result(long id, int number) {
        return get("/games/{id}/rounds/{number}", id, number).header("Host", "127.0.0.1");
    }

    private static RoundInput allToC(long id, int number, long playerB) {
        return new RoundInput(id, number, List.of(new PlayerCards(1, List.of()),
                new PlayerCards(playerB, List.of()), new PlayerCards(3, ALL)));
    }

    @ParameterizedTest @ValueSource(ints = {3, 6, 9, 12})
    void completedGameRetainsActualDealerAndFixedNamesWithoutRenewingOrRecreatingInput(int count) throws Exception {
        long id = guard.withUpdateDatabase(db -> {
            var games = new GameService(db);
            long game = games.startGame(count, PLAYERS).gameId();
            long sub = games.registerPlayer("代打<旧>").playerId();
            games.registerSubstitute(game, 2, sub);
            for (int number = 1; number <= count; number++)
                games.saveRound(allToC(game, number, number == 2 ? sub : 2L), false);
            games.renamePlayer(sub, "現在名");
            return game;
        });
        var session = new MockHttpSession();
        var owner = UpdateCoordinator.caller(session);
        drafts.coordinator().start(owner);
        var before = drafts.view(owner);
        byte[] original = guard.withDatabase(db -> Files.readAllBytes(db.path()));
        for (var request : List.of(result(id, 2), result(id, 2).session(session))) {
            var response = mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse();
            assertThat(response.getHeader("Cache-Control")).contains("no-store");
            assertThat(response.getContentAsString(StandardCharsets.UTF_8))
                    .contains("第2回戦／" + count, "今回の親　B　代打&lt;旧&gt;", "次回戦なし", "保存済み")
                    .doesNotContain("現在名", "乙", "担当者未確認", "/commit");
        }
        assertThat(drafts.view(owner)).isEqualTo(before);
        byte[] after = guard.withDatabase(db -> Files.readAllBytes(db.path()));
        assertThat(after).isEqualTo(original);
    }

    @Test void nextDealerComesFromFirstGapEvenWhenViewingLastRound() throws Exception {
        long id = guard.withUpdateDatabase(db -> {
            var games = new GameService(db);
            long game = games.startGame(3, PLAYERS).gameId();
            games.saveRound(allToC(game, 1, 2), false);
            // Model an existing history with rounds 1 and 3 only, without deleting any round.
            return new SqliteDatabase(db).transaction(true, c -> {
                try (var sql = c.createStatement()) {
                    sql.executeUpdate("INSERT INTO rounds VALUES(" + game + ",3)");
                    sql.executeUpdate("""
                            INSERT INTO round_results SELECT game_id,3,player_id,seat_no,card_points,yaku_points,round_score
                            FROM round_results WHERE game_id=%d AND round_no=1
                            """.formatted(game));
                    sql.executeUpdate("""
                            INSERT INTO captured_cards SELECT game_id,3,player_id,card_id
                            FROM captured_cards WHERE game_id=%d AND round_no=1
                            """.formatted(game));
                    sql.executeUpdate("""
                            INSERT INTO round_yaku_results SELECT game_id,3,player_id,yaku_code,yaku_name,yaku_points,is_applied
                            FROM round_yaku_results WHERE game_id=%d AND round_no=1
                            """.formatted(game));
                }
                return game;
            });
        });
        var html = mvc.perform(result(id, 3)).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("今回の親　C　丙", "次回戦　第2回戦 · 親 B（担当者未確認）").doesNotContain("次回戦なし");
    }

    @Test void invalidMissingAndCorruptResultsCannotRenderAnEmptySuccess() throws Exception {
        for (String path : List.of("/games/0/rounds/1", "/games/01/rounds/1", "/games/9223372036854775808/rounds/1",
                "/games/1/rounds/0", "/games/1/rounds/13", "/games/1/rounds/x"))
            mvc.perform(get(path).header("Host", "127.0.0.1")).andExpect(status().isBadRequest());
        mvc.perform(result(1, 1)).andExpect(status().isNotFound());
        long id = guard.withUpdateDatabase(db -> {
            var games = new GameService(db);
            long game = games.startGame(3, PLAYERS).gameId();
            games.saveRound(allToC(game, 1, 2), false);
            return new SqliteDatabase(db).transaction(true, c -> {
                try (var sql = c.createStatement()) {
                    assertThat(sql.executeUpdate("UPDATE round_yaku_results SET is_applied=1 WHERE yaku_code='SHIKO'"))
                            .isEqualTo(1);
                }
                return game;
            });
        });
        mvc.perform(result(id, 2)).andExpect(status().isNotFound());
        var error = mvc.perform(result(id, 1)).andExpect(status().isServiceUnavailable())
                .andExpect(model().attribute("resultRetry", "/games/" + id + "/rounds/1"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(error).contains("再表示").doesNotContain("成立役なし", "round-score", "/commit", "SHIKO");
    }

    @TestFactory List<DynamicTest> exchangedIdsAndFixedScoresReachTheRenderedSeats() {
        var cases = CardCandidateExchangeTest.permutations(List.of(Mode.NEW), (mode, a, b, c) -> {
            long id = guard.withUpdateDatabase(db -> new SqliteDatabase(db).transaction(true, connection -> {
                long game = GameService.startGame(connection, 3, PLAYERS, () -> {}).gameId();
                var input = new RoundInput(game, 1, List.of(new PlayerCards(1, a.ids()),
                        new PlayerCards(2, b.ids()), new PlayerCards(3, c.ids())));
                GameService.saveNewRound(connection, game, 1, 3, GameSnapshot.fingerprint(connection, game),
                        (target, master) -> input);
                return game;
            }));
            var response = mvc.perform(result(id, 1)).andExpect(status().isOk()).andReturn();
            var round = (RoundView) response.getModelAndView().getModel().get("round");
            String html = response.getResponse().getContentAsString(StandardCharsets.UTF_8);
            for (int i = 0; i < 3; i++) {
                var hand = List.of(a, b, c).get(i);
                var player = round.results().get(i);
                assertThat(player.cardIds()).containsExactlyInAnyOrderElementsOf(hand.ids());
                var points = hand.points();
                points.check(player.score());
                int start = html.indexOf("data-seat=\"" + "ABC".charAt(i) + "\"");
                String seat = html.substring(start, html.indexOf("</section>", start));
                String score = (points.score() > 0 ? "+" : "") + points.score();
                assertThat(seat).contains("class=\"card-count\">" + hand.ids().size() + "枚<",
                        "class=\"card-points\">" + points.cardPoints() + "点<",
                        "class=\"yaku-points\">" + points.yakuPoints() + "点<", "class=\"round-score\">" + score + "点<");
                var text = seat.replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ");
                if (player.roles().isEmpty()) assertThat(text).contains("成立役なし");
                for (var role : player.roles())
                    assertThat(text).contains(role.name() + " " + role.points() + "点 " + (role.applied() ? "加算 " : "加算対象外 "));
            }
        });
        assertThat(cases).hasSize(102);
        return cases;
    }
}
