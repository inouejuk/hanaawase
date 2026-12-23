package jp.hanaawase.web.application;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.GameSnapshot;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.scoring.ScoreModels.PlayerCards;
import jp.hanaawase.scoring.ScoreModels.RoundInput;
import jp.hanaawase.web.WebApplication;
import jp.hanaawase.web.lifecycle.ApplicationLifecycle;
import jp.hanaawase.web.lifecycle.ReadinessGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static jp.hanaawase.web.application.InputModels.*;
import static jp.hanaawase.web.application.UpdateCoordinator.caller;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** READY, filters, real rendered forms and the single published NEW slot. */
@SpringBootTest(classes = {WebApplication.class, RoundCommitMvcTest.Fixture.class, GameResumeMvcTest.Time.class})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class GameResumeMvcTest {
    @TestConfiguration(proxyBeanMethods = false)
    static class Time {
        @Bean @Primary DatabaseUpdateTest.MutableClock testClock() { return new DatabaseUpdateTest.MutableClock(); }
    }

    private static final String HOST = "127.0.0.1";
    private static final List<Long> PLAYERS = List.of(1L, 2L, 3L);
    private static final String SUMMARY = "/games/1/summary";
    private static final String NEXT = "/games/1/drafts";
    private static final String RESUME = "/games/1/resume";
    private static final String SWITCH = "/games/2/resume";
    private final MockHttpSession session = new MockHttpSession();
    @Autowired MockMvc mvc;
    @Autowired ReadinessGuard guard;
    @Autowired RoundDraftService drafts;
    @Autowired RoundEditStartService editStart;
    @Autowired DatabaseUpdateTest.MutableClock clock;
    @Autowired ApplicationLifecycle lifecycle;
    @Autowired RoundCommitMvcTest.Fixture fixture;

    @BeforeEach void begin() throws Exception {
        assertThat(guard.isReady()).isTrue();
        mvc.perform(post("/session/start").session(session).header("Host", HOST).with(csrf()))
                .andExpect(status().isSeeOther());
    }

    private RoundDraftService.View view() { return drafts.view(caller(session)); }
    private DraftView fresh() { return view().inputs().fresh(); }
    private String draft(String screen) { return "/drafts/" + fresh().id() + "/" + screen; }
    private byte[] database() throws Exception { return guard.withDatabase(db -> Files.readAllBytes(db.path())); }

    private String read(String path) throws Exception {
        var response = mvc.perform(get(path).header("Host", HOST).session(session))
                .andExpect(status().isOk()).andReturn().getResponse();
        assertThat(response.getHeader("Cache-Control")).contains("no-store");
        return response.getContentAsString(StandardCharsets.UTF_8);
    }

    // Preserve repeated fields and the rendered generation. Avoid dumping token-bearing HTML on failure.
    private MockHttpServletRequestBuilder form(String html, String path) {
        var match = Pattern.compile("(?s)<form\\b[^>]*action=\"" + Pattern.quote(path)
                + "\"[^>]*>(.*?)</form>").matcher(html);
        assertThat(match.find()).as("POST %s", path).isTrue();
        var fields = Pattern.compile("<input\\b(?=[^>]*type=\"hidden\")(?=[^>]*name=\"([^\"]+)\")"
                + "(?=[^>]*value=\"([^\"]*)\")[^>]*>").matcher(match.group(1));
        var request = post(path).servletPath(path).header("Host", HOST).session(session)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED);
        boolean hasCsrf = false;
        while (fields.find()) {
            if (fields.group(1).equals("_csrf")) hasCsrf = true;
            else request.param(fields.group(1), fields.group(2));
        }
        assertThat(hasCsrf).as("CSRF for %s", path).isTrue();
        return request;
    }

    private String submit(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.with(csrf())).andExpect(status().isSeeOther())
                .andReturn().getResponse().getRedirectedUrl();
    }

    private void startGame(int count) throws Exception {
        var setup = form(read("/"), "/session/setup").param("selected", "1", "2", "3")
                .param("totalRounds", Integer.toString(count)).param("command", "start");
        var confirmation = mvc.perform(setup.with(csrf())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(submit(form(confirmation, "/games"))).isEqualTo(draft("a"));
    }

    private void select(String from, String to, int first) throws Exception {
        var hand = IntStream.range(first, first + 16).mapToObj(Integer::toString).toArray(String[]::new);
        assertThat(submit(form(read(draft(from)), draft("selection")).param("cardIds", hand).param("to", to)))
                .isEqualTo(draft(to));
    }

    private MockHttpServletRequestBuilder reviewQ() throws Exception {
        select("a", "b", 1);
        select("b", "c", 17);
        assertThat(submit(form(read(draft("c")), draft("confirm-c")).param("confirmed", "yes")))
                .isEqualTo(draft("confirm"));
        return form(read(draft("confirm")), draft("commit"));
    }

    private void saveQ(int number) throws Exception {
        var result = submit(reviewQ());
        assertThat(result).isEqualTo("/games/1/rounds/" + number);
        assertThat(fresh()).isNull();
        assertThat(read(result)).contains("+140点", "-135点", "-5点", SUMMARY);
        assertThat(fresh()).isNull();
    }

    private MockHttpServletRequestBuilder confirm(String b) throws Exception {
        return form(read(draft("participants")), draft("participants"))
                .param("playerAId", "1").param("playerBId", b).param("playerCId", "3");
    }

    @ParameterizedTest @ValueSource(ints = {3, 6, 9, 12})
    void allScheduledRoundsUseExplicitFormsAndReleaseTheSlotAfterEachSave(int count) throws Exception {
        startGame(count);
        String previous = null;
        String lastStart = null;
        for (int n = 1; n <= count; n++) {
            if (n > 1) {
                var page = read(SUMMARY);
                lastStart = page;
                assertThat(page.contains("第" + n + "回戦を始める")).isTrue();
                assertThat(page.contains("回戦の入力を続ける")).isFalse();
                assertThat(fresh()).isNull();
                var bytes = database();
                assertThat(submit(form(page, NEXT))).isEqualTo(draft("a"));
                assertThat(database()).isEqualTo(bytes);
                var after = view();
                mvc.perform(form(page, NEXT).with(csrf())).andExpect(status().isConflict());
                assertThat(view()).isEqualTo(after);
            }
            assertThat(draft("a")).isNotEqualTo(previous);
            previous = draft("a");
            var data = fresh().data();
            assertThat(data.target()).isEqualTo(Target.round(1, n));
            assertThat(data.totalRounds()).isEqualTo(count);
            assertThat(data.input()).isEqualTo(new Input(PLAYERS, List.of(), List.of(), null, Stage.NEW, null, true));
            assertThat(read(SUMMARY)).containsOnlyOnce("id=\"next-round\"")
                    .contains("href=\"" + previous + "\"", "第" + n + "回戦の入力を続ける")
                    .doesNotContain(NEXT, "回戦を始める");
            var a = read(previous);
            assertThat(a.contains("親 " + "ABC".charAt((n - 1) % 3))).isTrue();
            for (String label : List.of("履歴", "再開", "修正", "代打")) assertThat(a.contains(label)).isTrue();
            saveQ(n);
        }
        var summary = read(SUMMARY);
        assertThat(summary).contains("/games/1/final")
                .doesNotContain(NEXT, "次回戦へ", "回戦を始める", "回戦の入力を続ける");
        assertThat(read("/games/1/final")).contains("優勝：A", "+" + 140 * count + "点");
        assertThat(read("/games")).contains("/games/1/final", "/games/1/history").doesNotContain(RESUME);
        var completed = database();
        mvc.perform(form(lastStart, NEXT).with(csrf())).andExpect(status().isConflict());
        assertThat(database()).isEqualTo(completed);
        assertThat(fresh()).isNull();
        var game = guard.withDatabase(db -> new GameService(db).game(1));
        assertThat(game.confirmedRoundCount()).isEqualTo(count);
        assertThat(game.nextRoundNo()).isNull();
    }

    private static RoundInput q(long id, int round) {
        return new RoundInput(id, round, PLAYERS.stream().map(p -> {
            int last = p.intValue() * 16;
            return new PlayerCards(p, IntStream.rangeClosed(last - 15, last).boxed().toList());
        }).toList());
    }

    private void gap() throws Exception {
        gap(List.of(3, 4));
    }

    private void gap(List<Integer> later) throws Exception {
        guard.withUpdateDatabase(db -> {
            var games = new GameService(db);
            games.startGame(6, PLAYERS);
            games.registerSubstitute(1, 2, games.registerPlayer("丁").playerId());
            games.saveRound(q(1, 1), false);
            // GAP: clone Q to 3 and 4 with 丁 in B, leaving 2 empty. No deletion.
            return new SqliteDatabase(db).transaction(true, c -> {
                try (var sql = c.createStatement()) {
                    for (int n : later) {
                        String copy = " SELECT game_id," + n + ",CASE player_id WHEN 2 THEN 4 ELSE player_id END,";
                        String onlyFirst = " WHERE game_id=1 AND round_no=1";
                        sql.executeUpdate("INSERT INTO rounds VALUES(1," + n + ")");
                        sql.executeUpdate("INSERT INTO round_results" + copy
                                + "seat_no,card_points,yaku_points,round_score FROM round_results" + onlyFirst);
                        sql.executeUpdate("INSERT INTO captured_cards" + copy + "card_id FROM captured_cards" + onlyFirst);
                        sql.executeUpdate("INSERT INTO round_yaku_results" + copy
                                + "yaku_code,yaku_name,yaku_points,is_applied FROM round_yaku_results" + onlyFirst);
                    }
                }
                return null;
            });
        });
    }

    @Test void gapsAtTwoAndFourRequireTheCorrectThreeMembersAndCurrentVersion() throws Exception {
        gap(List.of(3, 5, 6));
        guard.withUpdateDatabase(db -> new GameService(db).registerPlayer("未所属"));
        var before = database();
        assertThat(submit(form(read("/games"), RESUME))).isEqualTo(draft("participants"));
        assertThat(fresh().data().target()).isEqualTo(Target.round(1, 2));
        assertThat(read(draft("participants")).contains("親 B")).isTrue();
        var initial = fresh();
        for (String path : List.of(SUMMARY, "/games")) {
            assertThat(read(path)).contains("href=\"" + draft("participants") + "\"", "第2回戦の入力を続ける")
                    .doesNotContain(NEXT, RESUME, draft("a"), "回戦を始める");
        }
        assertThat(fresh()).isEqualTo(initial);
        var stale = confirm("2");
        mvc.perform(confirm("2").with(r -> {
            r.setParameter("roundNo", "4");
            return r;
        }).with(csrf())).andExpect(status().isConflict());
        assertThat(fresh()).isEqualTo(initial);
        for (String invalid : List.of("99", "1", "5")) {
            mvc.perform(confirm(invalid).with(csrf())).andExpect(status().isBadRequest());
            assertThat(fresh().data()).isEqualTo(initial.data());
        }
        mvc.perform(confirm("1").with(r -> {
            r.setParameter("playerAId", "2");
            return r;
        }).with(csrf())).andExpect(status().isBadRequest());
        mvc.perform(stale.with(csrf())).andExpect(status().isConflict());
        assertThat(fresh().data().input().participantsConfirmed()).isFalse();
        assertThat(submit(confirm("2"))).isEqualTo(draft("a"));
        assertThat(database()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings = {"empty", "missing-first", "missing-first-with-substitute"})
    void firstRoundWithoutPredecessorNeverConfirmsItself(String scenario) throws Exception {
        boolean substitute = scenario.endsWith("substitute");
        guard.withUpdateDatabase(db -> {
            var games = new GameService(db);
            games.startGame(6, PLAYERS);
            if (substitute) games.registerSubstitute(1, 2, games.registerPlayer("丁").playerId());
            if (!scenario.equals("empty")) {
                games.saveRound(q(1, 1), false);
                games.saveRound(q(1, 2), false);
                games.deleteRound(1, 1, true);
            }
            return null;
        });
        var before = database();
        assertThat(submit(form(read("/games"), RESUME))).isEqualTo(draft("participants"));
        assertThat(fresh().data().roundNo()).isOne();
        assertThat(fresh().data().input().playersBySeat()).containsExactly(1L, substitute ? 0L : 2L, 3L);
        mvc.perform(confirm("").with(csrf())).andExpect(status().isBadRequest());
        assertThat(fresh().data().input().participantsConfirmed()).isFalse();
        assertThat(submit(confirm("2"))).isEqualTo(draft("a"));
        assertThat(database()).isEqualTo(before);
    }

    @Test void fillingTwoBeforeFiveUsesTheFourthRoundsActualPlayerAndRequiresConfirmation() throws Exception {
        gap();
        var before = database();
        assertThat(submit(form(read("/games"), RESUME))).isEqualTo(draft("participants"));
        assertThat(fresh().data().target()).isEqualTo(Target.round(1, 2));
        assertThat(fresh().data().input().playersBySeat()).isEqualTo(PLAYERS);
        var prior = view();
        assertThat(read(draft("participants")).contains("親 B")).isTrue();
        var prepared = view();
        read(draft("participants"));
        assertThat(view()).isEqualTo(prepared);
        assertThat(prepared.operation()).isEqualTo(prior.operation());
        assertThat(prepared.inputs().fresh()).isEqualTo(prior.inputs().fresh());
        assertThat(submit(confirm("2"))).isEqualTo(draft("a"));
        assertThat(database()).isEqualTo(before);
        saveQ(2);
        var after = database();
        assertThat(submit(form(read(SUMMARY), NEXT))).isEqualTo(draft("participants"));
        assertThat(fresh().data().target()).isEqualTo(Target.round(1, 5));
        var fingerprint = guard.withDatabase(db -> new SqliteDatabase(db).transaction(false,
                c -> GameSnapshot.fingerprint(c, 1)));
        assertThat(fresh().data().baseSnapshot().fingerprint()).isEqualTo(fingerprint);
        assertThat(fresh().data().input().playersBySeat()).containsExactly(1L, 4L, 3L);
        assertThat(fresh().data().input().participantsConfirmed()).isFalse();
        var candidates = read(draft("participants"));
        for (String page : List.of(SUMMARY, "/games/1/rounds/2"))
            assertThat(read(page).contains("次回戦　第5回戦 · 親 B（担当者未確認）")).isTrue();
        assertThat(candidates.contains("親 B")).isTrue();
        assertThat(candidates.matches("(?s).*<option[^>]*value=\"4\"[^>]*selected[^>]*>[^<]*丁.*")).isTrue();
        for (String page : List.of("a", "b", "c", "confirm"))
            mvc.perform(get(draft(page)).header("Host", HOST).session(session)).andExpect(status().isConflict());
        assertThat(submit(confirm("4"))).isEqualTo(draft("a"));
        assertThat(read(draft("a")).contains("B　丁")).isTrue();
        for (String page : List.of(SUMMARY, "/games/1/rounds/2"))
            assertThat(read(page).contains("次回戦　第5回戦 · 親 B（丁）")).isTrue();
        assertThat(database()).isEqualTo(after);
        saveQ(5);
        var saved = guard.withDatabase(db -> new GameService(db).summary(1, null));
        assertThat(saved.rounds().get(4).dealer().playerId()).isEqualTo(4L);
    }

    @Test void unsavedFirstRoundRequiresAChoiceAmongMembersAndPreservesInactiveMembership() throws Exception {
        assertThat(read("/games")).contains("保存済みの試合はありません");
        guard.withUpdateDatabase(db -> {
            var games = new GameService(db);
            games.startGame(3, PLAYERS);
            games.registerSubstitute(1, 2, games.registerPlayer("丁").playerId());
            return new SqliteDatabase(db).transaction(true, c -> {
                try (var sql = c.createStatement()) {
                    return sql.executeUpdate("UPDATE players SET is_active=0 WHERE player_id=4");
                }
            });
        });
        var bytes = database();
        assertThat(submit(form(read("/games"), RESUME))).isEqualTo(draft("participants"));
        var html = read(draft("participants"));
        assertThat(html.contains("無効化済み・既存所属者")).isTrue();
        var b = html.substring(html.indexOf("name=\"playerBId\""), html.indexOf("name=\"playerCId\""));
        assertThat(b.contains("selected")).isFalse();
        for (String invalid : List.of("", "1", "99")) {
            mvc.perform(confirm(invalid).with(csrf())).andExpect(status().isBadRequest());
            assertThat(fresh().data().input().participantsConfirmed()).isFalse();
        }
        assertThat(submit(confirm("4"))).isEqualTo(draft("a"));
        assertThat(fresh().data().input().playersBySeat()).containsExactly(1L, 4L, 3L);
        assertThat(database()).isEqualTo(bytes);
    }

    private void secondGame() throws Exception {
        var game = guard.withUpdateDatabase(db -> new GameService(db).startGame(3, PLAYERS));
        assertThat(game.gameId()).isEqualTo(2);
    }

    @Test void switchRequiresCurrentD04AndKeepsConfirmationUntilSuccessfulPreparation() throws Exception {
        startGame(3);
        secondGame();
        var commit = reviewQ();
        var before = view();
        assertThat(fresh().data().input().confirmedRevision()).isEqualTo(fresh().revision());
        var list = read("/games");
        assertThat(list.contains("準備成功後に切り替える") && list.contains("取消")).isTrue();
        assertThat(list.contains(draft("a"))).isTrue();
        assertThat(list.contains(RESUME)).isFalse();
        read("/games/2/history");
        read("/games");
        mvc.perform(form(list, SWITCH)).andExpect(status().isForbidden());
        mvc.perform(form(list, SWITCH).with(csrf()).session(new MockHttpSession())).andExpect(status().isConflict());
        mvc.perform(form(list, SWITCH).with(csrf()).with(r -> {
            r.removeParameter("approved");
            return r;
        })).andExpect(status().is4xxClientError());
        for (String key : List.of("previousId", "previousRevision", "formId", "bootId", "generation", "revision")) {
            mvc.perform(form(list, SWITCH).with(csrf()).with(r -> {
                r.setParameter(key, key.endsWith("Id") ? UUID.randomUUID().toString() : "99");
                return r;
            })).andExpect(status().isConflict());
        }
        assertThat(view()).isEqualTo(before);
        // Change the destination in storage after the user has seen D04.
        guard.withUpdateDatabase(db -> new GameService(db).saveRound(q(2, 1), false));
        var bytes = database();
        mvc.perform(form(list, SWITCH).with(csrf())).andExpect(status().isConflict());
        assertThat(fresh()).isEqualTo(before.inputs().fresh());
        var updated = read("/games");
        assertThat(submit(form(updated, SWITCH))).isEqualTo(draft("participants"));
        assertThat(fresh().id()).isNotEqualTo(before.inputs().fresh().id());
        assertThat(fresh().data().target()).isEqualTo(Target.round(2, 2));
        assertThat(fresh().data().input()).isEqualTo(new Input(PLAYERS, List.of(), List.of(), null, Stage.NEW, null, false));
        var switched = view();
        mvc.perform(form(updated, SWITCH).with(csrf())).andExpect(status().isConflict());
        mvc.perform(commit.with(csrf())).andExpect(status().isConflict());
        assertThat(view()).isEqualTo(switched);
        assertThat(database()).isEqualTo(bytes);
    }

    @Test void corruptEarlierRoundCannotCostTheOwnerTheirConfirmedInput() throws Exception {
        startGame(3);
        secondGame();
        reviewQ();
        guard.withUpdateDatabase(db -> {
            var games = new GameService(db);
            games.saveRound(q(2, 1), false);
            return games.saveRound(q(2, 2), false);
        });
        var list = read("/games");
        var before = view();
        assertThat(fresh().data().input().confirmedRevision()).isEqualTo(fresh().revision());
        // The immediate predecessor is intact. Only the first round disagrees with its cards.
        int changed = guard.withUpdateDatabase(db -> new SqliteDatabase(db).transaction(true, c -> {
            try (var sql = c.createStatement()) {
                return sql.executeUpdate("UPDATE round_results SET round_score=round_score+1 "
                        + "WHERE game_id=2 AND round_no=1 AND seat_no=1");
            }
        }));
        assertThat(changed).isOne();
        var bytes = database();
        mvc.perform(form(list, SWITCH).with(csrf())).andExpect(status().isServiceUnavailable());
        assertThat(view()).isEqualTo(before);
        assertThat(database()).isEqualTo(bytes);
    }

    @Test void completedBetweenDisplayAndPostOnlyOpensFinalAndKeepsAnotherGamesNew() throws Exception {
        startGame(3);
        secondGame();
        select("a", "b", 1);
        var original = fresh();
        var list = read("/games");
        guard.withUpdateDatabase(db -> {
            var games = new GameService(db);
            for (int n = 1; n <= 3; n++) games.saveRound(q(2, n), false);
            return null;
        });
        var bytes = database();
        assertThat(submit(form(list, SWITCH))).isEqualTo("/games/2/final");
        assertThat(read("/games/2/final")).contains("優勝：A");
        assertThat(read("/games").contains(SWITCH)).isFalse();
        assertThat(fresh()).isEqualTo(original);
        assertThat(database()).isEqualTo(bytes);
    }

    @Test void expiredTabCannotSwitchOrRecoverTheUnsavedHand() throws Exception {
        startGame(3);
        secondGame();
        select("a", "b", 1);
        var old = fresh();
        var bytes = database();
        var lastUsed = view().operation().lastUsedAt();
        clock.now = lastUsed.plusSeconds(1800).minusMillis(1);
        var tab = read("/games");
        assertThat(view().operation().lastUsedAt()).isEqualTo(lastUsed);
        for (var at : List.of(clock.now, lastUsed.plusSeconds(1800), lastUsed.plusSeconds(1801))) {
            clock.now = at;
            mvc.perform(get("/img/cards/01.png").session(session).header("Host", HOST)).andExpect(status().isOk());
            mvc.perform(form(tab, SWITCH)).andExpect(status().isForbidden());
            assertThat(view().operation().lastUsedAt()).isEqualTo(lastUsed);
        }
        assertThat(read("/games").contains(SWITCH)).isFalse();
        assertThat(view().operation().ownership()).isEqualTo(UpdateView.Ownership.EXPIRED);
        mvc.perform(form(tab, SWITCH).with(csrf())).andExpect(status().isConflict());
        begin();
        mvc.perform(form(tab, SWITCH).with(csrf())).andExpect(status().isConflict());
        assertThat(fresh()).isNull();
        assertThat(submit(form(read("/games"), RESUME))).isEqualTo(draft("participants"));
        assertThat(fresh().id()).isNotEqualTo(old.id());
        assertThat(fresh().data().target()).isEqualTo(old.data().target());
        assertThat(fresh().data().input().aCardIds()).isEmpty();
        assertThat(submit(confirm("2"))).isEqualTo(draft("a"));
        assertThat(database()).isEqualTo(bytes);
    }

    @Test void staleApprovalCannotReplaceANewerRevisionEvenFromTheSummary() throws Exception {
        startGame(3);
        secondGame();
        var next = "/games/2/drafts";
        var other = "/games/2/summary";
        var page = read(other);
        assertThat(page.contains("第1回戦を始める") && page.contains("未保存の入力を切り替えますか？")).isTrue();
        assertThat(page.contains("回戦の入力を続ける")).isFalse();
        var list = read("/games");
        select("a", "b", 1);
        var before = view();
        mvc.perform(form(page, next).with(csrf())).andExpect(status().isConflict());
        mvc.perform(form(list, SWITCH).with(csrf())).andExpect(status().isConflict());
        assertThat(view()).isEqualTo(before);
        var current = read(other);
        mvc.perform(form(current, next)).andExpect(status().isForbidden());
        assertThat(submit(form(current, next))).isEqualTo(draft("participants"));
        assertThat(fresh().data().target()).isEqualTo(Target.round(2, 1));
    }

    @Test void listIsReadOnlyForAnotherSessionAndRequiresReadiness() throws Exception {
        startGame(3);
        secondGame();
        var before = view();
        var bytes = database();
        var page = mvc.perform(get("/games").header("Host", HOST).session(new MockHttpSession()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(page).contains("このPCに保存した記録", "/games/1/history", "/games/2/history")
                .containsSubsequence("data-game-id=\"2\"", "data-game-id=\"1\"")
                .doesNotContain(RESUME, SWITCH, fresh().id().toString());
        var list = read("/games");
        assertThat(view()).isEqualTo(before);
        assertThat(database()).isEqualTo(bytes);
        lifecycle.stopAdmission();
        mvc.perform(get("/games").header("Host", HOST)).andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/startup"));
        mvc.perform(form(list, SWITCH).with(csrf())).andExpect(status().isServiceUnavailable());
        assertThat(view()).isEqualTo(before);
    }

    @Test void anInconsistentGameDoesNotHideTheOthersOrAllowSwitchingToIt() throws Exception {
        startGame(3);
        secondGame();
        var before = view();
        var list = read("/games");
        guard.withUpdateDatabase(db -> new SqliteDatabase(db).transaction(true, c -> {
            try (var sql = c.createStatement()) {
                return sql.executeUpdate("UPDATE games SET status='COMPLETED' WHERE game_id=2");
            }
        }));
        var bytes = database();
        assertThat(read("/games")).contains("試合2の保存内容を確認できません", "/games/1/history", draft("a"))
                .doesNotContain(SWITCH);
        mvc.perform(form(list, SWITCH).with(csrf())).andExpect(status().isServiceUnavailable());
        assertThat(view()).isEqualTo(before);
        assertThat(database()).isEqualTo(bytes);
    }

    private MockHttpServletRequestBuilder startSelection(String rounds, String... ids) throws Exception {
        // Like setup.js, replace all retained hidden seats when the selection changes.
        return form(read("/"), "/session/setup").param("command", "start").param("totalRounds", rounds)
                .with(request -> {
                    request.setParameter("selected", ids);
                    return request;
                });
    }

    @Test void allPersonActionsPreserveSelectionAndCanBeLookedUpAfterResponseLoss() throws Exception {
        String previous = null;
        for (String command : List.of("register", "rename/4", "deactivate/4")) {
            String action = switch (command) {
                case "register" -> "/players";
                case "rename/4" -> "/players/4/rename";
                default -> "/players/4/deactivate";
            };
            String name = command.equals("register") ? "登録" : "改名後";
            var prior = view();
            clock.now = clock.now.plusSeconds(1);
            var setupForm = read("/");
            var first = view();
            read("/");
            assertThat(view()).isEqualTo(first);
            assertThat(first.operation()).isEqualTo(prior.operation());
            var html = mvc.perform(form(setupForm, "/session/setup").param("command", command)
                    .param("totalRounds", "9").with(r -> {
                        r.setParameter("selected", new String[]{"3", "1", "2"});
                        return r;
                    }).with(csrf())).andExpect(status().isOk()).andReturn().getResponse()
                    .getContentAsString(StandardCharsets.UTF_8);
            var issued = view().inputs().unaccepted().getFirst().inquiryId();
            assertThat(html.contains(issued.toString())).isTrue();
            var request = form(html, action).param("name", name);
            assertThatThrownBy(() -> mvc.perform(request.with(csrf()).requestAttr("loseReply", true)))
                    .isInstanceOf(java.io.IOException.class).hasMessage("response interrupted");
            var before = database();
            var completed = view();
            assertThat(completed.inputs().setup().input()).isEqualTo(new GameSetupInput(List.of(3L, 1L, 2L), 9));
            var url = "/operations/" + issued;
            for (String suffix : List.of("/status", "/recovery")) {
                assertThat(read(url + suffix)).contains("保存成功", "includeInactive=true", "/games");
            }
            if (previous != null) assertThat(read(previous)).contains("操作記録を確認できない", "includeInactive=true");
            previous = url + "/status";
            assertThat(submit(form(html, action).param("name", name))).isEqualTo("/");
            assertThat(view()).isEqualTo(completed);
            var people = guard.withDatabase(db -> new GameService(db).players(false));
            assertThat(people).hasSize(4);
            assertThat(people.getLast().playerId()).isEqualTo(4);
            assertThat(people.getLast().name()).isEqualTo(name);
            assertThat(people.getLast().active()).isEqualTo(!command.equals("deactivate/4"));
            assertThat(read("/?includeInactive=true&listOnly=true").contains(name)).isTrue();
            assertThat(read("/players/4/stats")).contains("未算出");
            assertThat(database()).isEqualTo(before);
        }
        var html = mvc.perform(startSelection("9", "3", "1", "2").with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        var inquiry = view().inputs().unaccepted().getFirst().inquiryId();
        assertThatThrownBy(() -> mvc.perform(form(html, "/games").with(csrf()).requestAttr("loseReply", true)))
                .isInstanceOf(java.io.IOException.class).hasMessage("response interrupted");
        var created = fresh();
        assertThat(created.data().input().playersBySeat()).containsExactly(3L,1L,2L);
        assertThat(read("/operations/" + inquiry + "/status")).contains("保存成功", "/games");
        assertThat(read(previous)).contains("操作記録を確認できない", "includeInactive=true");
        assertThat(submit(form(html, "/games"))).isEqualTo(draft("a"));
        assertThat(fresh()).isEqualTo(created);
        assertThat(guard.withDatabase(db -> new GameService(db).games()).size()).isOne();
    }

    @Test void staleSetupTabsCannotReplaceSelectionOrChangePlayersOrStart() throws Exception {
        for (boolean register : List.of(false, true)) {
            var old = read("/");
            var posted = form(old, "/session/setup").param("command", "register").param("totalRounds", "9")
                    .with(r -> { r.setParameter("selected", new String[]{"3", "1", "2"}); return r; });
            var html = mvc.perform(posted.with(csrf())).andExpect(status().isOk()).andReturn()
                    .getResponse().getContentAsString(StandardCharsets.UTF_8);
            if (register) assertThat(submit(form(html, "/players").param("name", "追加"))).isEqualTo("/");
            var retained = view();
            assertThat(retained.inputs().setup().input()).isEqualTo(new GameSetupInput(List.of(3L, 1L, 2L), 9));
            var before = database();
            for (String command : List.of("register", "rename/1", "start")) {
                mvc.perform(form(old, "/session/setup").param("command", command).param("totalRounds", "3")
                        .with(r -> { r.setParameter("selected", new String[]{"1", "2", "3"}); return r; })
                        .with(csrf())).andExpect(status().isConflict());
                assertThat(view()).isEqualTo(retained);
            }
            assertThat(database()).isEqualTo(before);
        }
    }

    @Test void startPostRejectsEveryInvalidLineupAndLeavesTheDatabaseEmpty() throws Exception {
        guard.withUpdateDatabase(db -> {
            var games = new GameService(db);
            return games.deactivatePlayer(games.registerPlayer("未参加").playerId());
        });
        var before = database();
        for (var rounds : List.of("0", "4", "13", "abc")) {
            mvc.perform(startSelection(rounds, "1", "2", "3").with(csrf())).andExpect(status().isBadRequest());
        }
        for (var selection : List.of(new String[]{"1","2","3","4"}, new String[]{"1","2","2"})) {
            mvc.perform(startSelection("3", selection).with(csrf())).andExpect(status().isBadRequest());
        }
        for (var selection : List.of(new String[]{"1","2"}, new String[]{"1","2","4"}, new String[]{"1","2","99"})) {
            var confirmation = mvc.perform(startSelection("6", selection).with(csrf())).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
            assertThat(view().inputs().setup().input().selectedPlayerIds()).extracting(Object::toString)
                    .containsExactly(selection);
            mvc.perform(form(confirmation, "/games").with(csrf())).andExpect(status().is(selection[selection.length - 1].equals("99") ? 404 : 400));
            assertThat(fresh()).isNull();
            assertThat(database()).isEqualTo(before);
        }
        var alien = new MockHttpSession();
        mvc.perform(startSelection("6", "1", "2", "3").session(alien).with(csrf())).andExpect(status().isConflict());
        mvc.perform(post("/session/start").header("Host", HOST).session(alien).with(csrf())).andExpect(status().isConflict());
        assertThat(fresh()).isNull();
        assertThat(database()).isEqualTo(before);
    }

    @Test void forgedHandAndComplementCannotAdvanceOrReplayAtEitherBoundary() throws Exception {
        startGame(6);
        var before = database();
        var a = draft("selection");
        assertThat(submit(form(read(draft("a")), a).param("cardIds", "1", "2").param("to","b"))).isEqualTo(draft("b"));
        var b = read(draft("b"));
        var invalid = mvc.perform(form(b, a).param("cardIds", "1", "3").param("to", "c").with(csrf()))
                .andReturn().getResponse();
        assertThat(invalid.getStatus()).isEqualTo(400);
        assertThat(fresh().data().input().aCardIds()).containsExactly(1,2);
        assertThat(fresh().data().input().bCardIds()).isEmpty();
        assertThat(submit(form(read(draft("b")), a).param("cardIds", "5","6","7","8").param("to", "c")))
                .isEqualTo(draft("c"));
        var c = read(draft("c"));
        var original = fresh();
        var complement = IntStream.rangeClosed(1,48).filter(i -> i > 2 && (i < 5 || i > 8)).boxed().toList();
        var addition = new java.util.ArrayList<>(complement);
        addition.add(1);
        var variants = List.of(addition, complement.subList(1,42));
        for (var ids : variants) {
            mvc.perform(form(c, draft("confirm-c")).param("confirmed","yes")
                    .param("cCardIds", ids.stream().map(String::valueOf).toArray(String[]::new)).with(csrf()))
                    .andExpect(status().isBadRequest());
            assertThat(fresh()).isEqualTo(original);
        }
        assertThat(submit(form(c, draft("confirm-c")).param("confirmed","yes"))).isEqualTo(draft("confirm"));
        var review = read(draft("confirm"));
        var approved = view();
        for (var ids : variants) {
            mvc.perform(form(review, draft("commit")).param("cCardIds", ids.stream().map(String::valueOf).toArray(String[]::new))
                    .with(csrf())).andExpect(status().isConflict());
        }
        mvc.perform(form(review, draft("commit")).param("aCardIds","1","2").param("bCardIds","1","3")
                .with(csrf())).andExpect(status().isConflict());
        assertThat(view()).isEqualTo(approved);
        assertThat(database()).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void cancelledCorrectionRejectsOldConfirmationAndCommitInBothModes(boolean edit) throws Exception {
        startGame(6);
        saveQ(1);
        assertThat(submit(form(read(SUMMARY), NEXT))).isEqualTo(draft("a"));
        var selection = draft("selection");
        assertThat(submit(form(read(draft("a")), selection).param("to", "b").param("cardIds", "1", "2")))
                .isEqualTo(draft("b"));
        assertThat(submit(form(read(draft("b")), selection).param("to", "c").param("cardIds", "5","6","7","8")))
                .isEqualTo(draft("c"));
        var originalC = read(draft("c"));
        var prefix = "/drafts/" + fresh().id() + "/";
        if (edit) {
            submit(form(originalC, draft("confirm-c")).param("confirmed", "yes"));
            var oldCommit = read(draft("confirm"));
            var oldA = read(draft("a"));
            var owner = caller(session);
            var board = editStart.board(owner, 1, 1, true);
            var id = editStart.start(owner, 1, 1, board.entry(), PLAYERS).draftId();
            prefix = "/drafts/" + id + "/";
            var held = view();
            for (var tab : List.of(session, new MockHttpSession())) {
                mvc.perform(form(oldA, selection).param("to", "b").session(tab).with(csrf()))
                        .andExpect(status().isConflict());
                mvc.perform(form(oldCommit, draft("commit")).session(tab).with(csrf()))
                        .andExpect(status().isConflict());
                mvc.perform(get("/games/1/history").header("Host", HOST).session(tab)).andExpect(status().isOk());
                assertThat(view()).isEqualTo(held);
            }
        }
        var bytes = database();
        var origin = fresh();
        var c = read(prefix + "c");
        var confirm = prefix + "confirm-c";
        assertThat(submit(form(c, confirm).param("confirmed","yes"))).isEqualTo(prefix + "confirm");
        var review = read(prefix + "confirm");
        var a = read(prefix + "a");
        var path = prefix + "selection";
        var before = view();
        mvc.perform(form(a, path).param("to","b").with(r -> { r.removeParameter("cardIds"); return r; })
                .with(csrf())).andExpect(status().isBadRequest());
        assertThat(view()).isEqualTo(before);
        var pending = submit(form(a, path).param("to","b").param("cardIds","1","2","5","6"));
        var dialog = read(pending);
        assertThat(dialog.contains("id=\"impact\"")).isTrue();
        var waiting = view();
        read(prefix + "a");
        mvc.perform(form(c, confirm).param("confirmed","yes").with(csrf())).andExpect(status().isConflict());
        mvc.perform(form(review, prefix + "commit").with(csrf())).andExpect(status().isConflict());
        assertThat(view()).isEqualTo(waiting);
        var next = submit(form(read(prefix + "a"), path).param("to","b").param("cardIds","1","2","5","6"));
        mvc.perform(form(dialog, path).param("to","approve").with(csrf())).andExpect(status().isConflict());
        assertThat(submit(form(read(next), path).param("to","approve"))).isEqualTo(prefix + "b");
        var kept = (edit ? view().inputs().edit() : fresh()).data().input();
        assertThat(kept.bCardIds()).isEqualTo(edit ? q(1,1).capturedCards().get(1).cardIds() : List.of(7,8));
        assertThat(kept.confirmedRevision()).isNull();
        if (edit) assertThat(fresh()).isEqualTo(origin);
        assertThat(database()).isEqualTo(bytes);
    }

    private void verifyReads(UUID inquiry) throws Exception {
        var previous = view();
        var bytes = database();
        for (var path : List.of("/games/1/history", "/games/1/rounds/1", SUMMARY, "/games/2/final",
                "/players/1/stats", "/operations/" + inquiry + "/status", "/operations/" + inquiry + "/recovery",
                "/startup/status", "/games", "/?listOnly=true", "/?listOnly=true&includeInactive=true", "/startup")) {
            for (int i = 0; i < 2; i++) read(path);
            assertThat(view()).as("GET %s", path).isEqualTo(previous);
        }
        assertThat(database()).isEqualTo(bytes);
    }

    private void noFurtherForms(List<String> paths) throws Exception {
        var previous = view();
        assertThat(read("/").contains("action=\"/session/setup\"")).isFalse();
        for (var path : paths) {
            mvc.perform(get(path).header("Host", HOST).session(session)).andExpect(status().isConflict());
        }
        assertThat(view()).isEqualTo(previous);
    }

    @ParameterizedTest @ValueSource(strings = {"busy", "unknown", "publication"})
    void formPreparationAndPureReadsDuringSaveAndStoppedStates(String state) throws Exception {
        startGame(6);
        saveQ(1);
        guard.withUpdateDatabase(db -> {
            var games = new GameService(db);
            games.startGame(3, PLAYERS);
            for (int n = 1; n <= 3; n++) games.saveRound(q(2,n), false);
            return null;
        });
        assertThat(submit(form(read(SUMMARY), NEXT))).isEqualTo(draft("a"));
        reviewQ();
        var paths = List.of(draft("a"), draft("b"), draft("c"), draft("confirm"), draft("substitute"),
                "/games/1/edit-rounds", "/games/1/rounds/1/edit", "/games/1/rounds/1/delete-confirmation");
        var prior = view();
        clock.now = clock.now.plusSeconds(1);
        for (String path : paths) {
            read(path);
            var prepared = view();
            read(path);
            assertThat(view()).isEqualTo(prepared);
            assertThat(prepared.operation()).isEqualTo(prior.operation());
            assertThat(prepared.inputs().fresh()).isEqualTo(prior.inputs().fresh());
        }
        var html = read(draft("confirm"));
        var match = Pattern.compile("name=\"inquiryId\"[^>]*value=\"([a-f0-9-]+)\"").matcher(html);
        assertThat(match.find()).isTrue();
        var inquiry = UUID.fromString(match.group(1));
        var save = form(html, draft("commit"));
        verifyReads(inquiry);
        var blocked = new java.util.ArrayList<>(paths);
        blocked.add(draft("participants"));
        if (state.equals("busy")) {
            fixture.holdBeforeRecord = true;
            try (var executor = Executors.newSingleThreadExecutor()) {
                var first = executor.submit(() -> submit(save));
                try {
                    assertThat(fixture.recording.await(30, TimeUnit.SECONDS)).isTrue();
                    assertThat(view().operation().inProgress()).isTrue();
                    verifyReads(inquiry);
                    noFurtherForms(blocked);
                } finally { fixture.resume.countDown(); }
                assertThat(first.get(30, TimeUnit.SECONDS)).isEqualTo("/games/1/rounds/2");
            }
            return;
        }
        if (state.equals("unknown")) {
            guard.withUpdateDatabase(db -> new SqliteDatabase(db).transaction(true, c -> {
                try (var s = c.createStatement()) {
                    s.execute("CREATE TRIGGER fail AFTER INSERT ON rounds BEGIN SELECT RAISE(ROLLBACK,'fixture'); END");
                }
                return null;
            }));
        } else {
            fixture.afterRecord = () -> {
                if (drafts.drafts().newView() == null) {
                    fixture.afterRecord = () -> {};
                    throw new IllegalStateException("post-release injection");
                }
            };
        }
        mvc.perform(save.with(csrf())).andExpect(status().isConflict());
        assertThat(view().operation().recoveryRequired()).isTrue();
        assertThat(drafts.status(caller(session), inquiry).state()).isEqualTo(state.equals("unknown")
                ? OperationStore.State.UNKNOWN : OperationStore.State.COMMITTED);
        verifyReads(inquiry);
        noFurtherForms(blocked);
    }

    private String prepareReplacement(String last) throws Exception {
        var html = mvc.perform(startSelection("9", "3", "1", last).with(csrf())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html.contains("未保存入力を置き換える") && html.contains("取り消して戻る")).isTrue();
        return html;
    }

    @ParameterizedTest @ValueSource(strings = {"commit", "rollback", "unknown"})
    void startReplacementProtectsConfirmedSecondRoundThroughRecordAndDisplay(String outcome) throws Exception {
        startGame(6);
        saveQ(1);
        assertThat(submit(form(read(SUMMARY), NEXT))).isEqualTo(draft("a"));
        var selection = draft("selection");
        assertThat(submit(form(read(draft("a")), selection).param("cardIds", "1", "2").param("to", "b")))
                .isEqualTo(draft("b"));
        assertThat(submit(form(read(draft("b")), selection).param("cardIds", "5", "6", "7", "8").param("to", "c")))
                .isEqualTo(draft("c"));
        assertThat(submit(form(read(draft("c")), draft("confirm-c")).param("confirmed", "yes")))
                .isEqualTo(draft("confirm"));
        var original = fresh();
        assertThat(original.data().input().confirmedRevision()).isEqualTo(original.revision());
        var saved = guard.withDatabase(db -> new GameService(db).summary(1, null));
        var commit = outcome.equals("commit");
        if (commit) {
            var initial = database();
            prepareReplacement("2");
            read("/");
            assertThat(fresh()).isEqualTo(original);
            var invalid = prepareReplacement("99");
            mvc.perform(form(invalid, "/games").param("approved", "true").with(csrf())).andExpect(status().isNotFound());
            assertThat(fresh()).isEqualTo(original);
            assertThat(database()).isEqualTo(initial);
        } else {
            var fault = outcome.equals("unknown") ? "ROLLBACK" : "ABORT";
            guard.withUpdateDatabase(db -> new SqliteDatabase(db).transaction(true, c -> {
                try (var s = c.createStatement()) {
                    s.execute("CREATE TRIGGER fail BEFORE INSERT ON game_players WHEN NEW.seat_no=3 "
                            + "BEGIN SELECT RAISE(" + fault + ",'fixture'); END");
                }
                return null;
            }));
        }
        var before = database();
        var html = prepareReplacement("2");
        var create = form(html, "/games").param("approved", "true");
        var issued = view().inputs().unaccepted().getFirst().inquiryId();
        assertThat(html.contains(issued.toString())).isTrue();
        if (!commit) {
            boolean uncertain = outcome.equals("unknown");
            mvc.perform(create.with(csrf())).andExpect(status().is(uncertain ? 409 : 503));
            assertThat(fresh()).isEqualTo(original);
            var record = drafts.status(caller(session), issued);
            assertThat(record.state()).isEqualTo(uncertain ? OperationStore.State.UNKNOWN : OperationStore.State.ROLLED_BACK);
            assertThat(view().operation().recoveryRequired()).isEqualTo(uncertain);
            mvc.perform(form(html, "/games").param("approved", "true").with(csrf())).andExpect(status().isConflict());
            if (uncertain) {
                assertThat(read("/").contains("action=\"/session/setup\"")).isFalse();
                mvc.perform(form(html, "/games").param("approved", "true").with(csrf()).with(r -> {
                    r.setParameter("operationToken", UUID.randomUUID().toString());
                    return r;
                })).andExpect(status().isConflict());
            }
            assertThat(fresh()).isEqualTo(original);
            assertThat(database()).isEqualTo(before);
            return;
        }
        fixture.heldAction = Action.START_GAME;
        fixture.holdBeforeRecord = true;
        try (var executor = Executors.newSingleThreadExecutor()) {
            var first = executor.submit(() -> submit(create));
            try {
                assertThat(fixture.recording.await(30, TimeUnit.SECONDS)).isTrue();
                assertThat(drafts.status(caller(session), issued).state()).isEqualTo(OperationStore.State.IN_PROGRESS);
                assertThat(fresh()).isEqualTo(original);
                assertThat(guard.withDatabase(db -> new GameService(db).games()).size()).isEqualTo(2);
                mvc.perform(form(html, "/games").param("approved", "true").with(csrf())).andExpect(status().isConflict());
                mvc.perform(form(html, "/games").param("approved", "true").session(new MockHttpSession())
                        .with(csrf())).andExpect(status().isConflict());
            } finally { fixture.resume.countDown(); }
            assertThat(first.get(30, TimeUnit.SECONDS)).isEqualTo(draft("a"));
        }
        assertThat(drafts.status(caller(session), issued).state()).isEqualTo(OperationStore.State.COMMITTED);
        assertThat(fresh().id()).isNotEqualTo(original.id());
        assertThat(fresh().data().target()).isEqualTo(Target.round(2, 1));
        assertThat(fresh().data().input().playersBySeat()).containsExactly(3L, 1L, 2L);
        var result = fresh();
        var committed = database();
        assertThatThrownBy(() -> mvc.perform(get(draft("a")).header("Host", HOST).session(session)
                .requestAttr("loseReply", true))).isInstanceOf(java.io.IOException.class).hasMessage("response interrupted");
        assertThat(read(draft("a")).contains("第1回戦")).isTrue();
        assertThat(submit(form(html, "/games").param("approved", "true"))).isEqualTo(draft("a"));
        assertThat(fresh()).isEqualTo(result);
        assertThat(database()).isEqualTo(committed);
        var after = guard.withDatabase(db -> new GameService(db).summary(1, null));
        assertThat(after).isEqualTo(saved);
    }

    @Test void anotherTabCannotSwitchBetweenDatabaseCommitAndDraftRelease() throws Exception {
        startGame(3);
        secondGame();
        var commit = reviewQ();
        var tab = read("/games");
        fixture.holdBeforeRecord = true;
        try (var executor = Executors.newSingleThreadExecutor()) {
            var first = executor.submit(() -> submit(commit));
            try {
                assertThat(fixture.recording.await(30, TimeUnit.SECONDS)).isTrue();
                var inProgress = view();
                assertThat(inProgress.operation().inProgress()).isTrue();
                assertThat(read("/games").contains(SWITCH)).isFalse();
                mvc.perform(form(tab, SWITCH).with(csrf())).andExpect(status().isConflict());
                assertThat(view()).isEqualTo(inProgress);
            } finally {
                fixture.resume.countDown();
            }
            assertThat(first.get(30, TimeUnit.SECONDS)).isEqualTo("/games/1/rounds/1");
        }
        mvc.perform(form(tab, SWITCH).with(csrf())).andExpect(status().isConflict());
        assertThat(fresh()).isNull();
    }
}
