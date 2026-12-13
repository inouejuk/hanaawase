package jp.hanaawase.web.application;

import jakarta.servlet.Filter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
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

/** Production MVC, filters, readiness, storage and templates. Only the S05 button is replaced by a fixture. */
@SpringBootTest(classes = {WebApplication.class, RoundCommitMvcTest.Fixture.class})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class RoundCommitMvcTest {
    @TestConfiguration(proxyBeanMethods = false)
    static class Fixture {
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
    @Autowired RoundCommitService commits;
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
        token = issue();
    }

    private static List<String> hand(int first) {
        return IntStream.range(first, first + 16).mapToObj(Integer::toString).toList();
    }

    private OperationTokens.Issued issue() throws Exception {
        return guard.withUpdateDatabase(db -> commits.issue(owner, db, drafts.prepareForm(owner, id)));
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
        assertThat(read("/drafts/" + id + "/confirm", session)).doesNotContain("/commit");
        assertThatThrownBy(() -> mvc.perform(submit().with(csrf()).requestAttr("loseReply", true)))
                .isInstanceOf(IOException.class).hasMessage("response interrupted");
        var saved = drafts.view(owner);
        assertThat(saved.inputs().fresh()).isNull();
        assertThat(saved.operation().recoveryRequired()).isFalse();
        for (int i = 0; i < 2; i++) {
            assertThat(read(operation("status"), session)).contains("保存成功", RESULT).doesNotContain("cancel-unaccepted");
            assertThat(read(RESULT, session)).contains("第1回戦", "甲　140点", "乙　-135点", "丙　-5点");
        }
        assertThat(read(operation("status"), new MockHttpSession())).doesNotContain(RESULT);
        mvc.perform(submit().with(csrf())).andExpect(status().isSeeOther()).andExpect(redirectedUrl(RESULT));
        mvc.perform(submit().with(csrf()).param("cardIds", "1")).andExpect(status().isConflict());
        mvc.perform(post(operation("cancel-unaccepted")).session(session).header("Host", "127.0.0.1").with(csrf()))
                .andExpect(status().isConflict());
        mvc.perform(get("/drafts/" + id + "/confirm").session(session).header("Host", "127.0.0.1"))
                .andExpect(status().isNotFound());
        assertThat(drafts.view(owner)).isEqualTo(saved);
        assertThat(drafts.status(owner, token.inquiryId()).state()).isEqualTo(COMMITTED);
    }

    private void execute(String sql) throws Exception {
        guard.withDatabase(db -> new SqliteDatabase(db).transaction(true, c -> {
            try (var statement = c.createStatement()) { return statement.execute(sql); }
        }));
    }

    @Test void rollbackRequiresAnotherFormAndExplicitPost() throws Exception {
        execute("CREATE TRIGGER fail AFTER INSERT ON round_results BEGIN SELECT RAISE(ABORT,'fixture'); END");
        mvc.perform(submit().with(csrf())).andExpect(status().isServiceUnavailable());
        var before = drafts.view(owner);
        assertThat(read(operation("status"), session)).contains("失敗確定", "入力は保持しています");
        mvc.perform(submit().with(csrf())).andExpect(status().isConflict());
        assertThat(drafts.view(owner)).isEqualTo(before);
        execute("DROP TRIGGER fail");
        token = issue();
        mvc.perform(submit().with(csrf())).andExpect(status().isSeeOther()).andExpect(redirectedUrl(RESULT));
        var saved = drafts.view(owner);
        execute("UPDATE cards SET image_path='broken' WHERE card_id=1");
        mvc.perform(get(RESULT).header("Host", "127.0.0.1")).andExpect(status().isServiceUnavailable())
                .andExpect(model().attribute("resultRetry", RESULT));
        execute("UPDATE cards SET image_path='cards/01.png' WHERE card_id=1");
        assertThat(read(RESULT, session)).contains("甲　140点");
        execute("UPDATE round_results SET round_score=0");
        mvc.perform(get(RESULT).header("Host", "127.0.0.1")).andExpect(status().isServiceUnavailable())
                .andExpect(model().attribute("resultRetry", RESULT));
        assertThat(drafts.view(owner)).isEqualTo(saved);
        assertThat(read(operation("status"), session)).contains("保存成功", RESULT);
    }

    @Test void unknownPreventsPostAndLeavesManualRecoveryAvailable() throws Exception {
        execute("CREATE TRIGGER fail AFTER INSERT ON round_results BEGIN SELECT RAISE(ROLLBACK,'fixture'); END");
        mvc.perform(submit().with(csrf())).andExpect(status().isConflict())
                .andExpect(model().attribute("inquiryId", token.inquiryId()));
        var frozen = drafts.view(owner);
        assertThat(frozen.operation().recoveryRequired()).isTrue();
        mvc.perform(submit().with(csrf())).andExpect(status().isConflict());
        assertThat(read(operation("recovery"), session)).contains("結果不明", "再起動", "更新を停止", RESULT, "成否は判定できません");
        mvc.perform(get(RESULT).header("Host", "127.0.0.1")).andExpect(status().isNotFound());
        assertThat(read(operation("status"), session)).contains("結果不明");
        assertThat(drafts.view(owner)).isEqualTo(frozen);
    }
}
