package jp.hanaawase.web;

import jakarta.servlet.http.HttpServletRequest;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import jp.hanaawase.web.application.FormStore;
import jp.hanaawase.web.application.InputModels.Action;
import jp.hanaawase.web.application.OperationTokens;
import jp.hanaawase.web.application.RoundDraftService;
import jp.hanaawase.web.application.UpdateCoordinator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import static jp.hanaawase.web.application.UpdateCoordinator.*;
import static org.assertj.core.api.Assertions.assertThat;

/** CSRF and business tokens are checked independently. All routes below are test artifacts only. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        classes = {WebApplication.class, InputTokenHttpTest.Probes.class})
class InputTokenHttpTest {
    @LocalServerPort int port;
    @Autowired Probe probe;
    @Autowired RoundDraftService service;
    @Autowired UpdateCoordinator coordinator;

    private HttpClient browser() {
        return HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build();
    }

    private HttpResponse<String> send(HttpClient client, String method, String path, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(java.time.Duration.ofSeconds(10));
        if (method.equals("POST")) request.header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test void bothTokensAreRequiredWithoutPublishingAnyBusinessUpdateRoute() throws Exception {
        assertThat(service.coordinator()).isSameAs(coordinator);
        var owner = browser();
        var another = browser();
        String csrf = send(owner, "GET", "/__test-input/csrf", "").body();
        String otherCsrf = send(another, "GET", "/__test-input/csrf", "").body();
        assertThat(send(owner, "POST", "/__test-input/start", "_csrf=" + csrf).statusCode()).isEqualTo(200);
        String op = send(owner, "GET", "/__test-input/form", "").body();
        for (String badCsrf : new String[]{"", "_csrf=invalid&"}) {
            assertThat(send(owner, "POST", "/__test-input/submit", badCsrf + "operationToken=" + op).statusCode()).isEqualTo(403);
        }
        assertThat(probe.executed).hasValue(0);
        assertThat(send(owner, "POST", "/__test-input/submit", "_csrf=" + csrf).statusCode()).isEqualTo(409);
        assertThat(send(owner, "POST", "/__test-input/submit", "_csrf=" + csrf + "&operationToken=unissued").statusCode()).isEqualTo(409);
        assertThat(send(another, "POST", "/__test-input/submit", "_csrf=" + otherCsrf + "&operationToken=" + op + "&owner=first")
                .statusCode()).isEqualTo(409);
        assertThat(probe.executed).hasValue(0);
        var success = send(owner, "POST", "/__test-input/submit", "_csrf=" + csrf + "&operationToken=" + op);
        assertThat(success.statusCode()).isEqualTo(200);
        assertThat(probe.executed).hasValue(1);
        var reused = send(owner, "POST", "/__test-input/submit", "_csrf=" + csrf + "&operationToken=" + op + "&data=different");
        assertThat(reused.statusCode()).isEqualTo(409);
        assertThat(reused.body()).doesNotContain(op, "JSESSIONID", "SELECT", "Exception");
        assertThat(probe.executed).hasValue(1);
        assertThat(send(owner, "POST", "/players", "_csrf=" + csrf + "&operationToken=" + op).statusCode()).isEqualTo(503);
        assertThat(send(owner, "GET", "/startup", "").body()).contains("data-startup-state=").doesNotContain("READY");
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Probes {
        @Bean @org.springframework.context.annotation.Primary jp.hanaawase.web.lifecycle.ApplicationLifecycle unavailableLifecycle() throws Exception { return UnreadyLifecycleTestSupport.create("input-token"); }
        @Bean Probe inputProbe(RoundDraftService service) { return new Probe(service); }
        @Bean @Order(0)
        SecurityFilterChain inputProbeSecurity(HttpSecurity http) throws Exception {
            return http.securityMatcher("/__test-input/**")
                    .authorizeHttpRequests(a -> a.anyRequest().permitAll()).csrf(Customizer.withDefaults())
                    .requestCache(c -> c.disable()).formLogin(c -> c.disable())
                    .httpBasic(c -> c.disable()).logout(c -> c.disable())
                    .exceptionHandling(e -> e.accessDeniedHandler((request, response, failure) -> response.sendError(403)))
                    .build();
        }
    }

    @RestController
    static class Probe {
        private final RoundDraftService service;
        private FormStore.Form form;
        private final AtomicInteger executed = new AtomicInteger();
        Probe(RoundDraftService service) { this.service = service; }
        @GetMapping("/__test-input/csrf")
        String csrf(HttpServletRequest request) {
            return ((CsrfToken) request.getAttribute(CsrfToken.class.getName())).getToken();
        }
        @PostMapping("/__test-input/start")
        String start(HttpServletRequest request) {
            service.coordinator().start(caller(request.getSession()));
            return "started";
        }
        @GetMapping("/__test-input/form")
        String form(HttpServletRequest request) {
            var who = caller(request.getSession());
            form = service.prepareSetup(who);
            return service.issue(who, form, Action.REGISTER_PLAYER).value();
        }
        @PostMapping("/__test-input/submit")
        String submit(HttpServletRequest request, @RequestParam(required = false) String operationToken,
                @RequestParam(defaultValue = "same") String data) {
            return service.submit(caller(request.getSession()), form, Action.REGISTER_PLAYER, operationToken,
                    data.getBytes(StandardCharsets.UTF_8), command -> {
                        executed.incrementAndGet();
                        return new Completion<>(CompletionKind.SUCCESS, "accepted without DB work");
                    }).value();
        }
    }
}
