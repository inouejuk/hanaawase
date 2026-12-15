package jp.hanaawase.web.application;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.scoring.ScoreModels.PlayerCards;
import jp.hanaawase.scoring.ScoreModels.RoundInput;
import jp.hanaawase.web.WebApplication;
import jp.hanaawase.web.lifecycle.ReadinessGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static jp.hanaawase.web.application.InputModels.*;
import static jp.hanaawase.web.application.OperationStore.State.*;
import static jp.hanaawase.web.application.UpdateCoordinator.caller;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Real S05 submission and inquiry for an S10 edit in the isolated, READY round fixture. */
@SpringBootTest(classes = {WebApplication.class, RoundCommitMvcTest.Fixture.class})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class EditCommitMvcTest {
    private static final String SECOND = "/games/1/rounds/2";
    private static final String HISTORY = "/games/1/history";
    private static final String BACK = HISTORY + "?round=2#round-2";
    private final MockHttpSession session = new MockHttpSession();
    private final UpdateCoordinator.Caller owner = caller(session);
    @Autowired MockMvc mvc;
    @Autowired ReadinessGuard guard;
    @Autowired RoundDraftService drafts;
    @Autowired RoundEditStartService start;
    @Autowired CardInputService input;
    private UUID id;
    private OperationTokens.Issued token;

    @BeforeEach void editSecondRoundOfCompletedGame() throws Exception {
        assertThat(guard.isReady()).isTrue();
        guard.withUpdateDatabase(db -> {
            var games = new GameService(db);
            games.startGame(3, List.of(1L, 2L, 3L));
            games.registerSubstitute(1, 2, games.registerPlayer("代打").playerId());
            var q = IntStream.range(0, 3).mapToObj(i -> new PlayerCards(i + 1,
                    IntStream.rangeClosed(i * 16 + 1, i * 16 + 16).boxed().toList())).toList();
            for (int n = 1; n <= 3; n++) games.saveRound(new RoundInput(1, n, q), false);
            return null;
        });
        mvc.perform(post("/session/start").session(session).header("Host", "127.0.0.1").with(csrf()))
                .andExpect(status().isSeeOther());
        var board = start.board(owner, 1, 2, false);
        id = start.start(owner, 1, 2, board.entry(), List.of(1L, 4L, 3L)).draftId();
        var change = input.select(owner, drafts.prepareForm(owner, id), "a", "b", List.of()).dialogVersion();
        var approval = input.board(owner, id, "a", change.revision(), change.generation()).impact().token();
        input.approve(owner, approval.form(), approval.value());
        input.select(owner, drafts.prepareForm(owner, id), "b", "c",
                IntStream.rangeClosed(1, 48).mapToObj(Integer::toString).toList());
        var confirmation = input.board(owner, id, "c").confirmation();
        input.confirmC(owner, confirmation.form(), confirmation.value());
        token = review();
        assertThat(token.value().equals(confirmation.value())).isFalse();
    }

    private String reviewPath() { return "/drafts/" + id + "/confirm"; }
    private String inquiry() { return "/operations/" + token.inquiryId() + "/status"; }

    private OperationTokens.Issued review() throws Exception {
        var page = mvc.perform(get(reviewPath()).session(session).header("Host", "127.0.0.1"))
                .andExpect(status().isOk()).andReturn();
        var issued = (OperationTokens.Issued) page.getModelAndView().getModel().get("commitToken");
        assertThat(issued.action()).isEqualTo(Action.SAVE_EDIT);
        assertThat(issued.form().id()).isEqualTo(id);
        var html = page.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html.contains("name=\"saveEdit\" value=\"yes\"") && html.contains("第2回戦を更新する")
                && html.contains("value=\"" + issued.value() + "\"")
                && html.contains("/operations/" + issued.inquiryId() + "/status")).isTrue();
        return issued;
    }

    private MockHttpServletRequestBuilder submit() {
        var v = token.form().version();
        return post("/drafts/" + id + "/commit").session(session).header("Host", "127.0.0.1")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).param("bootId", v.bootId().toString())
                .param("generation", Long.toString(v.generation())).param("revision", Long.toString(v.revision()))
                .param("gameId", "1").param("roundNo", "2").param("inquiryId", token.inquiryId().toString())
                .param("operationToken", token.value()).param("saveEdit", "yes");
    }

    private String read(String path) throws Exception {
        return mvc.perform(get(path).session(session).header("Host", "127.0.0.1"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    @Test void csrfOwnershipAndTheEditActionAreAllRequired() throws Exception {
        var before = drafts.view(owner);
        mvc.perform(submit()).andExpect(status().isForbidden());
        mvc.perform(submit().with(csrf().useInvalidToken())).andExpect(status().isForbidden());
        mvc.perform(submit().session(new MockHttpSession()).with(csrf())).andExpect(status().isConflict());
        mvc.perform(submit().with(csrf()).with(r -> { r.removeParameter("saveEdit"); return r; }))
                .andExpect(status().isConflict());
        mvc.perform(submit().with(csrf()).param("saveEdit", "yes")).andExpect(status().isBadRequest());
        mvc.perform(submit().with(csrf()).with(r -> { r.setParameter("saveEdit", "no"); return r; }))
                .andExpect(status().isBadRequest());
        for (String field : List.of("bootId", "generation", "revision", "gameId", "roundNo", "inquiryId", "operationToken")) {
            String forged = switch (field) {
                case "bootId", "inquiryId" -> UUID.randomUUID().toString();
                case "roundNo" -> "1";
                default -> "999";
            };
            mvc.perform(submit().with(csrf()).with(r -> { r.setParameter(field, forged); return r; }))
                    .andExpect(status().isConflict());
        }
        for (String field : List.of("playerBId", "cardIds", "roundScore", "returnUrl"))
            mvc.perform(submit().with(csrf()).param(field, "1")).andExpect(status().isConflict());
        assertThat(read(inquiry())).contains("発行済み・未受付");
        assertThat(read(SECOND)).contains("今回の親　B　乙", "-135点");
        assertThat(drafts.view(owner)).isEqualTo(before);
    }

    @Test void lostReplyAndIdenticalReplayReturnToTheEditedHistoryDetail() throws Exception {
        assertThat(review()).isSameAs(token);
        assertThatThrownBy(() -> mvc.perform(submit().with(csrf()).requestAttr("loseReply", true)))
                .isInstanceOf(IOException.class).hasMessage("response interrupted");
        var saved = drafts.view(owner);
        assertThat(saved.inputs().edit()).isNull();
        var record = drafts.status(owner, token.inquiryId());
        assertThat(record.state()).isEqualTo(COMMITTED);
        assertThat(record.result().destination()).isEqualTo(new ReturnContext(Screen.S10, null, 1L, 2, 0));
        assertThat(read(inquiry())).contains("保存成功", BACK).doesNotContain(SECOND, "retry-round");
        assertThat(input.cancelEdit(owner, token.form())).isEqualTo(record.result().destination());
        assertThat(drafts.lastRoundInquiry(owner)).isEqualTo(token.inquiryId());
        mvc.perform(get(inquiry()).session(new MockHttpSession()).header("Host", "127.0.0.1"))
                .andExpect(status().isOk()).andExpect(model().attribute("statusLabel", "操作記録を確認できない"));
        mvc.perform(submit().with(csrf())).andExpect(status().isSeeOther()).andExpect(redirectedUrl(BACK));
        mvc.perform(submit().with(csrf()).param("discard", "yes")).andExpect(status().isConflict());
        assertThat(drafts.view(owner)).isEqualTo(saved);
        assertThat(read(HISTORY + "?round=2")).contains("第2回戦の詳細", "親　B　代打", "+1116点", "加算対象外");
        assertThat(read(SECOND)).contains("今回の親　B　代打", "+1116点", "470点");
        assertThat(read("/games/1/summary")).contains("-278点", "+846点", "-568点");
        assertThat(read("/games/1/final")).contains("優勝：B", "+846点");
    }

    @Test void aDatabaseChangeCannotBeAcceptedThroughARefreshedForm() throws Exception {
        var previous = drafts.view(owner).inputs().edit();
        execute("UPDATE game_players SET player_name_at_game='別名' WHERE player_id=2");
        mvc.perform(submit().with(csrf())).andExpect(status().isConflict())
                .andExpect(model().attribute("gameRetry", HISTORY));
        assertThat(drafts.status(owner, token.inquiryId()).state()).isEqualTo(ROLLED_BACK);
        assertThat(read(SECOND)).contains("今回の親　B　別名", "-135点");
        mvc.perform(get(reviewPath()).session(session).header("Host", "127.0.0.1")).andExpect(status().isConflict());
        var retained = drafts.view(owner).inputs().edit();
        assertThat(retained.data().baseSnapshot()).isEqualTo(previous.data().baseSnapshot());
        assertThat(retained.data().input().bCardIds()).hasSize(48);
    }

    @Test void missingTargetEndsTheEditAfterRollbackAndNeverRecreatesTheRound() throws Exception {
        guard.withUpdateDatabase(db -> new GameService(db).deleteRound(1, 2, true));
        mvc.perform(submit().with(csrf())).andExpect(status().isConflict())
                .andExpect(model().attribute("editReturn", HISTORY));
        assertThat(drafts.status(owner, token.inquiryId()).state()).isEqualTo(ROLLED_BACK);
        assertThat(drafts.view(owner).inputs().edit()).isNull();
        assertThat(read(inquiry())).contains("失敗確定").doesNotContain("retry-round");
        mvc.perform(submit().with(csrf())).andExpect(status().isConflict());
        mvc.perform(get(SECOND).session(session).header("Host", "127.0.0.1")).andExpect(status().isNotFound());
        assertThat(read(HISTORY)).contains("未登録（欠番）");
    }

    @Test void rollbackRetainsTheEditAndRequiresAFreshToken() throws Exception {
        execute("CREATE TRIGGER fail AFTER INSERT ON round_results BEGIN SELECT RAISE(ABORT,'fixture'); END");
        mvc.perform(submit().with(csrf())).andExpect(status().isServiceUnavailable());
        assertThat(read(inquiry())).contains("失敗確定", "retry-round", reviewPath());
        assertThat(read(SECOND)).contains("今回の親　B　乙", "-135点");
        mvc.perform(submit().with(csrf())).andExpect(status().isConflict());
        execute("DROP TRIGGER fail");
        var previous = token;
        token = review();
        assertThat(token.inquiryId()).isNotEqualTo(previous.inquiryId());
        assertThat(token.value().equals(previous.value())).isFalse();
        mvc.perform(submit().with(csrf())).andExpect(status().isSeeOther()).andExpect(redirectedUrl(BACK));
        assertThat(read(SECOND)).contains("今回の親　B　代打", "+1116点");
    }

    @Test void previousRollbackNeverPointsToANewEditOfTheSameRound() throws Exception {
        execute("CREATE TRIGGER fail AFTER INSERT ON round_results BEGIN SELECT RAISE(ABORT,'fixture'); END");
        mvc.perform(submit().with(csrf())).andExpect(status().isServiceUnavailable());
        input.cancelEdit(owner, drafts.prepareForm(owner, id));
        var entry = start.board(owner, 1, 2, false).entry();
        var replacement = start.start(owner, 1, 2, entry, List.of(1L, 2L, 3L));
        assertThat(replacement.draftId()).isNotEqualTo(id);
        assertThat(read(inquiry())).contains("失敗確定").doesNotContain("retry-round", replacement.draftId().toString());
    }

    private void execute(String sql) throws Exception {
        guard.withUpdateDatabase(db -> new SqliteDatabase(db).transaction(true, c -> {
            try (var statement = c.createStatement()) { return statement.execute(sql); }
        }));
    }
}
