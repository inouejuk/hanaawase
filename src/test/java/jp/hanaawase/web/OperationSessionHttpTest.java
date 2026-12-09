package jp.hanaawase.web;

import jakarta.servlet.http.HttpServletRequest;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import jp.hanaawase.web.application.UpdateCoordinator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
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

/** Test-only HTTP adapter. No test handler or alternate security chain is in the shipped jar. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        classes = {WebApplication.class, OperationSessionHttpTest.Probes.class})
class OperationSessionHttpTest {
    @LocalServerPort int port;
    @Autowired UpdateCoordinator control;
    @Autowired TestClock clock;
    @Autowired ProbeController probe;

    static final class TestClock extends Clock {
        private volatile Instant now = Instant.parse("2026-12-07T00:00:00Z");
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    private HttpClient browser() {
        return HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build();
    }

    private HttpResponse<String> get(HttpClient client, String path) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(java.time.Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(HttpClient client, String path, String body) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(java.time.Duration.ofSeconds(10))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void cookieBoundOwnershipCsrfAndBusinessDeadlineRemainIndependent() throws Exception {
        var first = browser();
        var second = browser();
        var bootstrap = get(first, "/__test-control/bootstrap");
        String csrf = bootstrap.body().split(":")[0];
        assertThat(Integer.parseInt(bootstrap.body().split(":")[1])).isLessThanOrEqualTo(0);
        assertThat(bootstrap.headers().firstValue("Set-Cookie").orElseThrow())
                .contains("HttpOnly", "SameSite=Lax");
        String otherCsrf = get(second, "/__test-control/bootstrap").body().split(":")[0];
        assertThat(post(first, "/__test-control/start", "_csrf=" + csrf).statusCode()).isEqualTo(200);
        // Requests from two tabs share the same cookie store/HTTP session.
        var current = get(first, "/__test-control/view");
        assertThat(current.body()).isEqualTo("OWNER");
        assertThat(get(first, "/__test-control/view").body()).isEqualTo("OWNER");
        assertThat(get(second, "/__test-control/view").body()).isEqualTo("OTHER");
        String version = get(first, "/__test-control/form").body();
        assertThat(post(second, "/__test-control/start", "_csrf=" + otherCsrf).statusCode()).isEqualTo(409);
        // Even with the current form and a claimed owner, the caller comes from the cookie.
        assertThat(post(second, "/__test-control/post", "_csrf=" + otherCsrf + "&owner=first&" + version)
                .statusCode()).isEqualTo(409);
        clock.now = clock.now.plusSeconds(300);
        get(first, "/__test-control/view");
        assertThat(post(first, "/__test-control/post", version).statusCode()).isEqualTo(403);
        assertThat(post(first, "/__test-control/post", "_csrf=invalid&" + version).statusCode()).isEqualTo(403);
        var before = control.view(caller(probe.ownerSession));
        assertThat(before.lastUsedAt()).isEqualTo(Instant.parse("2026-12-07T00:00:00Z"));
        assertThat(before.generation()).isEqualTo(1);
        assertThat(post(first, "/__test-control/post", "_csrf=" + csrf + "&" + version).statusCode()).isEqualTo(200);
        var after = control.view(caller(probe.ownerSession));
        assertThat(after.lastUsedAt()).isEqualTo(clock.now);
        assertThat(after.generation()).isEqualTo(2);
        assertThat(post(first, "/__test-control/post", "_csrf=" + csrf + "&" + version).statusCode()).isEqualTo(409);
        assertThat(post(first, "/__test-control/end", "_csrf=" + csrf + "&boot=" + after.bootId() + "&generation=2")
                .statusCode()).isEqualTo(200);
        assertThat(get(first, "/__test-control/view").body()).isEqualTo("NONE");
        assertThat(post(second, "/__test-control/start", "_csrf=" + otherCsrf).statusCode()).isEqualTo(200);
        assertThat(get(first, "/__test-control/view").body()).isEqualTo("OTHER");
        // Real production paths still go through the STEP05-1 closed update gate.
        assertThat(post(first, "/session/start", "_csrf=" + csrf).statusCode()).isEqualTo(503);
        assertThat(get(first, "/startup").body()).contains("data-startup-state=").doesNotContain("READY");
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Probes {
        @Bean @org.springframework.context.annotation.Primary jp.hanaawase.web.lifecycle.ApplicationLifecycle unavailableLifecycle() throws Exception { return UnreadyLifecycleTestSupport.create("operation-session"); }
        @Bean @Primary TestClock testClock() { return new TestClock(); }
        @Bean ProbeController controlProbe(UpdateCoordinator coordinator) {
            return new ProbeController(coordinator);
        }

        @Bean @Order(0)
        SecurityFilterChain probeSecurity(HttpSecurity http) throws Exception {
            return http.securityMatcher("/__test-control/**")
                    .authorizeHttpRequests(a -> a.anyRequest().permitAll())
                    .csrf(Customizer.withDefaults())
                    .requestCache(c -> c.disable()).formLogin(c -> c.disable())
                    .httpBasic(c -> c.disable()).logout(c -> c.disable())
                    .exceptionHandling(e -> e.accessDeniedHandler((request, response, failure) -> response.sendError(403)))
                    .build();
        }
    }

    @RestController
    static class ProbeController {
        private final UpdateCoordinator control;
        private Revision revision;
        private jakarta.servlet.http.HttpSession ownerSession;

        ProbeController(UpdateCoordinator control) { this.control = control; }

        @GetMapping("/__test-control/bootstrap")
        String bootstrap(HttpServletRequest request) {
            String token = ((CsrfToken) request.getAttribute(CsrfToken.class.getName())).getToken();
            return token + ":" + request.getSession().getMaxInactiveInterval();
        }

        @PostMapping("/__test-control/start")
        String start(HttpServletRequest request) {
            control.start(caller(request.getSession()));
            ownerSession = request.getSession();
            return "started";
        }

        @GetMapping("/__test-control/view")
        String view(HttpServletRequest request) { return control.view(caller(request.getSession())).ownership().name(); }

        @GetMapping("/__test-control/form")
        String form(HttpServletRequest request) {
            return control.prepare(caller(request.getSession()), p -> {
                revision = p.newRevision();
                Version value = p.version(revision);
                return "boot=" + value.bootId() + "&generation=" + value.generation() + "&revision=" + value.revision();
            });
        }

        @PostMapping("/__test-control/post")
        String update(HttpServletRequest request, @RequestParam UUID boot,
                @RequestParam long generation, @RequestParam("revision") long expectedRevision) {
            return control.post(caller(request.getSession()), revision, new Version(boot, generation, expectedRevision),
                    () -> { }, u -> new Completion<>(CompletionKind.SUCCESS, "done")).value();
        }

        @PostMapping("/__test-control/end")
        String end(HttpServletRequest request, @RequestParam UUID boot, @RequestParam long generation) {
            control.end(caller(request.getSession()), new SessionVersion(boot, generation));
            return "ended";
        }
    }
}
