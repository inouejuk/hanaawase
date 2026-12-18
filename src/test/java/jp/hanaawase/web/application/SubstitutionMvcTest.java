package jp.hanaawase.web.application;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.GameSnapshot;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.web.WebApplication;
import jp.hanaawase.web.lifecycle.ApplicationLifecycle;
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
import static jp.hanaawase.web.application.UpdateCoordinator.caller;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = {WebApplication.class, RoundCommitMvcTest.Fixture.class, GameResumeMvcTest.Time.class})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class SubstitutionMvcTest {
    private static final String HOST = "127.0.0.1";
    @Autowired MockMvc mvc;
    @Autowired ReadinessGuard guard;
    @Autowired RoundDraftService rounds;
    @Autowired GameSetupService setup;
    @Autowired CardInputService input;
    @Autowired ApplicationLifecycle lifecycle;
    @Autowired DatabaseUpdateTest.MutableClock clock;
    private final MockHttpSession session = new MockHttpSession();
    private final UpdateCoordinator.Caller owner = caller(session);
    private UUID id;
    private String path;
    private String a;

    @BeforeEach void begin() throws Exception {
        mvc.perform(post("/session/start").session(session).header("Host", HOST).with(csrf()))
                .andExpect(status().isSeeOther());
        guard.withUpdateDatabase(db -> new SqliteDatabase(db).transaction(true, c -> {
            GameService.registerPlayer(c, "丁<新>");
            GameService.registerPlayer(c, "戊");
            GameService.deactivatePlayer(c, 5);
            return null;
        }));
        var form = rounds.prepareSetup(owner);
        var selection = new GameSetupInput(List.of(1L, 2L, 3L), 3);
        var start = rounds.prepareSetupCommand(owner, form, selection, Action.START_GAME, form.target());
        setup.execute(owner, new GameSetupService.Request(form.id(), start.form(), start.action(),
                start.value(), selection, "", null, false));
        id = fresh().id();
        path = "/drafts/" + id + "/substitute";
        a = "/drafts/" + id + "/a";
    }

    private DraftView fresh() { return rounds.view(owner).inputs().fresh(); }
    private byte[] database() throws Exception { return guard.withDatabase(db -> Files.readAllBytes(db.path())); }
    private String read(String url) throws Exception {
        return mvc.perform(get(url).session(session).header("Host", HOST)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private SubstitutionService.Board board(int seat) throws Exception {
        var result = mvc.perform(get(path).param("seatNo", "" + seat).session(session).header("Host", HOST))
                .andExpect(status().isOk()).andReturn();
        assertThat(result.getResponse().getHeader("Cache-Control")).contains("no-store");
        var board = (SubstitutionService.Board) result.getModelAndView().getModel().get("board");
        var html = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html.contains("name=\"_csrf\"") && html.contains(board.token().value())
                && html.contains(board.token().inquiryId().toString())).isTrue();
        assertThat(html.contains("data-player=\"5\"") || html.contains("丁<新>")).isFalse();
        return board;
    }

    private MockHttpServletRequestBuilder change(SubstitutionService.Board board, long player, boolean approved) {
        var token = board.token();
        var version = token.form().version();
        return post(path).session(session).header("Host", HOST).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("bootId", version.bootId().toString()).param("generation", "" + version.generation())
                .param("revision", "" + version.revision()).param("gameId", "1").param("roundNo", "1")
                .param("seatNo", "" + board.seatNo()).param("playerId", "" + player).param("approved", "" + approved)
                .param("inquiryId", token.inquiryId().toString()).param("operationToken", token.value());
    }

    private static List<String> hand(int first) {
        return IntStream.range(first, first + 16).mapToObj(Integer::toString).toList();
    }

    private void confirm() throws Exception {
        input.select(owner, rounds.prepareForm(owner, id), "a", "b", hand(1));
        input.select(owner, rounds.prepareForm(owner, id), "b", "c", hand(17));
        var c = input.board(owner, id, "c").confirmation();
        input.confirmC(owner, c.form(), c.value());
    }

    @Test void changeAndReplayPreserveUnrelatedCardsAndReturnToTheSameDraft() throws Exception {
        confirm();
        var before = fresh();
        var b = board(2);
        assertThat(b.needsApproval()).isTrue();
        assertThat(b.candidates()).extracting(SubstitutionService.Candidate::playerId).containsExactly(2L, 4L);
        assertThat(read(path + "?seatNo=2").contains("丁&lt;新&gt;")).isTrue();
        mvc.perform(change(b, 4, false).with(csrf())).andExpect(status().isConflict());
        assertThat(fresh()).isEqualTo(before);
        mvc.perform(change(b, 4, true).with(csrf())).andExpect(status().isSeeOther()).andExpect(redirectedUrl(a));
        var after = fresh();
        assertThat(after.id()).isEqualTo(id);
        assertThat(after.revision()).isEqualTo(before.revision() + 1);
        assertThat(after.data().input()).isEqualTo(new Input(List.of(1L, 4L, 3L),
                before.data().input().aCardIds(), List.of(), null, Stage.A_VALID, null, true));
        assertThat(after.data().baseSnapshot()).isNotEqualTo(before.data().baseSnapshot());
        String current = guard.withDatabase(db -> new SqliteDatabase(db).transaction(false, c -> GameSnapshot.fingerprint(c, 1)));
        assertThat(after.data().baseSnapshot().fingerprint()).isEqualTo(current);
        assertThat(read(a).contains("交代予定。出場は次の回戦の確定時に記録されます。")).isTrue();
        mvc.perform(get("/drafts/" + id + "/confirm").session(session).header("Host", HOST)).andExpect(status().isConflict());
        var url = "/operations/" + b.token().inquiryId() + "/status";
        assertThat(read("/").contains(url)).isTrue();
        var bytes = database();
        var state = rounds.view(owner);
        assertThat(read(url)).contains("保存成功", "交代予定", "/games/1/history", a).doesNotContain(b.token().value());
        mvc.perform(change(b, 4, true).with(csrf())).andExpect(status().isSeeOther()).andExpect(redirectedUrl(a));
        mvc.perform(change(b, 2, true).with(csrf())).andExpect(status().isConflict());
        mvc.perform(change(b, 4, false).with(csrf())).andExpect(status().isConflict());
        assertThat(rounds.view(owner)).isEqualTo(state);
        assertThat(database()).isEqualTo(bytes);
        var next = board(2);
        assertThat(next.candidates()).allMatch(SubstitutionService.Candidate::member);
        assertThat(board(1).candidates()).extracting(SubstitutionService.Candidate::playerId).containsExactly(1L);
        mvc.perform(change(next, 2, false).with(csrf())).andExpect(status().isSeeOther());
        assertThat(fresh().data().input().playersBySeat()).containsExactly(1L, 2L, 3L);
        assertThat(fresh().data().baseSnapshot()).isEqualTo(after.data().baseSnapshot());
        var returned = rounds.view(owner);
        var inquiry = "/operations/" + next.token().inquiryId();
        for (String suffix : List.of("/status", "/recovery")) {
            assertThat(read(inquiry + suffix)).contains("保存成功", "/games/1/history", a)
                    .doesNotContain(next.token().value());
        }
        mvc.perform(change(next, 2, false).with(csrf())).andExpect(status().isSeeOther()).andExpect(redirectedUrl(a));
        assertThat(rounds.view(owner)).isEqualTo(returned);
        assertThat(read(url)).contains("操作記録を確認できない", "includeInactive=true", "/games");
        assertThat(database()).isEqualTo(bytes);
    }

    @Test void cancellationAndSamePlayerKeepPendingInputAndRebindConfirmedRevision() throws Exception {
        confirm();
        var before = fresh();
        var bytes = database();
        var b = board(2);
        clock.now = clock.now.plusSeconds(10);
        mvc.perform(change(b, 2, false).with(csrf())).andExpect(status().isSeeOther());
        assertThat(rounds.view(owner).operation().lastUsedAt()).isEqualTo(clock.now);
        assertThat(fresh().data().input().confirmedRevision()).isEqualTo(fresh().revision());
        assertThat(fresh().data().input().stage()).isEqualTo(Stage.C_CONFIRMED);
        assertThat(read(a).contains("変更なし")).isTrue();
        assertThat(read("/drafts/" + id + "/confirm").contains("commit-round")).isTrue();
        input.select(owner, rounds.prepareForm(owner, id), "a", "substitute", List.of("2", "3", "4"));
        var pending = fresh().data();
        assertThat(pending.input().pendingACardIds()).containsExactly(2, 3, 4);
        var cancel = board(1);
        mvc.perform(post("/operations/" + cancel.token().inquiryId() + "/cancel-unaccepted")
                .session(session).header("Host", HOST).with(csrf())).andExpect(redirectedUrl(a));
        mvc.perform(change(cancel, 4, true).with(csrf())).andExpect(status().isConflict());
        assertThat(fresh().data()).isEqualTo(pending);
        mvc.perform(change(board(1), 1, false).with(csrf())).andExpect(status().isSeeOther());
        assertThat(fresh().data()).isEqualTo(pending);
        assertThat(fresh().data().baseSnapshot()).isEqualTo(before.data().baseSnapshot());
        assertThat(database()).isEqualTo(bytes);
    }

    @Test void staleAndUnauthorizedPostsCannotUseTheFormOrBypassReadiness() throws Exception {
        var b = board(2);
        var before = rounds.view(owner);
        var bytes = database();
        mvc.perform(change(b, 4, false)).andExpect(status().isForbidden());
        mvc.perform(change(b, 4, false).session(new MockHttpSession()).with(csrf())).andExpect(status().isConflict());
        mvc.perform(get(path).session(new MockHttpSession()).header("Host", HOST)).andExpect(status().isNotFound());
        for (var field : List.of("bootId", "generation", "revision", "gameId", "roundNo", "operationToken", "inquiryId")) {
            mvc.perform(change(b, 4, false).with(csrf()).with(req -> {
                req.setParameter(field, switch (field) {
                    case "bootId", "inquiryId" -> UUID.randomUUID().toString();
                    case "operationToken" -> "invalid";
                    default -> Long.toString(Long.parseLong(req.getParameter(field)) + 1);
                });
                return req;
            })).andExpect(result -> assertThat(result.getResponse().getStatus()).as(field).isEqualTo(409));
        }
        mvc.perform(change(b, 4, false).param("playerId", "1").with(csrf())).andExpect(status().isBadRequest());
        mvc.perform(change(b, 4, false).with(csrf()).with(req -> {
            req.setParameter("seatNo", "4");
            return req;
        })).andExpect(status().isBadRequest());
        assertThat(rounds.view(owner)).isEqualTo(before);
        input.select(owner, rounds.prepareForm(owner, id), "a", "substitute", List.of("1"));
        mvc.perform(change(b, 4, false).with(csrf())).andExpect(status().isConflict())
                .andExpect(model().attribute("errorMessage", org.hamcrest.Matchers.containsString("E19")));
        var latest = board(2);
        clock.now = clock.now.plusSeconds(1800);
        mvc.perform(change(latest, 4, false).with(csrf())).andExpect(status().isConflict());
        assertThat(database()).isEqualTo(bytes);
        lifecycle.stopAdmission();
        mvc.perform(change(latest, 4, false)).andExpect(status().isForbidden());
        mvc.perform(change(latest, 4, false).with(csrf())).andExpect(status().isServiceUnavailable());
    }

    @Test void unchangedNavigationPreservesRejectedSequenceAndAnUnstartedHand() throws Exception {
        var blank = fresh().data();
        input.select(owner, rounds.prepareForm(owner, id), "a", "substitute", List.of());
        assertThat(fresh().data()).isEqualTo(blank);
        assertThat(board(1).needsApproval()).isFalse();
        input.select(owner, rounds.prepareForm(owner, id), "a", "b", List.of("1", "1", "99"));
        var rejected = fresh().data();
        assertThat(rejected.input().pendingACardIds()).containsExactly(1, 1, 99);
        assertThat(rejected.input().pendingAError()).contains("E04");
        input.select(owner, rounds.prepareForm(owner, id), "a", "substitute", List.of("1"));
        var current = board(1);
        assertThat(current.needsApproval()).isTrue();
        mvc.perform(change(current, 1, false).with(csrf())).andExpect(status().isSeeOther());
        assertThat(fresh().data()).isEqualTo(rejected);
        mvc.perform(change(board(1), 4, false).with(csrf())).andExpect(status().isConflict());
        assertThat(fresh().data()).isEqualTo(rejected);
    }

    @Test void directSelectionRechecksActivityAndMembershipAfterDisplay() throws Exception {
        var before = fresh().data();
        for (long player : List.of(1L, 3L, 5L, 99L, 4L)) {
            var b = board(2);
            if (player == 4) guard.withUpdateDatabase(db -> new GameService(db).deactivatePlayer(4));
            var bytes = database();
            mvc.perform(change(b, player, false).with(csrf())).andExpect(status().isBadRequest());
            assertThat(rounds.status(owner, b.token().inquiryId()).state()).isEqualTo(OperationStore.State.ROLLED_BACK);
            assertThat(fresh().data()).isEqualTo(before);
            assertThat(database()).isEqualTo(bytes);
        }
    }
}
