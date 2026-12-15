package jp.hanaawase.web.application;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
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
import static jp.hanaawase.web.application.UpdateCoordinator.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = {WebApplication.class, RoundCommitMvcTest.Fixture.class})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class RoundEditStartMvcTest {
    private static final String HOST = "127.0.0.1";
    private static final String EDIT = "/games/1/rounds/1/edit";
    private static final List<Integer> ALL = IntStream.rangeClosed(1, 48).boxed().toList();
    private final MockHttpSession session = new MockHttpSession();
    private final Caller owner = caller(session);
    @Autowired MockMvc mvc;
    @Autowired ReadinessGuard guard;
    @Autowired RoundDraftService rounds;
    @Autowired CardInputService input;
    @Autowired RoundEditStartService edits;
    @Autowired EditCommitService commits;

    @BeforeEach void ready() throws Exception {
        guard.withUpdateDatabase(db -> {
            var games = new GameService(db);
            games.startGame(3, List.of(1L, 2L, 3L));
            games.registerSubstitute(1, 2, games.registerPlayer("丁<旧>").playerId());
            games.saveRound(round(1, 16), false);
            return null;
        });
        rounds.coordinator().start(owner);
    }

    private static RoundInput round(int number, int count) {
        return new RoundInput(1, number, List.of(new PlayerCards(1, ALL.subList(0, count)),
                new PlayerCards(2, ALL.subList(count, 32)), new PlayerCards(3, ALL.subList(32, 48))));
    }

    private byte[] database() throws Exception {
        return guard.withDatabase(db -> Files.readAllBytes(db.path()));
    }

    private FormStore.Form review(boolean fromInput) throws Exception {
        var before = rounds.view(owner);
        var response = mvc.perform(get(EDIT + (fromInput ? "?from=input" : "")).session(session).header("Host", HOST))
                .andExpect(status().isOk()).andReturn();
        var html = response.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html.contains("name=\"_csrf\"") && html.contains("丁&lt;旧&gt;") && !html.contains("丁<旧>")).isTrue();
        assertThat(html.split("class=\"captured-card\"").length - 1).isEqualTo(48);
        var board = (RoundEditStartService.Board) response.getModelAndView().getModel().get("board");
        assertThat(board.back().screen()).isEqualTo(fromInput ? Screen.S02 : Screen.S10);
        assertThat(board.round().results().get(1).playerId()).isEqualTo(2L);
        assertThat(board.options(2)).extracting(p -> p.playerId()).containsExactlyInAnyOrder(2L, 4L);
        assertThat(rounds.view(owner)).isEqualTo(before);
        return board.entry();
    }

    private MockHttpServletRequestBuilder start(FormStore.Form entry, long b) {
        return post(EDIT).session(session).header("Host", HOST).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("formId", entry.id().toString()).param("bootId", entry.version().bootId().toString())
                .param("generation", "" + entry.version().generation()).param("revision", "" + entry.version().revision())
                .param("playerAId", "1").param("playerBId", "" + b).param("playerCId", "3");
    }

    @Test void selectedHistoryChecksContextOwnerCsrfAndMembershipIncludingInactiveNonParticipant() throws Exception {
        guard.withUpdateDatabase(db -> {
            var games = new GameService(db);
            games.saveRound(round(2, 16), false);
            games.saveRound(round(3, 16), false);
            games.deactivatePlayer(4);
            return null;
        });
        var bytes = database();
        var form = review(false);
        mvc.perform(start(form, 4)).andExpect(status().isForbidden());
        mvc.perform(start(form, 4).session(new MockHttpSession()).with(csrf())).andExpect(status().isConflict());
        mvc.perform(start(form, 4).param("playerBId", "2").with(csrf())).andExpect(status().isBadRequest());
        mvc.perform(start(form, 4).param("from", "input").with(csrf())).andExpect(status().isBadRequest());
        for (long b : List.of(1L, 0L, 99L)) {
            mvc.perform(start(review(false), b).with(csrf())).andExpect(status().isBadRequest());
            assertThat(rounds.view(owner).inputs().edit()).isNull();
        }
        mvc.perform(start(form, 4).with(csrf())).andExpect(status().isConflict());
        mvc.perform(start(review(false), 4).with(csrf())).andExpect(status().isSeeOther());
        var slots = rounds.view(owner).inputs();
        assertThat(slots.fresh()).isNull();
        var edit = slots.edit();
        assertThat(edit.origin()).isNull();
        assertThat(edit.data().returnContext()).isEqualTo(new ReturnContext(Screen.S10, null, 1L, 1, 0));
        assertThat(edit.data().input()).isEqualTo(new Input(List.of(1L, 4L, 3L), ALL.subList(0, 16),
                ALL.subList(16, 32), null, Stage.B_VALID, null, true));
        assertThat(input.board(owner, edit.id(), "c").selected()).isEqualTo(ALL.subList(32, 48));
        mvc.perform(get(EDIT).session(session).header("Host", HOST)).andExpect(status().isConflict());
        mvc.perform(get("/games/1/history").session(session).header("Host", HOST)).andExpect(status().isOk());
        assertThat(database()).isEqualTo(bytes);
    }

    @Test void s02KeepsOddPendingInputAndRejectsAnotherTabOrNestedAction() throws Exception {
        var seed = guard.withDatabase(db -> new SqliteDatabase(db).transaction(false,
                c -> GameResumeService.prepare(c, 1, 2, Screen.S07, true)));
        var next = rounds.prepareAction(owner, Action.NEXT_ROUND, seed.target());
        var id = rounds.submit(owner, next, Action.NEXT_ROUND, null, new byte[0], command ->
                new Completion<>(CompletionKind.SUCCESS, rounds.drafts().createNew(command.update(), () -> seed))).value();
        var bytes = database();
        var version = rounds.prepareForm(owner, id).version();
        mvc.perform(post("/drafts/" + id + "/selection").session(session).header("Host", HOST)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).with(csrf())
                .param("bootId", version.bootId().toString()).param("generation", "" + version.generation())
                .param("revision", "" + version.revision()).param("gameId", "1").param("roundNo", "2")
                .param("from", "a").param("to", "edit-rounds").param("cardIds", "present", "5", "6", "7"))
                .andExpect(status().isSeeOther()).andExpect(redirectedUrl("/games/1/edit-rounds"));
        var before = rounds.view(owner);
        var fresh = before.inputs().fresh();
        assertThat(fresh.data().input().pendingACardIds()).containsExactly(5, 6, 7);
        mvc.perform(get("/games/1/edit-rounds").session(session).header("Host", HOST))
                .andExpect(status().isOk()).andExpect(model().attribute("back", "/drafts/" + id + "/a"));
        var otherTab = review(false);
        var selected = review(true);
        mvc.perform(start(otherTab, 4).with(csrf())).andExpect(status().isConflict());
        assertThat(rounds.view(owner)).isEqualTo(before);
        mvc.perform(start(selected, 4).with(csrf())).andExpect(status().isSeeOther());
        var edit = rounds.view(owner).inputs().edit();
        assertThat(edit.origin()).isEqualTo(new Origin(new DraftRef(id, fresh.revision()), seed.baseSnapshot()));
        assertThat(edit.data().returnContext()).isEqualTo(new ReturnContext(Screen.S02, id, 1L, 1, 0));
        mvc.perform(start(selected, 4).with(csrf())).andExpect(status().isConflict());
        mvc.perform(get("/games/1/edit-rounds").session(session).header("Host", HOST)).andExpect(status().isConflict());
        assertThatThrownBy(() -> input.select(owner, rounds.prepareForm(owner, id), "a", "b", List.of()))
                .isInstanceOf(UpdateRejectedException.class);
        assertThat(input.cancelEdit(owner, rounds.prepareForm(owner, edit.id()))).isEqualTo(edit.data().returnContext());
        assertThat(rounds.view(owner).inputs().fresh()).isEqualTo(fresh);
        assertThat(rounds.view(owner).inputs().edit()).isNull();
        assertThat(database()).isEqualTo(bytes);
    }

    @Test void approvedDiscardReturnsToTheCorrectGameForExplicitReconfirmation() throws Exception {
        // A replacement alone never changes the next round. Simulate an inconsistent target
        // with a current base so that only the D04 branch (not a stale DB) applies.
        var next = guard.withDatabase(db -> new SqliteDatabase(db).transaction(false,
                c -> GameResumeService.prepare(c, 1, 2, Screen.S07, true)));
        var invalid = new DraftSeed(1, 3, 3, next.input(), next.baseSnapshot(), next.returnContext());
        var create = rounds.prepareAction(owner, Action.NEXT_ROUND, invalid.target());
        rounds.submit(owner, create, Action.NEXT_ROUND, null, new byte[0], cmd ->
                new Completion<>(CompletionKind.SUCCESS, rounds.drafts().createNew(cmd.update(), () -> invalid)));
        var original = rounds.view(owner).inputs().fresh();
        var id = edits.start(owner, 1, 1, review(true), List.of(1L, 4L, 3L)).draftId();
        var c = input.board(owner, id, "c").confirmation();
        input.confirmC(owner, c.form(), c.value());
        var root = "/drafts/" + id;
        var review = mvc.perform(get(root + "/confirm").session(session).header("Host", HOST))
                .andExpect(status().isOk()).andReturn();
        var model = review.getModelAndView().getModel();
        var token = (OperationTokens.Issued) model.get("commitToken");
        var discard = (EditCommitService.Discard) model.get("discard");
        assertThat(discard.previousRound()).isEqualTo(3);
        assertThat(discard.nextRound()).isEqualTo(2);
        var html = review.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html.contains("name=\"discard\"") && html.contains(discard.approval())
                && html.contains("同意せず修正へ戻る")).isTrue();
        mvc.perform(get(root + "/a").session(session).header("Host", HOST)).andExpect(status().isOk());
        assertThat(rounds.view(owner).inputs().fresh()).isEqualTo(original);
        var version = token.form().version();
        mvc.perform(post(root + "/commit").session(session).header("Host", HOST).with(csrf())
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("bootId", version.bootId().toString()).param("generation", "" + version.generation())
                .param("revision", "" + version.revision()).param("gameId", "1").param("roundNo", "1")
                .param("saveEdit", "yes").param("operationToken", token.value())
                .param("inquiryId", token.inquiryId().toString()).param("discard", discard.approval()))
                .andExpect(status().isSeeOther()).andExpect(redirectedUrl("/games?history=1#game-1"));
        assertThat(rounds.view(owner).inputs().fresh()).isNull();
        assertThat(rounds.view(owner).inputs().edit()).isNull();
        var list = mvc.perform(get("/games?history=1").session(session).header("Host", HOST))
                .andExpect(status().isOk()).andReturn();
        var games = list.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(games.contains("第1回戦を更新") && games.contains("/games/1/resume")).isTrue();
        assertThat(rounds.view(owner).inputs().fresh()).isNull();
        var rows = (List<?>) list.getModelAndView().getModel().get("games");
        var resume = ((jp.hanaawase.web.controller.GameResultsController.Row) rows.getFirst()).form();
        mvc.perform(post("/games/1/resume").session(session).header("Host", HOST).with(csrf())
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("formId", resume.id().toString()).param("bootId", resume.version().bootId().toString())
                .param("generation", "" + resume.version().generation()).param("revision", "" + resume.version().revision())
                .param("roundNo", "2")).andExpect(status().isSeeOther())
                .andExpect(redirectedUrlPattern("/drafts/*/participants"));
        var replacement = rounds.view(owner).inputs().fresh();
        assertThat(replacement.id()).isNotEqualTo(original.id());
        assertThat(replacement.data().roundNo()).isEqualTo(2);
        assertThat(replacement.data().input().participantsConfirmed()).isFalse();
        assertThat(replacement.data().input().playersBySeat()).containsExactly(1L, 4L, 3L);
        assertThat(replacement.data().input().aCardIds()).isEmpty();
        assertThat(replacement.data().input().bCardIds()).isEmpty();
    }

    @Test void inquiryAndReplayDoNotSendTheOwnerBackToAReleasedDraft() throws Exception {
        var seed = guard.withDatabase(db -> new SqliteDatabase(db).transaction(false,
                c -> GameResumeService.prepare(c, 1, 2, Screen.S07, true)));
        var create = rounds.prepareAction(owner, Action.NEXT_ROUND, seed.target());
        var origin = rounds.submit(owner, create, Action.NEXT_ROUND, null, new byte[0], cmd ->
                new Completion<>(CompletionKind.SUCCESS, rounds.drafts().createNew(cmd.update(), () -> seed))).value();
        var id = edits.start(owner, 1, 1, review(true), List.of(1L, 4L, 3L)).draftId();
        var c = input.board(owner, id, "c").confirmation();
        input.confirmC(owner, c.form(), c.value());
        var token = guard.withUpdateDatabase(db -> commits.issue(owner, db, rounds.prepareForm(owner, id))).token();
        guard.withUpdateDatabase(db -> commits.commit(owner, db, token.form(), token.value(), token.inquiryId(), null));
        String inquiry = "/operations/" + token.inquiryId() + "/status";
        mvc.perform(get(inquiry).session(session).header("Host", HOST)).andExpect(status().isOk())
                .andExpect(model().attribute("editReturn", "/drafts/" + origin + "/a"));
        var old = rounds.prepareForm(owner, origin);
        rounds.submit(owner, old, Action.DISCARD_NEW, null, new byte[0], cmd ->
                new Completion<>(CompletionKind.SUCCESS, rounds.drafts().discardNew(cmd.update(), origin, true)));
        var before = rounds.view(owner);
        mvc.perform(get(inquiry).session(session).header("Host", HOST)).andExpect(status().isOk())
                .andExpect(model().attribute("editReturn", "/games/1/history?round=1#round-1"));
        var v = token.form().version();
        mvc.perform(post("/drafts/" + id + "/commit").session(session).header("Host", HOST).with(csrf())
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("bootId", v.bootId().toString()).param("generation", "" + v.generation())
                .param("revision", "" + v.revision()).param("gameId", "1").param("roundNo", "1")
                .param("saveEdit", "yes").param("operationToken", token.value())
                .param("inquiryId", token.inquiryId().toString()))
                .andExpect(status().isSeeOther()).andExpect(redirectedUrl("/games/1/history?round=1#round-1"));
        assertThat(rounds.view(owner)).isEqualTo(before);
    }

    @Test void changedWholeGameIsRejectedAndLegacyHandsMustBeCorrectedBeforeConfirmation() throws Exception {
        mvc.perform(get("/games/1/rounds/2/edit").session(session).header("Host", HOST)).andExpect(status().isNotFound());
        var stale = review(false);
        guard.withUpdateDatabase(db -> new GameService(db).saveRound(round(2, 16), false));
        mvc.perform(start(stale, 4).with(csrf())).andExpect(status().isConflict());
        assertThat(rounds.view(owner).inputs().edit()).isNull();
        guard.withUpdateDatabase(db -> new GameService(db).saveRound(round(1, 15), true));
        var bytes = database();
        mvc.perform(start(review(false), 2).with(csrf())).andExpect(status().isSeeOther());
        var edit = rounds.view(owner).inputs().edit();
        var id = edit.id();
        assertThat(input.board(owner, id, "a").selected()).isEqualTo(ALL.subList(0, 15));
        assertThatThrownBy(() -> input.board(owner, id, "c")).isInstanceOf(UpdateRejectedException.class);
        assertThatThrownBy(() -> input.board(owner, id, "b")).isInstanceOf(UpdateRejectedException.class);
        var version = input.select(owner, rounds.prepareForm(owner, id), "a", "b",
                ALL.subList(0, 16).stream().map(Object::toString).toList()).dialogVersion();
        var impact = input.board(owner, id, "a", version.revision(), version.generation()).impact();
        assertThat(impact.removedB()).extracting(card -> card.id()).containsExactly(16);
        input.approve(owner, rounds.prepareForm(owner, id), impact.approval());
        assertThat(input.board(owner, id, "b").selected()).isEqualTo(ALL.subList(16, 32));
        input.select(owner, rounds.prepareForm(owner, id), "b", "c",
                ALL.subList(16, 32).stream().map(Object::toString).toList());
        assertThat(input.board(owner, id, "c").selected()).isEqualTo(ALL.subList(32, 48));
        assertThat(database()).isEqualTo(bytes);
    }
}
