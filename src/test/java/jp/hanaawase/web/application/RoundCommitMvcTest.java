package jp.hanaawase.web.application;

import jakarta.servlet.Filter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.web.WebApplication;
import jp.hanaawase.web.lifecycle.ApplicationLifecycle;
import jp.hanaawase.web.lifecycle.ReadinessGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
import static jp.hanaawase.web.application.OperationStore.State.*;
import static jp.hanaawase.web.application.UpdateCoordinator.caller;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Production MVC, filters, readiness, storage and templates. The fixture prepares Q through C confirmation. */
@SpringBootTest(classes = {WebApplication.class, RoundCommitMvcTest.Fixture.class})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class RoundCommitMvcTest {
    @TestConfiguration(proxyBeanMethods = false)
    static class Fixture {
        final CountDownLatch recording = new CountDownLatch(1);
        final CountDownLatch resume = new CountDownLatch(1);
        boolean holdBeforeRecord;
        Action heldAction = Action.SAVE_NEW;
        Runnable afterRecord = () -> {};

        @Bean @Primary RoundDraftService observedDrafts(Clock clock) {
            return new RoundDraftService(clock, control -> new OperationStore(control) {
                @Override void finish(UpdateCoordinator.AcceptedUpdate update, OperationTokens.Receipt receipt,
                        State state, Result result) {
                    if (holdBeforeRecord && receipt.token().action() == heldAction) {
                        recording.countDown();
                        try { assertThat(resume.await(30, TimeUnit.SECONDS)).isTrue(); }
                        catch (InterruptedException interrupted) { throw new AssertionError(interrupted); }
                    }
                    super.finish(update, receipt, state, result);
                }

                @Override Snapshot snapshot() {
                    var current = super.snapshot();
                    if (current.last() != null && current.last().action() == Action.SAVE_NEW
                            && current.last().state() == COMMITTED) afterRecord.run();
                    return current;
                }
            });
        }

        @Bean @Primary ApplicationLifecycle roundLifecycle() throws Exception {
            var root = Files.createTempDirectory(Path.of("build/tmp/junit").toAbsolutePath(), "round-mvc-");
            var path = root.resolve("test.db");
            SqliteDatabase.initialize(path, Path.of(".")).transaction(true, c -> {
                for (var name : List.of("甲", "乙", "丙")) GameService.registerPlayer(c, name);
                return null;
            });
            var lifecycle = new ApplicationLifecycle(Files.createDirectory(root.resolve("home")), path.toString());
            lifecycle.prepareInternalUsage();
            return lifecycle;
        }

        @Bean Filter lostResponse() {
            return (request, response, chain) -> {
                chain.doFilter(request, response);
                if (request.getAttribute("loseReply") != null) throw new IOException("response interrupted");
            };
        }
    }

    @Autowired MockMvc mvc;
    @Autowired ReadinessGuard guard;
    @Autowired RoundDraftService drafts;
    @Autowired GameSetupService setup;
    @Autowired CardInputService input;
    @Autowired Fixture fixture;
    final MockHttpSession session = new MockHttpSession();
    final UpdateCoordinator.Caller owner = caller(session);
    UUID id;
    OperationTokens.Issued token;
    static final String RESULT = "/games/1/rounds/1";

    @BeforeEach void prepare() throws Exception {
        assertThat(guard.isReady()).isTrue();
        mvc.perform(post("/session/start").session(session).header("Host", "127.0.0.1").with(csrf()))
                .andExpect(status().isSeeOther());
        var form = drafts.prepareSetup(owner);
        var selection = new GameSetupInput(List.of(1L, 2L, 3L), 3);
        var start = drafts.prepareSetupCommand(owner, form, selection, Action.START_GAME, form.target());
        var request = new GameSetupService.Request(form.id(), start.form(), start.action(), start.value(),
                selection, "", null, false);
        assertThat(setup.execute(owner, request).operation().state()).isEqualTo(COMMITTED);
        id = drafts.view(owner).inputs().fresh().id();
        input.select(owner, drafts.prepareForm(owner, id), "a", "b", hand(1));
        input.select(owner, drafts.prepareForm(owner, id), "b", "c", hand(17));
        var c = input.board(owner, id, "c").confirmation();
        input.confirmC(owner, c.form(), c.value());
        token = review();
        assertThat(token.value().equals(c.value())).isFalse();
    }

    private static List<String> hand(int first) {
        return IntStream.range(first, first + 16).mapToObj(Integer::toString).toList();
    }

    private String reviewPath() { return "/drafts/" + id + "/confirm"; }

    private OperationTokens.Issued review() throws Exception {
        var before = drafts.view(owner);
        var result = mvc.perform(get(reviewPath()).session(session).header("Host", "127.0.0.1"))
                .andExpect(status().isOk()).andReturn();
        var issued = (OperationTokens.Issued) result.getModelAndView().getModel().get("commitToken");
        assertThat(issued.action()).isEqualTo(Action.SAVE_NEW);
        assertThat(issued.form().kind()).isEqualTo(FormStore.Kind.DRAFT);
        assertThat(issued.form().id()).isEqualTo(id);
        assertThat(issued.form().version().revision()).isEqualTo(before.inputs().fresh().revision());
        var html = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        // Never print a rendered form, CSRF value or operation token in an assertion failure.
        var form = Pattern.compile("(?s)<form\\b[^>]*id=\"commit-round\".*?</form>").matcher(html);
        assertThat(form.find()).isTrue();
        var body = form.group();
        assertThat(body.contains("action=\"/drafts/" + id + "/commit\"")).isTrue();
        assertThat(body.contains("value=\"" + issued.value() + "\"")).isTrue();
        assertThat(body.contains("value=\"" + issued.inquiryId() + "\"")).isTrue();
        var names = Pattern.compile("<input\\b[^>]*name=\"([^\"]+)\"").matcher(body)
                .results().map(m -> m.group(1)).toList();
        assertThat(names).containsExactlyInAnyOrder("bootId", "generation", "revision", "gameId", "roundNo",
                "operationToken", "inquiryId", "_csrf");
        assertThat(html.contains("入力中・未保存") && html.contains("id=\"commit\"")
                && html.contains("id=\"commit-status\"")
                && html.contains("href=\"/operations/" + issued.inquiryId() + "/status\"")).isTrue();
        var after = drafts.view(owner);
        assertThat(after.operation()).isEqualTo(before.operation());
        assertThat(after.inputs().fresh()).isEqualTo(before.inputs().fresh());
        assertThat(after.inputs().unaccepted()).singleElement()
                .satisfies(pending -> assertThat(pending.inquiryId()).isEqualTo(issued.inquiryId()));
        return issued;
    }

    private MockHttpServletRequestBuilder submit() {
        var v = token.form().version();
        return post("/drafts/" + id + "/commit").session(session).header("Host", "127.0.0.1")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).param("bootId", v.bootId().toString())
                .param("generation", Long.toString(v.generation())).param("revision", Long.toString(v.revision()))
                .param("gameId", "1").param("roundNo", "1").param("inquiryId", token.inquiryId().toString())
                .param("operationToken", token.value());
    }

    private String read(String path, MockHttpSession reader) throws Exception {
        var html = mvc.perform(get(path).session(reader).header("Host", "127.0.0.1"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html.contains(token.value())).isFalse();
        return html;
    }

    private String operation(String action) { return "/operations/" + token.inquiryId() + "/" + action; }

    @Test void csrfOwnerContentAndVersionMustMatchBeforeAdmission() throws Exception {
        var before = drafts.view(owner);
        mvc.perform(submit()).andExpect(status().isForbidden());
        mvc.perform(submit().with(csrf().useInvalidToken())).andExpect(status().isForbidden());
        mvc.perform(submit().session(new MockHttpSession()).with(csrf())).andExpect(status().isConflict());
        for (String name : List.of("generation", "revision", "gameId", "roundNo", "bootId", "inquiryId", "operationToken")) {
            mvc.perform(submit().with(csrf()).with(r -> { r.removeParameter(name); return r; }))
                    .andExpect(status().isBadRequest());
            String changed = switch (name) {
                case "bootId", "inquiryId" -> UUID.randomUUID().toString();
                case "gameId", "roundNo" -> "2";
                default -> "99";
            };
            mvc.perform(submit().with(csrf()).with(r -> { r.setParameter(name, changed); return r; }))
                    .andExpect(status().isConflict());
        }
        mvc.perform(submit().with(csrf()).param("revision", "2")).andExpect(status().isBadRequest());
        mvc.perform(submit().with(csrf()).with(r -> { r.setParameter("roundNo", "13"); return r; }))
                .andExpect(status().isBadRequest());
        mvc.perform(submit().with(csrf()).queryParam("extra", "value")).andExpect(status().isBadRequest());
        for (String field : List.of("playerAId", "cardIds", "roundScore", "mode", "action", "returnUrl"))
            mvc.perform(submit().with(csrf()).param(field, "EDIT")).andExpect(status().isConflict());
        assertThat(read(operation("status"), session)).contains("発行済み・未受付", "cancel-unaccepted");
        assertThat(read(operation("status"), new MockHttpSession())).contains("操作記録を確認できない");
        assertThat(drafts.view(owner)).isEqualTo(before);
        mvc.perform(get(RESULT).header("Host", "127.0.0.1")).andExpect(status().isNotFound());
        mvc.perform(post(operation("cancel-unaccepted")).session(session).header("Host", "127.0.0.1").with(csrf()))
                .andExpect(status().isSeeOther());
        mvc.perform(submit().with(csrf())).andExpect(status().isConflict());
        assertThat(read(operation("status"), session)).contains("操作記録を確認できない");
    }

    @Test void lostResponseAllowsReadOnlyRecoveryAndOnlyIdenticalReplay() throws Exception {
        assertThat(review()).isSameAs(token);
        assertThatThrownBy(() -> mvc.perform(submit().with(csrf()).requestAttr("loseReply", true)))
                .isInstanceOf(IOException.class).hasMessage("response interrupted");
        var saved = drafts.view(owner);
        assertThat(saved.inputs().fresh()).isNull();
        assertThat(saved.operation().recoveryRequired()).isFalse();
        for (int i = 0; i < 2; i++) {
            assertThat(read(operation("status"), session)).contains("保存成功", RESULT).doesNotContain("cancel-unaccepted");
            assertQ(read(RESULT, session));
        }
        assertThat(read(operation("status"), new MockHttpSession())).doesNotContain(RESULT);
        mvc.perform(submit().with(csrf())).andExpect(status().isSeeOther()).andExpect(redirectedUrl(RESULT));
        mvc.perform(submit().with(csrf()).param("cardIds", "1")).andExpect(status().isConflict());
        mvc.perform(post(operation("cancel-unaccepted")).session(session).header("Host", "127.0.0.1").with(csrf()))
                .andExpect(status().isConflict()).andExpect(model().attribute("inquiryId", token.inquiryId()));
        mvc.perform(get("/drafts/" + id + "/confirm").session(session).header("Host", "127.0.0.1"))
                .andExpect(status().isNotFound());
        assertThat(drafts.view(owner)).isEqualTo(saved);
        assertThat(drafts.status(owner, token.inquiryId()).state()).isEqualTo(COMMITTED);
        assertThat(read("/", session)).contains("id=\"last-round-status\"", operation("status"),
                "140.0点／回戦", "-135.0点／回戦", "-5.0点／回戦");
        assertThat(read("/", new MockHttpSession())).doesNotContain("id=\"last-round-status\"", operation("status"));
    }

    private static void assertQ(String html) {
        assertThat(html).contains("第1回戦").containsSubsequence(
                "data-seat=\"A\"", ">甲<", ">+140点<",
                "data-seat=\"B\"", ">乙<", ">-135点<",
                "data-seat=\"C\"", ">丙<", ">-5点<");
    }

    private void execute(String sql) throws Exception {
        guard.withDatabase(db -> new SqliteDatabase(db).transaction(true, c -> {
            try (var statement = c.createStatement()) { return statement.execute(sql); }
        }));
    }

    @Test void rollbackRequiresAnotherFormAndExplicitPost() throws Exception {
        execute("CREATE TRIGGER fail AFTER INSERT ON round_results BEGIN SELECT RAISE(ABORT,'fixture'); END");
        var failed = mvc.perform(submit().with(csrf())).andExpect(status().isServiceUnavailable())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(failed).contains("E07", reviewPath(), operation("status"));
        var before = drafts.view(owner);
        assertThat(read(operation("status"), session)).contains("失敗確定", "入力は保持しています",
                "id=\"retry-round\"", reviewPath());
        mvc.perform(submit().with(csrf())).andExpect(status().isConflict());
        assertThat(drafts.view(owner)).isEqualTo(before);
        execute("DROP TRIGGER fail");
        var previous = token;
        token = review();
        assertThat(token.inquiryId()).isNotEqualTo(previous.inquiryId());
        assertThat(token.value().equals(previous.value())).isFalse();
        assertThat(token.form().version().revision()).isEqualTo(previous.form().version().revision() + 1);
        mvc.perform(get(RESULT).header("Host", "127.0.0.1")).andExpect(status().isNotFound());
        mvc.perform(submit().with(csrf())).andExpect(status().isSeeOther()).andExpect(redirectedUrl(RESULT));
        var saved = drafts.view(owner);
        execute("UPDATE cards SET image_path='broken' WHERE card_id=1");
        var failedDisplay = mvc.perform(get(RESULT).header("Host", "127.0.0.1"))
                .andExpect(status().isServiceUnavailable()).andExpect(model().attribute("resultRetry", RESULT))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(failedDisplay).contains("href=\"" + RESULT + "\"", "再表示").doesNotContain("/commit", "fixture");
        execute("UPDATE cards SET image_path='cards/01.png' WHERE card_id=1");
        assertQ(read(RESULT, session));
        execute("UPDATE round_results SET round_score=0");
        mvc.perform(get(RESULT).header("Host", "127.0.0.1")).andExpect(status().isServiceUnavailable())
                .andExpect(model().attribute("resultRetry", RESULT));
        assertThat(drafts.view(owner)).isEqualTo(saved);
        assertThat(read(operation("status"), session)).contains("保存成功", RESULT);
    }

    @Test void unknownPreventsPostAndLeavesManualRecoveryAvailable() throws Exception {
        execute("CREATE TRIGGER fail AFTER INSERT ON round_results BEGIN SELECT RAISE(ROLLBACK,'fixture'); END");
        expectStopped();
        var frozen = drafts.view(owner);
        assertThat(frozen.operation().recoveryRequired()).isTrue();
        mvc.perform(submit().with(csrf())).andExpect(status().isConflict());
        assertThat(read(operation("recovery"), session)).contains("結果不明", "再起動", "更新を停止", RESULT, "成否は判定できません");
        mvc.perform(get(RESULT).header("Host", "127.0.0.1")).andExpect(status().isNotFound());
        assertThat(read(operation("status"), session)).contains("結果不明");
        assertThat(drafts.view(owner)).isEqualTo(frozen);
    }

    @Test void anotherSaveAtTheSameNumberLinksToTheExistingResultWithoutReplacingIt() throws Exception {
        var draft = drafts.view(owner).inputs().fresh();
        guard.withUpdateDatabase(db -> new SqliteDatabase(db).transaction(true, c -> NewRoundSave.save(c, draft)));
        for (var request : List.of(submit().with(csrf()), get(reviewPath()).session(session).header("Host", "127.0.0.1"))) {
            var html = mvc.perform(request).andExpect(status().isConflict())
                    .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
            assertThat(html).contains("E08 この回戦は保存済みです", RESULT).doesNotContain("commit-round");
        }
        assertThat(drafts.status(owner, token.inquiryId()).state()).isEqualTo(ROLLED_BACK);
        assertQ(read(RESULT, session));
    }

    @Test void changedGameAtSaveCannotBeRetriedWithARefreshedBaseline() throws Exception {
        var initial = drafts.view(owner).inputs().fresh();
        execute("UPDATE game_players SET player_name_at_game='changed' WHERE seat_no=2");
        var response = mvc.perform(submit().with(csrf())).andExpect(status().isConflict())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(response).contains("E08", operation("status"));
        assertThat(drafts.status(owner, token.inquiryId()).state()).isEqualTo(ROLLED_BACK);
        var retained = drafts.view(owner);
        assertThat(retained.inputs().fresh().data().baseSnapshot()).isEqualTo(initial.data().baseSnapshot());
        assertThat(retained.inputs().unaccepted()).isEmpty();
        mvc.perform(get(reviewPath()).session(session).header("Host", "127.0.0.1"))
                .andExpect(status().isConflict());
        mvc.perform(get(RESULT).header("Host", "127.0.0.1")).andExpect(status().isNotFound());
        assertThat(drafts.view(owner)).isEqualTo(retained);
    }

    @Test void oldTabCannotSaveAfterPendingChangesEvenIfZeroCardsArePending() throws Exception {
        input.select(owner, token.form(), "b", "a", List.of());
        var current = drafts.view(owner);
        assertThat(current.inputs().fresh().data().input().pendingBCardIds()).isEmpty();
        assertThat(current.inputs().unaccepted()).isEmpty();
        mvc.perform(get(reviewPath()).session(session).header("Host", "127.0.0.1"))
                .andExpect(status().isConflict());
        mvc.perform(submit().with(csrf())).andExpect(status().isConflict());
        assertThat(drafts.view(owner)).isEqualTo(current);
        mvc.perform(get(RESULT).header("Host", "127.0.0.1")).andExpect(status().isNotFound());
    }

    @Test void overlappingCardsInDamagedServerInputCannotPassSaveEvenWithMatchingToken() throws Exception {
        // Construct an otherwise unreachable draft with two players assigned card 1.
        var previous = drafts.view(owner).inputs().fresh();
        drafts.submit(owner, token.form(), Action.UPDATE_INPUT, null, new byte[0], command -> {
            var old = previous.data().input();
            var bad = new Input(old.playersBySeat(), old.aCardIds(), List.of(1, 2), null,
                    Stage.C_CONFIRMED, previous.revision() + 1, true);
            drafts.drafts().retainInput(command.update(), id, bad);
            return new UpdateCoordinator.Completion<>(UpdateCoordinator.CompletionKind.SUCCESS, null);
        });
        token = drafts.issue(owner, drafts.prepareForm(owner, id), Action.SAVE_NEW);
        mvc.perform(submit().with(csrf())).andExpect(status().isBadRequest());
        assertThat(drafts.status(owner, token.inquiryId()).state()).isEqualTo(ROLLED_BACK);
        assertThat(drafts.view(owner).inputs().fresh().data().input().bCardIds()).containsExactly(1, 2);
        mvc.perform(get(reviewPath()).session(session).header("Host", "127.0.0.1").servletPath(reviewPath()))
                .andExpect(status().isBadRequest()).andExpect(model().attribute("inputRetry", "/drafts/" + id + "/a"));
        mvc.perform(get(RESULT).header("Host", "127.0.0.1")).andExpect(status().isNotFound());
    }

    @Test void manualInquiryDuringCommitCannotQueueOrRepeatAnUpdate() throws Exception {
        fixture.holdBeforeRecord = true;
        try (var executor = Executors.newSingleThreadExecutor()) {
            var first = executor.submit(() -> mvc.perform(submit().with(csrf())).andReturn());
            try {
                assertThat(fixture.recording.await(30, TimeUnit.SECONDS)).isTrue();
                var running = drafts.view(owner);
                assertThat(running.operation().inProgress()).isTrue();
                assertThat(read(operation("status"), session)).contains("処理中", "再送")
                        .doesNotContain("cancel-unaccepted", "retry-round", RESULT);
                assertThat(read(RESULT, new MockHttpSession())).contains("更新処理中", "+140点").doesNotContain("保存済み");
                mvc.perform(submit().with(csrf())).andExpect(status().isConflict());
                assertThat(drafts.view(owner)).isEqualTo(running);
            } finally {
                fixture.resume.countDown();
            }
            assertThat(first.get(30, TimeUnit.SECONDS).getResponse().getRedirectedUrl()).isEqualTo(RESULT);
        }
        assertThat(drafts.view(owner).inputs().fresh()).isNull();
        assertThat(drafts.status(owner, token.inquiryId()).state()).isEqualTo(COMMITTED);
        assertQ(read(RESULT, session));
    }

    @Test void publicationFailureAfterReleaseShowsCommittedResultAndBlocksAllUpdates() throws Exception {
        fixture.afterRecord = () -> {
            if (drafts.drafts().find(id) == null) {
                fixture.afterRecord = () -> {};
                throw new IllegalStateException("post-release injection");
            }
        };
        expectStopped();
        var stopped = drafts.view(owner);
        assertThat(drafts.status(owner, token.inquiryId()).state()).isEqualTo(COMMITTED);
        assertThat(read(operation("recovery"), session)).contains("保存成功", "反映", "再起動", RESULT)
                .doesNotContain("cancel-unaccepted", "retry-round");
        assertThat(read(RESULT, new MockHttpSession())).contains("更新を停止", "+140点").doesNotContain("保存済み");
        assertQ(read(RESULT, session));
        assertThat(drafts.view(owner)).isEqualTo(stopped);
    }

    private void expectStopped() throws Exception {
        var html = mvc.perform(submit().with(csrf())).andExpect(status().isConflict())
                .andExpect(model().attribute("inquiryId", token.inquiryId()))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("E09", operation("status"), operation("recovery"))
                .doesNotContain(reviewPath(), "post-release injection", "fixture");
        var frozen = drafts.view(owner);
        assertThat(frozen.operation().recoveryRequired()).isTrue();
        mvc.perform(submit().with(csrf())).andExpect(status().isConflict());
        mvc.perform(get(reviewPath()).session(session).header("Host", "127.0.0.1")).andExpect(status().isConflict());
        mvc.perform(post("/session/start").session(new MockHttpSession()).header("Host", "127.0.0.1")
                .with(csrf())).andExpect(status().isConflict());
        mvc.perform(post(operation("cancel-unaccepted")).session(session).header("Host", "127.0.0.1")
                .with(csrf())).andExpect(status().isConflict());
        assertThat(drafts.view(owner)).isEqualTo(frozen);
    }
}
