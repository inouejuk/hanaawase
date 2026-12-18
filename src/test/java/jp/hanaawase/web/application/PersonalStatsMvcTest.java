package jp.hanaawase.web.application;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.IntStream;
import jp.hanaawase.io.RoundJsonReader;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.scoring.ScoreModels.PlayerCards;
import jp.hanaawase.scoring.ScoreModels.RoundInput;
import jp.hanaawase.web.WebApplication;
import jp.hanaawase.web.lifecycle.ApplicationLifecycle;
import jp.hanaawase.web.lifecycle.ReadinessGuard;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;

import static jp.hanaawase.web.application.InputModels.*;
import static jp.hanaawase.web.application.UpdateCoordinator.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = {WebApplication.class, RoundCommitMvcTest.Fixture.class})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class PersonalStatsMvcTest {
    private static final String HOST = "127.0.0.1";
    private static final String FIRST = "/players/1/stats";
    private static final List<Long> PLAYERS = List.of(1L, 2L, 3L);
    private static final List<Integer> ALL = IntStream.rangeClosed(1, 48).boxed().toList();
    private final MockHttpSession session = new MockHttpSession();
    @Autowired MockMvc mvc;
    @Autowired ReadinessGuard guard;
    @Autowired ApplicationLifecycle lifecycle;
    @Autowired RoundDraftService drafts;
    @Autowired RoundEditStartService edits;

    private static RoundInput all(int round, long player) {
        return new RoundInput(1, round, PLAYERS.stream()
                .map(id -> new PlayerCards(id, id == player ? ALL : List.of())).toList());
    }

    private String read(String path, MockHttpSession reader) throws Exception {
        var response = mvc.perform(get(path).header("Host", HOST).session(reader))
                .andExpect(status().isOk()).andReturn().getResponse();
        assertThat(response.getHeader("Cache-Control")).contains("no-store");
        return response.getContentAsString(StandardCharsets.UTF_8);
    }

    private String score(String path, int count, String total, String average) throws Exception {
        var html = read(path, session);
        assertThat(html).contains("このPCに保存した記録", "id=\"confirmed-count\">" + count + "回戦<",
                "id=\"total-score\">" + total + "<", "id=\"average\">" + average + "<")
                .doesNotContain("<form", "operationToken", "/rename", "/deactivate", "参加者に選ぶ", "準備中");
        return html;
    }

    private byte[] bytes() throws Exception {
        return guard.withDatabase(db -> Files.readAllBytes(db.path()));
    }

    @Test void editsAndDeletionRefreshTotalsCountsAndRoleHistory() throws Exception {
        guard.withUpdateDatabase(db -> {
            var games = new GameService(db);
            games.startGame(3, PLAYERS);
            return games.saveRound(all(1, 1), false);
        });
        var first = score(FIRST, 1, "+1116点", "1116.0点／回戦");
        assertThat(first).containsSubsequence("id=\"role-counts\"", "表菅原", ">1回<", ">0回<",
                "id=\"role-history\"", "試合1　第1回戦", "甲", "表菅原", "30点", "加算対象外");
        assertThat(read("/", session)).contains("1116.0点／回戦");
        guard.withUpdateDatabase(db -> new GameService(db).saveRound(all(1, 2), true));
        assertThat(score(FIRST, 1, "-558点", "-558.0点／回戦"))
                .contains("第1回戦　-558点", "成立役なし").doesNotContain("表菅原");
        assertThat(read("/", session)).contains("-558.0点／回戦");
        guard.withUpdateDatabase(db -> new GameService(db).deleteRound(1, 1, true));
        assertThat(score(FIRST, 0, "0点", "未算出")).contains("/games/1/history", "担当なし", "成立役なし")
                .doesNotContain("?round=", "表菅原");
        assertThat(read("/", session)).contains("未算出").doesNotContain("1116.0点／回戦", "-558.0点／回戦");
    }

    @Test void roleHistorySharesOnlyTheFixedNameWithinEachGame() throws Exception {
        var longName = "甲".repeat(255);
        guard.withUpdateDatabase(db -> {
            var games = new GameService(db);
            games.renamePlayer(1, longName);
            games.startGame(3, PLAYERS);
            for (int n = 1; n <= 3; n++) games.saveRound(all(n, 1), false);
            games.renamePlayer(1, "別<名>");
            games.startGame(3, PLAYERS);
            return games.saveRound(new RoundInput(2, 1, all(1, 1).capturedCards()), false);
        });
        var before = bytes();
        var html = read(FIRST, session);
        int start = html.indexOf("id=\"role-history\"");
        var history = html.substring(start, html.indexOf("</table>", start));
        assertThat(history).containsOnlyOnce(longName).containsOnlyOnce("別&lt;名&gt;").doesNotContain("別<名>")
                .containsSubsequence("試合2　第1回戦", "rowspan=\"16\"", "別&lt;名&gt;",
                        "試合1　第1回戦", "rowspan=\"48\"", longName, "試合1　第2回戦", "試合1　第3回戦");
        assertThat(history.split("scope=\"rowgroup\"", -1).length - 1).isEqualTo(2);
        assertThat(history.split("data-role=", -1).length - 1).isEqualTo(64);
        assertThat(history.split("加算対象外", -1).length - 1).isEqualTo(20);
        assertThat(bytes()).isEqualTo(before);
    }

    @Test void savedZeroIsDistinctFromNoAppearancesAndNoParticipation() throws Exception {
        guard.withUpdateDatabase(db -> {
            var games = new GameService(db);
            games.startGame(3, PLAYERS);
            games.registerSubstitute(1, 2, games.registerPlayer("未出場").playerId());
            games.deactivatePlayer(games.registerPlayer("未参加").playerId());
            var zero = RoundJsonReader.read(Path.of("samples/rounds/three-way-tie.json"));
            return games.saveRound(new RoundInput(1, 1, IntStream.range(0, 3).mapToObj(i ->
                    new PlayerCards(PLAYERS.get(i), zero.capturedCards().get(i).cardIds())).toList()), false);
        });
        assertThat(score(FIRST, 1, "0点", "0.0点／回戦")).contains("第1回戦　0点").doesNotContain("+0点", "未算出");
        assertThat(score("/players/4/stats", 0, "0点", "未算出")).contains("担当なし", "B　未出場", "進行中")
                .doesNotContain("第1回戦");
        assertThat(score("/players/5/stats?includeInactive=true", 0, "0点", "未算出"))
                .contains("無効化済み", "未参加", "参加した試合はありません", "href=\"/?includeInactive=true\"");
    }

    @Test void inactiveRenamedSubstituteKeepsFixedNameAndOnlyOwnRound() throws Exception {
        guard.withUpdateDatabase(db -> {
            var games = new GameService(db);
            games.startGame(3, PLAYERS);
            games.registerSubstitute(1, 2, games.registerPlayer("乙<旧>").playerId());
            games.saveRound(all(1, 2), false);
            games.saveRound(new RoundInput(1, 2, List.of(new PlayerCards(1, List.of()), new PlayerCards(4, ALL),
                    new PlayerCards(3, List.of()))), false);
            games.saveRound(all(3, 2), false);
            games.renamePlayer(4, "今<乙>");
            return games.deactivatePlayer(4);
        });
        var before = bytes();
        var owner = caller(session);
        var view = drafts.view(owner);
        assertThat(read("/?includeInactive=true", session)).contains("/players/4/stats?includeInactive=true");
        var page = score("/players/4/stats?game=1&round=2", 1, "+1116点", "1116.0点／回戦");
        assertThat(page).contains("今&lt;乙&gt;", "無効化済み", "登録番号 4", "B　乙&lt;旧&gt;", "第2回戦　+1116点",
                        "href=\"/games/1/history?round=2#round-2\">試合履歴へ戻る")
                .containsSubsequence("id=\"role-history\"", "乙&lt;旧&gt;", "五光", "200点", "加算")
                .doesNotContain("乙<旧>", "今<乙>", "第1回戦", "第3回戦");
        assertThat(score("/players/2/stats?game=1&page=final", 2, "+2232点", "1116.0点／回戦"))
                .contains("href=\"/games/1/final\">最終結果へ戻る").doesNotContain("第2回戦");
        assertThat(drafts.view(owner)).isEqualTo(view);
        assertThat(bytes()).isEqualTo(before);
    }

    @Test void readingTheSavedRoundDuringAnEditCannotChangeEitherInputOrTheDatabase() throws Exception {
        guard.withUpdateDatabase(db -> {
            var games = new GameService(db);
            games.startGame(3, PLAYERS);
            return games.saveRound(all(1, 1), false);
        });
        var owner = caller(session);
        drafts.coordinator().start(owner);
        var entry = edits.board(owner, 1, 1, false).entry();
        edits.start(owner, 1, 1, entry, PLAYERS);
        var state = drafts.view(owner);
        var before = bytes();
        assertThat(state.inputs().edit()).isNotNull();
        assertThat(score(FIRST, 1, "+1116点", "1116.0点／回戦")).contains("修正を完了");
        assertThat(read(FIRST, new MockHttpSession())).contains("読取り専用", "+1116点");
        assertThat(drafts.view(owner)).isEqualTo(state);
        assertThat(bytes()).isEqualTo(before);
    }

    @Test void readingDuringRecoveryNeverResolvesOrRetriesTheUpdate() throws Exception {
        var owner = caller(session);
        drafts.coordinator().start(owner);
        var form = drafts.prepareAction(owner, Action.NEXT_ROUND, Target.round(1, 1));
        assertThatThrownBy(() -> drafts.submit(owner, form, Action.NEXT_ROUND, null, new byte[0], cmd -> {
            cmd.update().requireRecovery();
            return new Completion<>(CompletionKind.SUCCESS, null);
        })).isInstanceOf(UpdateRejectedException.class);
        var stopped = drafts.view(owner);
        assertThat(stopped.operation().recoveryRequired()).isTrue();
        assertThat(score(FIRST, 0, "0点", "未算出")).contains("更新を停止", "再送せず", "再起動");
        assertThat(drafts.view(owner)).isEqualTo(stopped);
    }

    @Test void wrongSavedRoleNeverDisplaysAValidScoreAndReadinessAndCsrfStillApply() throws Exception {
        for (var id : List.of("-1", "0", "01", "x", "9223372036854775808"))
            mvc.perform(get("/players/{id}/stats", id).header("Host", HOST)).andExpect(status().isBadRequest());
        for (var query : List.of("round=1", "game=0", "game=1&page=outside", "game=1&round=13"))
            mvc.perform(get(FIRST + "?" + query).header("Host", HOST)).andExpect(status().isBadRequest());
        mvc.perform(get("/players/99/stats").header("Host", HOST)).andExpect(status().isNotFound());
        mvc.perform(post(FIRST).header("Host", HOST)).andExpect(status().isForbidden());
        mvc.perform(post(FIRST).header("Host", HOST).with(csrf())).andExpect(status().isServiceUnavailable());
        guard.withUpdateDatabase(db -> {
            var games = new GameService(db);
            games.startGame(3, PLAYERS);
            games.saveRound(all(1, 1), false);
            return new SqliteDatabase(db).transaction(true, c -> {
                try (var sql = c.createStatement()) {
                    assertThat(sql.executeUpdate("UPDATE round_yaku_results SET is_applied=1 WHERE yaku_code='OMOTE_SUGAWARA'"))
                            .isEqualTo(1);
                }
                return null;
            });
        });
        var before = bytes();
        var error = mvc.perform(get(FIRST).header("Host", HOST)).andExpect(status().isServiceUnavailable())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(error).contains("href=\"" + FIRST + "\"", "個人成績を再表示する")
                .doesNotContain("id=\"personal-score\"", "未算出", "SQLException", "round_yaku_results");
        assertThat(bytes()).isEqualTo(before);
        lifecycle.stopAdmission();
        mvc.perform(get(FIRST).header("Host", HOST)).andExpect(redirectedUrl("/startup"));
    }
}
