package jp.hanaawase.web.lifecycle;

import com.microsoft.playwright.*;
import java.net.URI;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static jp.hanaawase.web.lifecycle.PackagedApplication.*;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DistributionBrowserIT {
    @Test void emptyProfileRendersS00AndResourcesAndReportsStoppedServer() throws Exception {
        var work = work("browser");
        var home = home(work, "home");
        var jar = stage(work, JAR);
        var seen = new ArrayList<String>();
        var external = new ArrayList<String>();
        var temp = Files.createDirectory(work.resolve("browser-tmp")).toString();
        try (var playwright = Playwright.create(new Playwright.CreateOptions()
                .setEnv(Map.of("TEMP", temp, "TMP", temp, "TMPDIR", temp)));
             var browser = playwright.chromium().launch(new BrowserType.LaunchOptions()
                     .setArgs(List.of("--disable-background-networking", "--proxy-server=http://127.0.0.1:1")));
             var context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1024, 768)
                     .setServiceWorkers(com.microsoft.playwright.options.ServiceWorkerPolicy.BLOCK))) {
            org.assertj.core.api.Assertions.assertThat(browser.version()).isEqualTo("145.0.7632.6");
            Files.writeString(report("browser-version.txt"), "Playwright 1.58.0, Chromium " + browser.version() + "\n");
            context.tracing().start(new Tracing.StartOptions().setScreenshots(true).setSnapshots(true));
            Page page = context.newPage();
            boolean passed = false;
            try {
                String startupStatusUrl;
                try (var web = new PackagedApplication("browser-web", work, home, jar, 0)) {
                    startupStatusUrl = web.base() + "/startup/status";
                    context.route("**/*", route -> {
                        var uri = URI.create(route.request().url());
                        if (route.request().url().startsWith(web.base() + "/")) {
                            seen.add(uri.getPath());
                            route.resume();
                        } else {
                            external.add(uri.getScheme() + "://" + uri.getAuthority());
                            route.abort();
                        }
                    });
                    String state = WINDOWS ? "READY" : "FAILED";
                    web.await(state);
                    page.navigate(web.base() + "/startup");
                    assertThat(page.locator("h1")).hasText("花合わせの起動状態");
                    assertThat(page.locator("[data-startup-state]")).hasAttribute("data-startup-state", state);
                    assertThat(page.getByText("現在の利用範囲")).isVisible();
                    page.getByRole(com.microsoft.playwright.options.AriaRole.LINK,
                            new Page.GetByRoleOptions().setName("状態を確認する")).click();
                    assertThat(page.locator("[data-startup-state]")).hasAttribute("data-startup-state", state);
                    var resource = page.waitForResponse(response -> response.url().endsWith("/img/cards/01.png"),
                            () -> page.navigate(web.base() + "/img/cards/01.png"));
                    org.assertj.core.api.Assertions.assertThat(resource.ok()).isTrue();
                    org.assertj.core.api.Assertions.assertThat(resource.headers().get("content-type")).startsWith("image/png");
                    page.navigate(web.base() + "/players");
                    assertThat(page).hasURL(web.base() + "/startup");
                    page.getByText("札画像の出典・ライセンス").click();
                    assertThat(page.getByText("CC BY-SA 4.0")).isVisible();
                    page.getByText("起動状態へ戻る").click();
                    assertThat(page.getByText("接続できない場合（E14）", new Page.GetByTextOptions().setExact(false)))
                            .isVisible();
                    page.screenshot(new Page.ScreenshotOptions().setPath(report("s00-" + state + ".png")));
                    if (!WINDOWS) org.assertj.core.api.Assertions.assertThat(database(home)).doesNotExist();
                }
                assertThatThrownBy(() -> page.navigate(startupStatusUrl)).isInstanceOf(PlaywrightException.class)
                        .hasMessageContaining("ERR_CONNECTION_REFUSED");
                org.assertj.core.api.Assertions.assertThat(seen).contains("/startup", "/startup/status",
                        "/css/common.css", "/img/cards/01.png", "/card-credits.html");
                org.assertj.core.api.Assertions.assertThat(external).isEmpty();
                passed = true;
            } finally {
                Files.write(report("browser-network.txt"), List.of("Loopback paths: " + seen, "External requests: " + external));
                if (!passed) {
                    try {
                        page.screenshot(new Page.ScreenshotOptions().setPath(report("browser-failure.png")));
                    } finally {
                        context.tracing().stop(new Tracing.StopOptions().setPath(report("browser-trace.zip")));
                    }
                } else {
                    context.tracing().stop();
                }
            }
        }
    }
}
