package jp.hanaawase.web.application;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import jp.hanaawase.io.RoundJsonReader;
import jp.hanaawase.persistence.GameModels.Summary;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.GameSnapshot;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.scoring.ScoreModels.PlayerCards;
import jp.hanaawase.scoring.ScoreModels.RoundInput;
import jp.hanaawase.web.WebApplication;
import jp.hanaawase.web.lifecycle.ApplicationLifecycle;
import jp.hanaawase.web.lifecycle.ReadinessGuard;
import org.junit.jupiter.api.Test;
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

import static jp.hanaawase.web.application.InputModels.*;
import static jp.hanaawase.web.application.UpdateCoordinator.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Exercise the read routes, including filters and rendering, against a dedicated READY database. */
@SpringBootTest(classes = {WebApplication.class, RoundCommitMvcTest.Fixture.class})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class GameResultsMvcTest {
    private static final List<Long> PLAYERS = List.of(1L, 2L, 3L);
    private static final List<Integer> ALL = IntStream.rangeClosed(1, 48).boxed().toList();
    private static final List<String> PAGES = List.of("summary", "history", "final");
    private static final String HOST = "127.0.0.1";
    @Autowired MockMvc mvc;
    @Autowired ReadinessGuard guard;
    @Autowired RoundDraftService drafts;
    @Autowired ApplicationLifecycle lifecycle;

    private static RoundInput q(long game, int number, long b) {
        return new RoundInput(game, number, List.of(new PlayerCards(1, ALL.subList(0, 16)),
                new PlayerCards(b, ALL.subList(16, 32)), new PlayerCards(3, ALL.subList(32, 48))));
    }

    private static String path(long game, String page) {
        return "/games/" + game + "/" + page;
    }

    private static MockHttpServletRequestBuilder read(long game, String page) {
        return get(path(game, page)).header("Host", HOST);
    }

    private String page(Summary expected, String name, MockHttpSession session) throws Exception {
        var request = read(expected.game().gameId(), name);
        if (session != null) request.session(session);
        var result = mvc.perform(request).andExpect(status().isOk())
                .andExpect(model().attribute("summary", expected)).andReturn().getResponse();
        assertThat(result.getHeader("Cache-Control")).contains("no-store");
        var html = result.getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).doesNotContain("<form", "/commit", "/resume", "/substitute", "/edit", "/delete");
        return html;
    }

    private static String row(String html, String attribute) {
        int start = html.indexOf(attribute);
        assertThat(start).as(attribute).isNotNegative();
        return html.substring(start, html.indexOf("</tr>", start));
    }

    private byte[] database() throws Exception {
        return guard.withDatabase(db -> Files.readAllBytes(db.path()));
    }

    @Test void firstRoundAndHistoryKeepThePendingNewInputAndTheDatabaseIntact() throws Exception {
        var summary = guard.withUpdateDatabase(db -> {
            var games = new GameService(db);
            long game = games.startGame(3, PLAYERS).gameId();
            games.saveRound(q(game, 1, 2), false);
            return games.summary(game, null);
        });
        long id = summary.game().gameId();
        var session = new MockHttpSession();
        var owner = caller(session);
        drafts.coordinator().start(owner);
        var base = guard.withDatabase(db -> new SqliteDatabase(db).transaction(false,
                c -> new BaseSnapshot(GameSnapshot.fingerprint(c, id))));
        var pending = new Input(PLAYERS, List.of(), List.of(), List.of(1, 2, 3), Stage.NEW, null, true);
        var seed = new DraftSeed(id, 2, 3, pending, base, new ReturnContext(Screen.S07, null, id, 1, 0));
        var form = drafts.prepareAction(owner, Action.NEXT_ROUND, seed.target());
        drafts.submit(owner, form, Action.NEXT_ROUND, null, new byte[0], command ->
                new Completion<>(CompletionKind.SUCCESS, drafts.drafts().createNew(command.update(), () -> seed)));
        var before = drafts.view(owner);
        assertThat(before.inputs().fresh().data()).isEqualTo(seed);
        var bytes = database();
        String detail = mvc.perform(read(id, "rounds/1").session(session)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(detail).contains("href=\"" + path(id, "summary") + "\"",
                path(id, "history?round=1#round-1"), "/players/1/stats?game=" + id + "&amp;round=1");
        for (var reader : List.of(session, new MockHttpSession())) {
            var html = page(summary, "summary", reader);
            String dealer = reader == session ? "次回戦　第2回戦 · 親 B（乙）" : "次回戦　第2回戦 · 親 B（担当者未確認）";
            assertThat(html).contains(dealer, path(id, "history"))
                    .containsOnlyOnce("id=\"next-round\"")
                    .doesNotContain(path(id, "final"), path(id, "drafts"))
                    .containsSubsequence("data-seat=\"A\"", "+140点", "data-seat=\"C\"", "-5点", "data-seat=\"B\"", "-135点");
            String input = "/drafts/" + before.inputs().fresh().id() + "/a";
            if (reader == session) {
                assertThat(html).contains("href=\"" + input + "\"", "第2回戦の入力を続ける")
                        .doesNotContain("第2回戦を始める", "入力へ戻る");
            } else {
                assertThat(html).containsPattern("<button(?=[^>]*id=\"next-round\")[^>]*disabled")
                        .contains("第2回戦を始める", "読取り専用").doesNotContain(input, "回戦の入力を続ける");
            }
            var history = page(summary, "history", reader);
            assertThat(history).contains(dealer, "/players/2/stats?game=" + id + "&amp;round=1");
            mvc.perform(get("/players/2/stats").header("Host", HOST).session(reader)
                            .param("game", Long.toString(id)).param("round", "1"))
                    .andExpect(status().isOk()).andExpect(model().attribute("back", path(id, "history?round=1#round-1")));
            assertThat(row(history, "data-round=\"1\"")).contains(path(id, "rounds/1"))
                    .containsSubsequence("甲", "+140点", "乙", "-135点", "丙", "-5点");
            assertThat(row(history, "data-round=\"2\"")).contains("未登録").doesNotContain("0点", "欠番", "/rounds/");
            mvc.perform(read(id, "final").session(reader)).andExpect(status().isSeeOther())
                    .andExpect(redirectedUrl(path(id, "summary")));
        }
        assertThat(drafts.view(owner)).isEqualTo(before);
        assertThat(database()).isEqualTo(bytes);
    }

    @Test void twoDifferentPeopleShareTheSeatTotalButEachHasOneAppearance() throws Exception {
        var summary = guard.withUpdateDatabase(db -> {
            var games = new GameService(db);
            long id = games.startGame(3, PLAYERS).gameId();
            games.registerSubstitute(id, 2, games.registerPlayer("代打").playerId());
            games.saveRound(q(id, 1, 2), false);
            games.saveRound(q(id, 2, 4), false);
            return games.summary(id, null);
        });
        var bytes = database();
        long id = summary.game().gameId();
        var scores = page(summary, "summary", null);
        assertThat(row(scores, "data-seat=\"A\"")).contains("+280点");
        assertThat(row(scores, "data-seat=\"B\"")).contains("-270点", "乙", "代打");
        assertThat(row(scores, "data-seat=\"C\"")).contains("-10点");
        for (int person : List.of(2, 4)) {
            var html = mvc.perform(get("/players/" + person + "/stats").header("Host", HOST))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
            assertThat(html).contains("id=\"confirmed-count\">1回戦", "id=\"total-score\">-135点",
                    "id=\"average\">-135.0点／回戦");
        }
        var detail = mvc.perform(read(id, "history").param("round", "2")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(detail).contains("/games?history=" + id + "&amp;round=2", "/players/4/stats?game=" + id + "&amp;round=2");
        mvc.perform(get("/games").header("Host", HOST).param("history", Long.toString(id)).param("round", "2"))
                .andExpect(status().isOk()).andExpect(model().attribute("back", path(id, "history?round=2#round-2")));
        assertThat(database()).isEqualTo(bytes);
    }

    @ParameterizedTest @ValueSource(ints = {3, 6, 9, 12})
    void onlyTheLastMissingRoundEnablesTheFinalWithSubstituteAndReturn(int count) throws Exception {
        var partial = guard.withUpdateDatabase(db -> {
            var games = new GameService(db);
            long id = games.startGame(count, PLAYERS).gameId();
            long sub = games.registerPlayer("代打<旧>").playerId();
            games.registerSubstitute(id, 2, sub);
            for (int n = 1; n < count; n++) games.saveRound(q(id, n, n == 2 ? sub : 2), false);
            return games.summary(id, null);
        });
        long id = partial.game().gameId();
        assertThat(page(partial, "summary", null)).contains("進行中", "id=\"next-round\"")
                .doesNotContain(path(id, "final"));
        mvc.perform(read(id, "final")).andExpect(status().isSeeOther()).andExpect(redirectedUrl(path(id, "summary")));
        var complete = guard.withUpdateDatabase(db -> {
            var games = new GameService(db);
            games.saveRound(q(id, count, 2), false);
            games.renamePlayer(4, "現在名");
            return games.summary(id, null);
        });
        var bytes = database();
        var owner = caller(new MockHttpSession());
        var before = drafts.view(owner);
        var scores = page(complete, "summary", null);
        assertThat(scores).contains(path(id, "final"), "次回戦なし", "担当者の交代あり")
                .doesNotContain("id=\"next-round\"", "現在名");
        var history = page(complete, "history", null);
        assertThat(history).contains("第2回戦からB：乙（登録番号 2）→代打&lt;旧&gt;（登録番号 4）",
                "第3回戦からB：代打&lt;旧&gt;（登録番号 4）→乙（登録番号 2）").doesNotContain("現在名", "代打<旧>");
        assertThat(row(history, "data-round=\"2\"")).contains(path(id, "rounds/2"), "代打&lt;旧&gt;",
                "+280点", "-270点", "-10点", "1位", "2位", "3位");
        assertThat(row(history, "data-round=\"3\"")).contains("乙", "-405点");
        for (int n = 1; n <= count; n++)
            assertThat(row(history, "data-round=\"" + n + "\"")).contains(path(id, "rounds/" + n));
        var result = page(complete, "final", null);
        assertThat(result).contains("優勝：A", "代打&lt;旧&gt;", path(id, "history"))
                .doesNotContain("id=\"next-round\"", "現在名", "同着優勝");
        assertThat(row(result, "data-seat=\"A\"")).contains("1位", "+" + 140 * count + "点");
        assertThat(row(result, "data-seat=\"B\"")).contains("3位", -135 * count + "点");
        assertThat(row(result, "data-seat=\"C\"")).contains("2位", -5 * count + "点");
        assertThat(drafts.view(owner)).isEqualTo(before);
        assertThat(database()).isEqualTo(bytes);
    }

    @ParameterizedTest @ValueSource(ints = {3, 6})
    void tiesUseCompetitionRanksAndAllWinningSeats(int count) throws Exception {
        // ALL-X is +1116 for X and -558 for each other seat. ABC gives 0 each.
        // AB three times gives +1674, +1674 and -3348. All months are 0/4 per seat.
        var summary = guard.withUpdateDatabase(db -> {
            var games = new GameService(db);
            long id = games.startGame(count, PLAYERS).gameId();
            for (int n = 1; n <= count; n++) {
                int seat = (n - 1) % (count == 3 ? 3 : 2) + 1;
                var hands = PLAYERS.stream().map(p -> new PlayerCards(p, p == seat ? ALL : List.of())).toList();
                games.saveRound(new RoundInput(id, n, hands), false);
            }
            return games.summary(id, null);
        });
        boolean three = count == 3;
        var result = page(summary, "final", null);
        assertThat(result).contains("同着優勝：A・B");
        if (three) assertThat(result).contains("同着優勝：A・B・C");
        else assertThat(result).doesNotContain("同着優勝：A・B・C");
        for (var html : List.of(result, page(summary, "summary", null))) {
            assertThat(html).containsSubsequence("data-seat=\"A\"", "data-seat=\"B\"", "data-seat=\"C\"");
            for (String seat : List.of("A", "B"))
                assertThat(row(html, "data-seat=\"" + seat + "\"")).contains("1位", three ? ">0点<" : ">+1674点<");
            assertThat(row(html, "data-seat=\"C\"")).contains(three ? "1位" : "3位", three ? ">0点<" : ">-3348点<");
        }
    }

    @Test void noSavedRoundsMeanZeroTotalsButNoRanksOrDetailLinks() throws Exception {
        var summary = guard.withUpdateDatabase(db -> {
            var games = new GameService(db);
            return games.summary(games.startGame(3, PLAYERS).gameId(), null);
        });
        for (String page : List.of("summary", "history")) {
            var html = page(summary, page, null);
            for (String seat : List.of("A", "B", "C"))
                assertThat(row(html, "data-seat=\"" + seat + "\"")).contains("未確定", "0点");
            assertThat(html).doesNotContain("1位", "/rounds/", "欠番", "/final");
        }
    }

    @Test void savedZeroScoresAreNotGapsAndUnusedMembersAreNotSubstitutions() throws Exception {
        var zero = RoundJsonReader.read(Path.of("samples/rounds/three-way-tie.json"));
        var summary = guard.withUpdateDatabase(db -> {
            var games = new GameService(db);
            long id = games.startGame(3, PLAYERS).gameId();
            games.registerSubstitute(id, 2, games.registerPlayer("未出場").playerId());
            return games.saveRound(new RoundInput(id, 1, IntStream.range(0, 3)
                    .mapToObj(i -> new PlayerCards(PLAYERS.get(i), zero.capturedCards().get(i).cardIds()))
                    .toList()), false);
        });
        var html = page(summary, "history", null);
        assertThat(html).contains("未出場", "担当なし").doesNotContain("担当者の交代あり", "+0点");
        assertThat(row(html, "data-round=\"1\"")).contains(path(summary.game().gameId(), "rounds/1"))
                .containsSubsequence(">0点<", "1位", ">0点<", "1位", ">0点<", "1位")
                .doesNotContain("未出場", "未登録");
    }

    @Test void lastNumberPresentDoesNotCompleteAGameWithAGap() throws Exception {
        var summary = guard.withUpdateDatabase(db -> {
            var games = new GameService(db);
            long id = games.startGame(3, PLAYERS).gameId();
            games.saveRound(q(id, 1, 2), false);
            // Clone a valid saved round into slot 3, leaving slot 2 blank without deleting anything.
            new SqliteDatabase(db).transaction(true, c -> {
                try (var sql = c.createStatement()) {
                    sql.executeUpdate("INSERT INTO rounds VALUES(" + id + ",3)");
                    sql.executeUpdate("INSERT INTO round_results SELECT game_id,3,player_id,seat_no,card_points,"
                            + "yaku_points,round_score FROM round_results WHERE game_id=" + id + " AND round_no=1");
                    sql.executeUpdate("INSERT INTO captured_cards SELECT game_id,3,player_id,card_id"
                            + " FROM captured_cards WHERE game_id=" + id + " AND round_no=1");
                    sql.executeUpdate("INSERT INTO round_yaku_results SELECT game_id,3,player_id,yaku_code,yaku_name,"
                            + "yaku_points,is_applied FROM round_yaku_results WHERE game_id=" + id + " AND round_no=1");
                }
                return null;
            });
            return games.summary(id, null);
        });
        long id = summary.game().gameId();
        for (String page : List.of("summary", "history")) {
            var html = page(summary, page, null);
            assertThat(html).contains("進行中", "次回戦　第2回戦 · 親 B（担当者未確認）", "+280点", "-270点", "-10点")
                    .doesNotContain(path(id, "final"), path(id, "rounds/2"));
            assertThat(row(html, "data-round=\"2\"")).contains("未登録（欠番）").doesNotContain("0点", "位");
            assertThat(row(html, "data-round=\"3\"")).contains(path(id, "rounds/3"));
        }
        mvc.perform(read(id, "rounds/2")).andExpect(status().isNotFound());
        mvc.perform(read(id, "final")).andExpect(status().isSeeOther()).andExpect(redirectedUrl(path(id, "summary")));
    }

    @Test void invalidMissingAndDamagedGamesCannotBeRenderedOrRepaired() throws Exception {
        for (String page : PAGES) {
            for (String id : List.of("0", "01", "-1", "x", "9223372036854775808"))
                mvc.perform(get("/games/{id}/{page}", id, page).header("Host", HOST)).andExpect(status().isBadRequest());
            mvc.perform(read(1, page)).andExpect(status().isNotFound());
        }
        long id = guard.withUpdateDatabase(db -> {
            var games = new GameService(db);
            long game = games.startGame(3, PLAYERS).gameId();
            for (int n = 1; n <= 3; n++) games.saveRound(q(game, n, 2), false);
            return new SqliteDatabase(db).transaction(true, c -> {
                try (var sql = c.createStatement()) {
                    assertThat(sql.executeUpdate("UPDATE round_results SET round_score=0 WHERE round_no=2")).isEqualTo(3);
                }
                return game;
            });
        });
        var bytes = database();
        for (String page : PAGES) {
            var error = mvc.perform(read(id, page)).andExpect(status().isServiceUnavailable())
                    .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
            assertThat(error).contains("href=\"" + path(id, page) + "\"", "再表示")
                    .doesNotContain("id=\"rankings\"", "id=\"winners\"", "round_results", "SQLException");
        }
        assertThat(database()).isEqualTo(bytes);
    }

    @Test void noNewPostEndpointsAndNoReadsAfterReadinessIsLost() throws Exception {
        for (String page : PAGES) {
            mvc.perform(post(path(1, page)).header("Host", HOST)).andExpect(status().isForbidden());
            mvc.perform(post(path(1, page)).header("Host", HOST).with(csrf())).andExpect(status().isServiceUnavailable());
        }
        lifecycle.stopAdmission();
        assertThat(guard.isReady()).isFalse();
        for (String page : PAGES)
            mvc.perform(read(1, page)).andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/startup"));
    }

    @Test void readingDuringAnUpdateAndDuringRecoveryNeverResolvesTheOperation() throws Exception {
        var summary = guard.withUpdateDatabase(db -> {
            var games = new GameService(db);
            long game = games.startGame(3, PLAYERS).gameId();
            for (int n = 1; n <= 3; n++) games.saveRound(q(game, n, 2), false);
            return games.summary(game, null);
        });
        var owner = caller(new MockHttpSession());
        drafts.coordinator().start(owner);
        var form = drafts.prepareAction(owner, Action.NEXT_ROUND, Target.round(2, 1));
        var running = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var update = executor.submit(() -> drafts.submit(owner, form, Action.NEXT_ROUND, null, new byte[0], command -> {
                running.countDown();
                try { assertThat(resume.await(30, TimeUnit.SECONDS)).isTrue(); }
                catch (InterruptedException interrupted) { throw new AssertionError(interrupted); }
                command.update().requireRecovery();
                return new Completion<>(CompletionKind.SUCCESS, null);
            }));
            try {
                assertThat(running.await(30, TimeUnit.SECONDS)).isTrue();
                var before = drafts.view(owner);
                assertThat(before.operation().inProgress()).isTrue();
                for (String page : PAGES) assertThat(page(summary, page, null)).contains("更新処理中");
                assertThat(drafts.view(owner)).isEqualTo(before);
            } finally { resume.countDown(); }
            assertThatThrownBy(() -> update.get(30, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class).hasCauseInstanceOf(UpdateRejectedException.class);
        }
        var stopped = drafts.view(owner);
        assertThat(stopped.operation().recoveryRequired()).isTrue();
        for (String page : PAGES) assertThat(page(summary, page, null)).contains("更新を停止", "再起動");
        assertThat(drafts.view(owner)).isEqualTo(stopped);
    }
}
