package jp.hanaawase.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import jp.hanaawase.web.lifecycle.ApplicationLifecycle;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import static org.assertj.core.api.Assertions.assertThat;

/** Real HTTP, Servlet error dispatch, Security and Thymeleaf; no DB or business fixtures. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        classes = {WebApplication.class, WebFoundationTest.Probes.class})
class WebFoundationTest {
    @LocalServerPort
    int port;

    private HttpClient browser() {
        return HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
                .connectTimeout(Duration.ofSeconds(5)).build();
    }

    private HttpResponse<String> get(HttpClient client, String path) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(HttpClient client, String path, String body) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .timeout(Duration.ofSeconds(10)).POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void failedStartupAndStatusNeverClaimReady() throws Exception {
        for (String path : new String[]{"/startup", "/startup/status"}) {
            var client = browser();
            var result = get(client, path);
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(15);
            while (!result.body().contains("data-startup-state=\"FAILED\"") && System.nanoTime() < deadline) result = get(client, path);
            assertThat(result.statusCode()).isEqualTo(200);
            assertThat(result.body()).contains("S00", "data-startup-state=\"FAILED\"", "利用履歴を確認できません", "/css/common.css")
                    .doesNotContain("READY", "<form", "<script", "https://", "http://");
            assertThat(result.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        }
    }

    @Test
    void businessGetsReturnToStartup() throws Exception {
        for (String path : new String[]{"/", "/games", "/games/1/history", "/players/1/stats", "/drafts/old", "/session/start"}) {
            var result = get(browser(), path);
            assertThat(result.statusCode()).isEqualTo(302);
            assertThat(result.headers().firstValue("Location").orElse("")).endsWith("/startup");
        }
    }

    @Test
    void localCssAndUnknownUrl() throws Exception {
        var css = get(browser(), "/css/common.css");
        assertThat(css.statusCode()).isEqualTo(200);
        assertThat(css.body()).contains("min-height: 44px", "focus-visible").doesNotContain("@import", "url(");
        var unknown = get(browser(), "/unknown-screen");
        assertThat(unknown.statusCode()).isEqualTo(404);
        assertThat(unknown.body()).contains("見つかりません", "起動画面へ戻る");
        assertThat(get(browser(), "/login").statusCode()).isEqualTo(404);
    }

    @Test
    void csrfMissingAndInvalidRejectedBeforeUnavailableUpdates() throws Exception {
        var client = browser();
        String token = get(client, "/__test/form").body();
        for (String path : new String[]{"/players", "/games", "/session/start", "/drafts/old/save", "/startup"}) {
            assertThat(post(client, path, "").statusCode()).isEqualTo(403);
            assertThat(post(client, path, "_csrf=invalid").statusCode()).isEqualTo(403);
            // Valid CSRF is not business authorization or a readiness result.
            var closed = post(client, path, "_csrf=" + token);
            assertThat(closed.statusCode()).isEqualTo(503);
            assertThat(closed.body()).contains("DBの準備が完了していない");
        }
    }

    @Test
    void httpSessionCookieAndCsrfAreBrowserBound() throws Exception {
        var first = browser();
        var form = get(first, "/__test/form");
        String cookie = form.headers().firstValue("Set-Cookie").orElseThrow();
        assertThat(cookie).contains("HttpOnly", "SameSite=Lax").doesNotContain("Secure");
        assertThat(post(first, "/games", "_csrf=" + form.body()).statusCode()).isEqualTo(503);
        assertThat(post(browser(), "/games", "_csrf=" + form.body()).statusCode()).isEqualTo(403);
        assertThat(get(first, "/__test/session").body()).isEqualTo("shared");
        assertThat(get(browser(), "/__test/session").body()).isEqualTo("separate");
        assertThat(get(first, "/startup;jsessionid=fake").statusCode()).isEqualTo(400);
    }

    @Test
    void commonErrorsUseOnlyFixedSafeText() throws Exception {
        for (int status : new int[]{400, 403, 404, 409, 503, 500}) {
            var result = get(browser(), "/__test/error/" + status);
            assertThat(result.statusCode()).isEqualTo(status);
            assertThat(result.body()).contains("操作を完了できません", String.valueOf(status), "起動画面へ戻る")
                    .doesNotContain("SELECT", "sensitive-marker", "Exception", "__test", "JSESSIONID");
        }
    }

    @Test
    void foreignOriginsAreRejected() throws Exception {
        var result = browser().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/startup"))
                .header("Origin", "http://example.invalid").build(), HttpResponse.BodyHandlers.ofString());
        assertThat(result.statusCode()).isEqualTo(403);
        assertThat(result.headers().firstValue("Access-Control-Allow-Origin")).isEmpty();
    }

    @Test
    void foreignHostIsRejectedEvenOverLoopback() throws Exception {
        try (var socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(5000);
            socket.getOutputStream().write(("GET /startup HTTP/1.1\r\nHost: example.invalid\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            String response = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(response).startsWith("HTTP/1.1 400").contains("入力内容を確認");
        }
    }

    @Test
    void mvcExceptionsAreSanitizedAndKeepHttpStatus() throws Exception {
        var invalid = get(browser(), "/__test/error/not-a-number");
        assertThat(invalid.statusCode()).isEqualTo(400);
        var failed = get(browser(), "/__test/failure");
        assertThat(failed.statusCode()).isEqualTo(500);
        assertThat(failed.body()).doesNotContain("SELECT", "sensitive-marker", "Exception");
    }

    @Test
    void allUnsafeHttpMethodsRequireCsrfAndRemainClosed() throws Exception {
        var client = browser();
        String token = get(client, "/__test/form").body();
        for (String method : new String[]{"PUT", "PATCH", "DELETE"}) {
            for (boolean valid : new boolean[]{false, true}) {
                var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/games"))
                        .method(method, HttpRequest.BodyPublishers.noBody());
                if (valid) request.header("X-CSRF-TOKEN", token);
                assertThat(client.send(request.build(), HttpResponse.BodyHandlers.ofString()).statusCode())
                        .isEqualTo(valid ? 503 : 403);
            }
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Probes {
        @Bean
        @org.springframework.context.annotation.Primary
        ApplicationLifecycle foundationLifecycle() throws Exception {
            var parent = java.nio.file.Path.of("build/phase2-verification/step05-4-D/foundation").toAbsolutePath();
            java.nio.file.Files.createDirectories(parent);
            var home = java.nio.file.Files.createTempDirectory(parent, "home-");
            java.nio.file.Files.createDirectory(home.resolve(".hanaawase"));
            return new ApplicationLifecycle(home, null);
        }
        @Bean
        ProbeController probeController() { return new ProbeController(); }
    }

    /** Test-only endpoints never enter the application artifact. */
    @RestController
    static class ProbeController {
        @GetMapping("/__test/form")
        String form(HttpServletRequest request, CsrfToken csrf) {
            request.getSession().setAttribute("probe", "shared");
            return csrf.getToken();
        }

        @GetMapping("/__test/session")
        String session(HttpServletRequest request) {
            return request.getSession(false) != null && request.getSession(false).getAttribute("probe") != null
                    ? "shared" : "separate";
        }

        @GetMapping("/__test/error/{status}")
        void error(@PathVariable int status, HttpServletResponse response) throws Exception {
            response.sendError(status, "SELECT sensitive-marker Exception");
        }

        @GetMapping("/__test/failure")
        String failure() {
            throw new IllegalStateException("SELECT sensitive-marker Exception");
        }
    }
}
