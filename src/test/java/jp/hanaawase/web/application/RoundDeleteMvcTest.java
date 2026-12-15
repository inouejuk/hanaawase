package jp.hanaawase.web.application;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.scoring.ScoreModels.PlayerCards;
import jp.hanaawase.scoring.ScoreModels.RoundInput;
import jp.hanaawase.web.WebApplication;
import jp.hanaawase.web.controller.GameResultsController;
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

@SpringBootTest(classes = {WebApplication.class, RoundCommitMvcTest.Fixture.class})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class RoundDeleteMvcTest {
    private static final String HOST = "127.0.0.1";
    private static final String HISTORY = "/games/1/history";
    private static final String DETAIL = HISTORY + "?round=1";
    private static final String DELETE = "/games/1/rounds/1/delete";
    private static final String CONFIRM = DELETE + "-confirmation";
    private static final List<Long> PLAYERS = List.of(1L, 2L, 3L);
    private static final List<Integer> ALL = IntStream.rangeClosed(1, 48).boxed().toList();
    private final MockHttpSession session = new MockHttpSession();
    private final UpdateCoordinator.Caller owner = caller(session);
    @Autowired MockMvc mvc;
    @Autowired ReadinessGuard guard;
    @Autowired RoundDraftService drafts;
    @Autowired RoundEditStartService edits;
    @Autowired CardInputService input;

    @BeforeEach void ready() throws Exception {
        guard.withUpdateDatabase(db -> {
            var games = new GameService(db);
            games.startGame(3, PLAYERS);
            games.registerSubstitute(1, 2, games.registerPlayer("代打").playerId());
            return games.saveRound(round(1), false);
        });
        mvc.perform(post("/session/start").header("Host", HOST).session(session).with(csrf()))
                .andExpect(status().isSeeOther());
    }

    private static RoundInput round(int number) {
        return new RoundInput(1, number, List.of(new PlayerCards(1, ALL),
                new PlayerCards(2, List.of()), new PlayerCards(3, List.of())));
    }

    private byte[] database() throws Exception { return guard.withDatabase(db -> Files.readAllBytes(db.path())); }

    private String read(String path) throws Exception {
        return mvc.perform(get(path).header("Host", HOST).session(session)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private RoundDeleteService.Review review() throws Exception {
        var page = mvc.perform(get(CONFIRM).header("Host", HOST).session(session))
                .andExpect(status().isOk()).andReturn();
        var review = (RoundDeleteService.Review) page.getModelAndView().getModel().get("review");
        assertThat(review.token().action()).isEqualTo(Action.DELETE_ROUND);
        assertThat(review.token().form()).isEqualTo(review.form());
        assertThat(review.form().target()).isEqualTo(Target.round(1, 1));
        var html = page.getResponse().getContentAsString(StandardCharsets.UTF_8);
        // Keep the operation and CSRF values out of assertion diagnostics.
        assertThat(html.contains("復元はできません") && html.contains("第1回戦")
                && html.contains("action=\"" + DELETE + "\"") && html.contains("name=\"_csrf\"")
                && html.contains("value=\"" + review.token().value() + "\"")
                && html.contains("value=\"" + review.token().inquiryId() + "\"")).isTrue();
        return review;
    }

    private MockHttpServletRequestBuilder submit(RoundDeleteService.Review review) {
        return submit(review, DELETE);
    }

    private MockHttpServletRequestBuilder submit(RoundDeleteService.Review review, String path) {
        var version = review.form().version();
        return post(path).session(session).header("Host", HOST).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("formId", review.form().id().toString()).param("bootId", version.bootId().toString())
                .param("generation", "" + version.generation()).param("revision", "" + version.revision())
                .param("operationToken", review.token().value()).param("inquiryId", review.token().inquiryId().toString())
                .param("confirmed", "yes");
    }

    @Test void viewingAndCancellingTheConfirmationNeverDeleteAnything() throws Exception {
        var before = database();
        var operation = drafts.view(owner).operation();
        assertThat(read(HISTORY)).doesNotContain(CONFIRM);
        assertThat(read(DETAIL)).contains("id=\"delete-round\"", CONFIRM);
        mvc.perform(get(DELETE).header("Host", HOST).session(session)).andExpect(status().isMethodNotAllowed());
        mvc.perform(get("/games/1/rounds/2/delete-confirmation").header("Host", HOST).session(session))
                .andExpect(status().isNotFound());
        var shown = review();
        assertThat(shown.discard()).isNull();
        assertThat(read(DETAIL)).contains("+1116点");
        assertThat(review().token()).isSameAs(shown.token());
        var inquiry = "/operations/" + shown.token().inquiryId();
        assertThat(read(inquiry + "/status").contains("発行済み・未受付")).isTrue();
        assertThat(drafts.view(owner).operation()).isEqualTo(operation);
        mvc.perform(post(inquiry + "/cancel-unaccepted").header("Host", HOST).session(session).with(csrf()))
                .andExpect(status().isSeeOther());
        mvc.perform(submit(shown).with(csrf())).andExpect(status().isConflict());
        assertThat(review().token().inquiryId()).isNotEqualTo(shown.token().inquiryId());
        assertThat(database()).isEqualTo(before);
    }

    @Test void confirmationOwnerCsrfAndTheExactRequestAreRequired() throws Exception {
        var shown = review();
        var before = drafts.view(owner);
        var bytes = database();
        var stranger = new MockHttpSession();
        var html = mvc.perform(get(DETAIL).header("Host", HOST).session(stranger)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("読取り専用").doesNotContain(CONFIRM);
        mvc.perform(get(CONFIRM).header("Host", HOST).session(stranger)).andExpect(status().isConflict());
        mvc.perform(submit(shown)).andExpect(status().isForbidden());
        mvc.perform(submit(shown).with(csrf().useInvalidToken())).andExpect(status().isForbidden());
        mvc.perform(submit(shown).session(stranger).with(csrf())).andExpect(status().isConflict());
        mvc.perform(submit(shown).with(csrf()).with(r -> { r.removeParameter("confirmed"); return r; }))
                .andExpect(status().isBadRequest());
        mvc.perform(submit(shown).with(csrf()).with(r -> { r.setParameter("confirmed", "no"); return r; }))
                .andExpect(status().isBadRequest());
        mvc.perform(submit(shown).with(csrf()).param("confirmed", "yes")).andExpect(status().isBadRequest());
        mvc.perform(submit(shown).with(csrf()).param("roundNo", "2")).andExpect(status().isBadRequest());
        for (String field : List.of("formId", "bootId", "generation", "revision", "operationToken", "inquiryId")) {
            String forged = switch (field) {
                case "generation", "revision" -> "999";
                default -> UUID.randomUUID().toString();
            };
            mvc.perform(submit(shown).with(csrf()).with(r -> { r.setParameter(field, forged); return r; }))
                    .andExpect(status().isConflict());
        }
        assertThat(drafts.status(owner, shown.token().inquiryId()).state()).isEqualTo(UNACCEPTED);
        assertThat(drafts.view(owner)).isEqualTo(before);
        assertThat(database()).isEqualTo(bytes);
    }

    @Test void aChangedGameAndAnActiveEditBothBlockDeletion() throws Exception {
        var stale = review();
        guard.withUpdateDatabase(db -> new GameService(db).saveRound(round(2), false));
        var bytes = database();
        mvc.perform(submit(stale).with(csrf())).andExpect(status().isConflict());
        var current = review();
        mvc.perform(submit(current, "/games/1/rounds/2/delete").with(csrf())).andExpect(status().isConflict());
        assertThat(drafts.status(owner, current.token().inquiryId()).state()).isEqualTo(UNACCEPTED);
        var entry = edits.board(owner, 1, 1, false).entry();
        var edit = edits.start(owner, 1, 1, entry, PLAYERS);
        assertThat(read(DETAIL)).doesNotContain(CONFIRM);
        mvc.perform(get(CONFIRM).header("Host", HOST).session(session)).andExpect(status().isConflict());
        mvc.perform(submit(current).with(csrf())).andExpect(status().isConflict());
        assertThat(drafts.view(owner).inputs().edit().id()).isEqualTo(edit.draftId());
        assertThat(database()).isEqualTo(bytes);
    }

    @Test void thePostMustCarryTheDisplayedDiscardApprovalWhenTheInputNumberChanges() throws Exception {
        var seed = guard.withDatabase(db -> new SqliteDatabase(db).transaction(false,
                c -> GameResumeService.prepare(c, 1, 2, Screen.S07, true)));
        var next = drafts.prepareAction(owner, Action.NEXT_ROUND, seed.target());
        var id = drafts.submit(owner, next, Action.NEXT_ROUND, null, new byte[0], cmd ->
                new UpdateCoordinator.Completion<>(UpdateCoordinator.CompletionKind.SUCCESS,
                        drafts.drafts().createNew(cmd.update(), () -> seed))).value();
        input.select(owner, drafts.prepareForm(owner, id), "a", "history", List.of("1", "2", "3"));
        var bytes = database();
        var shown = review();
        var before = drafts.view(owner);
        assertThat(before.inputs().fresh().data().input().pendingACardIds()).containsExactly(1, 2, 3);
        var approval = shown.discard().approval();
        var html = read(CONFIRM);
        assertThat(html.contains("第2回戦") && html.contains("name=\"discard\"")
                && html.contains("value=\"" + approval + "\"")).isTrue();
        mvc.perform(submit(shown).with(csrf())).andExpect(status().isConflict());
        var forged = (approval.startsWith("0") ? "1" : "0") + approval.substring(1);
        mvc.perform(submit(shown).with(csrf()).param("discard", forged)).andExpect(status().isConflict());
        assertThat(drafts.view(owner)).isEqualTo(before);
        assertThat(database()).isEqualTo(bytes);
        mvc.perform(submit(shown).with(csrf()).param("discard", approval))
                .andExpect(status().isSeeOther()).andExpect(redirectedUrl(HISTORY));
        assertThat(drafts.view(owner).inputs().fresh()).isNull();
        mvc.perform(get("/drafts/" + id + "/a").header("Host", HOST).session(session))
                .andExpect(status().isNotFound());
    }

    @Test void lostReplyAfterDeletingTheOnlyRoundAllowsInquiryAndExplicitRestart() throws Exception {
        var shown = review();
        var id = shown.token().inquiryId();
        assertThatThrownBy(() -> mvc.perform(submit(shown).with(csrf()).requestAttr("loseReply", true)))
                .isInstanceOf(IOException.class).hasMessage("response interrupted");
        var saved = drafts.view(owner);
        var bytes = database();
        var record = drafts.status(owner, id);
        assertThat(record.state()).isEqualTo(COMMITTED);
        assertThat(record.action()).isEqualTo(Action.DELETE_ROUND);
        assertThat(record.result().destination().screen()).isEqualTo(Screen.S10);
        var path = "/operations/" + id + "/status";
        assertThat(read(path)).contains("削除", HISTORY).doesNotContain("retry-round", "cancel-unaccepted");
        mvc.perform(get(path).header("Host", HOST).session(new MockHttpSession())).andExpect(status().isOk())
                .andExpect(model().attribute("statusLabel", "操作記録を確認できない"));
        mvc.perform(submit(shown).with(csrf())).andExpect(status().isSeeOther()).andExpect(redirectedUrl(HISTORY));
        mvc.perform(submit(shown).with(csrf()).param("discard", "yes")).andExpect(status().isConflict());
        assertThat(read(HISTORY)).contains("保存済み回戦がありません", "未確定", "第1回戦", "親 A")
                .doesNotContain(CONFIRM, "+1116点");
        mvc.perform(get("/games/1/rounds/1").header("Host", HOST).session(session)).andExpect(status().isNotFound());
        assertThat(drafts.view(owner)).isEqualTo(saved);
        assertThat(saved.inputs().fresh()).isNull();
        var list = mvc.perform(get("/games").header("Host", HOST).session(session)).andExpect(status().isOk())
                .andReturn().getModelAndView().getModel();
        var row = (GameResultsController.Row) ((List<?>) list.get("games")).getFirst();
        var form = row.form();
        var v = form.version();
        var response = mvc.perform(post("/games/1/resume").header("Host", HOST).session(session).with(csrf())
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).param("formId", form.id().toString())
                .param("roundNo", "1").param("bootId", v.bootId().toString())
                .param("generation", "" + v.generation()).param("revision", "" + v.revision()))
                .andExpect(status().isSeeOther()).andReturn();
        var fresh = drafts.view(owner).inputs().fresh();
        assertThat(response.getResponse().getRedirectedUrl()).isEqualTo("/drafts/" + fresh.id() + "/participants");
        assertThat(fresh.data().input().playersBySeat()).containsExactly(1L, 0L, 3L);
        assertThat(fresh.data().input().participantsConfirmed()).isFalse();
        assertThat(fresh.data().input().aCardIds()).isEmpty();
        assertThat(fresh.data().input().bCardIds()).isEmpty();
        assertThat(database()).isEqualTo(bytes);
    }
}
