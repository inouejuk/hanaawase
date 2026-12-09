package jp.hanaawase.web.application;

import jakarta.servlet.http.HttpServletRequest;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.web.WebApplication;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.view.AbstractView;
import org.springframework.web.servlet.view.RedirectView;

import static jp.hanaawase.web.application.InputModels.*;
import static jp.hanaawase.web.application.UpdateCoordinator.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Real MVC/Security/Thymeleaf + Phase1 preparation and reads + a test-only generic SQL update. */
@SpringBootTest(classes = {WebApplication.class, DatabaseUpdateMvcTest.Probes.class})
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class DatabaseUpdateMvcTest {
    @Autowired MockMvc mvc;
    @Autowired Probe probe;
    @Autowired RoundDraftService service;
    final MockHttpSession owner = new MockHttpSession();
    final MockHttpSession other = new MockHttpSession();

    private MockHttpServletRequestBuilder local(MockHttpServletRequestBuilder request, MockHttpSession session) {
        return request.header("Host", "127.0.0.1").session(session);
    }
    private OperationTokens.Issued prepare() throws Exception {
        mvc.perform(local(post("/__test-db/start"), owner).with(csrf())).andExpect(status().isOk());
        mvc.perform(local(get("/__test-db/form"), owner)).andExpect(status().isOk());
        return probe.token;
    }
    private MockHttpServletRequestBuilder submit(String token, String data) {
        return local(post("/__test-db/submit"), owner).with(csrf()).param("operationToken", token).param("data", data);
    }
    private String inquiry(OperationTokens.Issued token, MockHttpSession session) throws Exception {
        return mvc.perform(local(get("/operations/" + token.inquiryId() + "/status"), session))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    @Test void csrfOwnershipTokensCommitRelease303ReplayAndReadOnlyStatusConnect() throws Exception {
        var token = prepare();
        var before = service.view(caller(owner)); var players = new GameService(probe.database).players(false);
        mvc.perform(local(post("/__test-db/submit"), owner).param("operationToken", token.value())).andExpect(status().isForbidden());
        mvc.perform(local(post("/__test-db/submit"), owner).with(csrf().useInvalidToken()).param("operationToken", token.value()))
                .andExpect(status().isForbidden());
        mvc.perform(local(post("/__test-db/submit"), other).with(csrf()).param("operationToken", token.value()))
                .andExpect(status().isConflict());
        mvc.perform(submit("unissued", "same")).andExpect(status().isConflict());
        assertThat(probe.executed).hasValue(0);
        assertThat(service.view(caller(owner))).isEqualTo(before);
        assertThat(new GameService(probe.database).players(false)).isEqualTo(players);
        assertThat(inquiry(token, owner)).contains("発行済み・未受付").doesNotContain(token.value());
        mvc.perform(submit(token.value(), "same")).andExpect(status().isSeeOther())
                .andExpect(redirectedUrl("/operations/" + token.inquiryId() + "/status"));
        assertThat(new GameService(probe.database).players(false)).hasSize(2);
        assertThat(service.view(caller(owner)).inputs().fresh()).isNull();
        var after = service.view(caller(owner));
        mvc.perform(submit(token.value(), "same")).andExpect(status().isSeeOther());
        mvc.perform(submit(token.value(), "changed")).andExpect(status().isConflict());
        for (int i = 0; i < 3; i++) assertThat(inquiry(token, owner)).contains("保存成功", "結果ID：", "test-result")
                .doesNotContain(token.value(), "<script>", "setInterval", "http-equiv=\"refresh\"");
        assertThat(inquiry(token, other)).contains("操作記録を確認できない").doesNotContain("test-result");
        var anonymous = mvc.perform(get("/operations/" + token.inquiryId() + "/status").header("Host", "127.0.0.1"))
                .andExpect(status().isOk()).andReturn();
        assertThat(anonymous.getRequest().getSession(false)).isNull();
        assertThat(anonymous.getResponse().getContentAsString(StandardCharsets.UTF_8)).contains("操作記録を確認できない");
        assertThat(service.view(caller(owner))).isEqualTo(after);
        assertThat(probe.executed).hasValue(1); assertThat(probe.reflected).hasValue(1);
        mvc.perform(local(post("/players"), owner).with(csrf())).andExpect(status().isServiceUnavailable());
        mvc.perform(local(get("/startup"), owner)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("data-startup-state=")))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("READY"))));
    }

    @Test void failedHtmlAfterCommitOnlyReplaysSavedResult() throws Exception {
        var token = prepare();
        assertThatThrownBy(() -> mvc.perform(submit(token.value(), "html-failure"))).hasRootCauseMessage("test renderer failed");
        assertThat(probe.rendererSawUnlocked).isTrue();
        assertThat(new GameService(probe.database).players(false)).hasSize(2);
        assertThat(inquiry(token, owner)).contains("保存成功");
        mvc.perform(submit(token.value(), "html-failure")).andExpect(status().isSeeOther());
        assertThat(probe.executed).hasValue(1); assertThat(probe.reflected).hasValue(1);
        assertThat(service.coordinator().view(caller(owner)).recoveryRequired()).isFalse();
    }

    @Test void unknownAcknowledgementStopsAllMutationButInquiryAndPhase1ReadsRemain() throws Exception {
        var token = prepare();
        mvc.perform(submit(token.value(), "unknown")).andExpect(status().isConflict());
        assertThat(new GameService(probe.database).players(false)).hasSize(2); // Test knows commit happened.
        var frozen = service.view(caller(owner));
        assertThat(frozen.operation().recoveryRequired()).isTrue();
        for (int i = 0; i < 3; i++) {
            assertThat(inquiry(token, owner)).contains("結果不明", "更新を停止しています");
            mvc.perform(local(get("/operations/" + token.inquiryId() + "/recovery"), owner)).andExpect(status().isOk());
        }
        mvc.perform(submit(token.value(), "unknown")).andExpect(status().isConflict());
        mvc.perform(local(post("/__test-db/start"), other).with(csrf())).andExpect(status().isConflict());
        mvc.perform(local(get("/__test-db/form"), owner)).andExpect(status().isConflict());
        assertThat(service.view(caller(owner))).isEqualTo(frozen);
        assertThat(probe.executed).hasValue(1); assertThat(probe.reflected).hasValue(0);
        assertThat(inquiry(token, other)).doesNotContain("test-result").contains("操作記録を確認できない");
    }

    @Test void preExecutionRejectionAndRollbackHaveDifferentInquiryDisplays() throws Exception {
        var first = prepare();
        mvc.perform(submit(first.value(), "invalid")).andExpect(status().isSeeOther());
        assertThat(inquiry(first, owner)).contains("実行前の拒否");
        assertThat(probe.executed).hasValue(0);
        mvc.perform(local(get("/__test-db/form"), owner)).andExpect(status().isOk());
        var second = probe.token;
        mvc.perform(submit(second.value(), "rollback")).andExpect(status().isSeeOther());
        assertThat(inquiry(second, owner)).contains("失敗確定", "入力は保持しています");
        assertThat(inquiry(first, owner)).contains("操作記録を確認できない");
        assertThat(new GameService(probe.database).players(false)).hasSize(1);
        assertThat(service.view(caller(owner)).inputs().fresh()).isNotNull();
        assertThat(probe.executed).hasValue(1); assertThat(probe.reflected).hasValue(0);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Probes {
        @Bean @org.springframework.context.annotation.Primary jp.hanaawase.web.lifecycle.ApplicationLifecycle unavailableLifecycle() throws Exception { return jp.hanaawase.web.UnreadyLifecycleTestSupport.create("database-mvc"); }
        @Bean @Primary Clock fixedClock() { return Clock.fixed(Instant.parse("2026-12-07T00:00:00Z"), ZoneOffset.UTC); }
        @Bean Probe dbProbe(RoundDraftService service) throws Exception { return new Probe(service); }
        @Bean @Order(0) SecurityFilterChain dbProbeSecurity(HttpSecurity http) throws Exception {
            return http.securityMatcher("/__test-db/**").authorizeHttpRequests(a -> a.anyRequest().permitAll())
                    .csrf(Customizer.withDefaults()).requestCache(c -> c.disable()).formLogin(c -> c.disable())
                    .httpBasic(c -> c.disable()).logout(c -> c.disable())
                    .exceptionHandling(e -> e.accessDeniedHandler((request, response, failure) -> response.sendError(403))).build();
        }
    }

    @RestController
    static class Probe {
        final RoundDraftService service;
        final Path database;
        final AtomicInteger executed = new AtomicInteger();
        final AtomicInteger reflected = new AtomicInteger();
        OperationTokens.Issued token;
        UUID draft;
        boolean rendererSawUnlocked;
        boolean rendererFailed;
        Probe(RoundDraftService service) throws Exception {
            this.service = service;
            Path parent = Path.of("build/phase2-verification/step05-2-D/DatabaseUpdateMvcTest").toAbsolutePath();
            Files.createDirectories(parent);
            database = Files.createTempDirectory(parent, "run-").resolve("test.db");
            SqliteDatabase.initialize(database, Path.of("."));
            new GameService(database).registerPlayer("original");
        }
        @PostMapping("/__test-db/start") String start(HttpServletRequest request) {
            service.coordinator().start(caller(request.getSession())); return "started";
        }
        @GetMapping("/__test-db/form") String form(HttpServletRequest request) {
            var owner = caller(request.getSession());
            if (draft == null) {
                var form = service.prepareAction(owner, Action.NEXT_ROUND, Target.round(1, 1));
                draft = service.submit(owner, form, Action.NEXT_ROUND, null, new byte[0], command ->
                        new Completion<>(CompletionKind.SUCCESS, service.drafts().createNew(command.update(), () ->
                                new DraftSeed(1, 1, 12, new Input(List.of(1L, 2L, 3L), List.of(1, 2), List.of(5), null,
                                        Stage.NEW, null, true), new BaseSnapshot("a".repeat(64)),
                                        new ReturnContext(Screen.S02, null, 1L, 1, 0))))).value();
            }
            token = service.issue(owner, service.prepareForm(owner, draft), Action.SAVE_NEW);
            return "prepared"; // Secret token is supplied directly by the test, never an URL or log.
        }
        @PostMapping("/__test-db/submit") ModelAndView submit(HttpServletRequest request,
                @RequestParam(required = false) String operationToken, @RequestParam(defaultValue = "same") String data) {
            var owner = caller(request.getSession());
            var tx = new JdbcUpdateTransaction(service.coordinator(), () -> open(data.equals("unknown")));
            var result = service.updateDatabase(owner, token.form(), token.action(), operationToken,
                    data.getBytes(StandardCharsets.UTF_8), new DatabaseUpdate<>(() -> { }, () -> !data.equals("invalid"), tx, c -> {
                        executed.incrementAndGet();
                        try (var s = c.prepareStatement("INSERT INTO players(player_name) VALUES(?)")) {
                            s.setString(1, "<script>test</script>"); s.executeUpdate();
                        }
                        if (data.equals("rollback")) throw new SQLException("test SQL failure");
                        return "test-result";
                    }, id -> new OperationStore.Result(id, new ReturnContext(Screen.S06, null, 1L, 1, 0)), (update, id) -> {
                        service.drafts().releaseSaved(update, draft); reflected.incrementAndGet();
                    }));
            if (data.equals("html-failure") && !rendererFailed) {
                rendererFailed = true;
                return new ModelAndView(new AbstractView() {
                    @Override protected void renderMergedOutputModel(java.util.Map<String, Object> model,
                            HttpServletRequest req, jakarta.servlet.http.HttpServletResponse response) {
                        rendererSawUnlocked = !service.coordinator().view(owner).inProgress();
                        throw new IllegalStateException("test renderer failed");
                    }
                });
            }
            var redirect = new RedirectView("/operations/" + result.inquiryId() + "/status");
            redirect.setStatusCode(HttpStatus.SEE_OTHER);
            return new ModelAndView(redirect);
        }
        private Connection open(boolean unknown) throws SQLException {
            var real = DriverManager.getConnection("jdbc:sqlite:" + database);
            if (!unknown) return real;
            return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Connection.class}, (proxy, method, args) -> {
                try {
                    if (method.getName().equals("createStatement")) {
                        var realStatement = real.createStatement();
                        return Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Statement.class}, (sp, sm, sa) -> {
                            try {
                                Object value = sm.invoke(realStatement, sa);
                                if (sm.getName().equals("execute") && "COMMIT".equals(sa[0])) throw new SQLException("lost commit acknowledgement");
                                return value;
                            } catch (InvocationTargetException wrapped) { throw wrapped.getCause(); }
                        });
                    }
                    return method.invoke(real, args);
                } catch (InvocationTargetException wrapped) { throw wrapped.getCause(); }
            });
        }
    }
}
