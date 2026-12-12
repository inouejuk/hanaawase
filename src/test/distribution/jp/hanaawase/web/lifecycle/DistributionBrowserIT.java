package jp.hanaawase.web.lifecycle;

import com.microsoft.playwright.*;
import java.net.URI;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.web.application.InputModels.*;
import jp.hanaawase.web.application.UpdateCoordinator;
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
                    if (WINDOWS) verifySetup(page, web.base());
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

    private static void verifySetup(Page page, String base) throws Exception {
        page.navigate(base + "/startup");
        page.getByText("プレイヤー一覧・試合開始へ").click();
        assertThat(page.getByText("このPCに保存した記録")).isVisible();
        assertThat(page.locator("#players")).containsText("プレイヤーがいません");
        page.getByText("操作を開始する").click();
        for (String name : List.of("一郎", "二郎", "三郎", "控え", "表示確認")) {
            page.getByText("プレイヤーを登録").click();
            page.locator("input[name=name]").fill(name);
            page.getByText("登録する", new Page.GetByTextOptions().setExact(true)).click();
            assertThat(page.locator("#players")).containsText(name);
        }
        verifySelectionAfterOtherTabDeactivatesPlayer(page, base);
        for (int id : List.of(3, 1, 2)) page.locator("[data-id='" + id + "'] .select-player").click();
        assertThat(page.locator("[data-id='4'] .select-player")).isDisabled();
        page.locator("#seats p").nth(1).getByRole(com.microsoft.playwright.options.AriaRole.BUTTON).click();
        assertThat(page.locator("#seats p").nth(1)).containsText("二郎");
        page.locator("#seats p").nth(1).getByRole(com.microsoft.playwright.options.AriaRole.BUTTON).click();
        for (int id : List.of(1, 2)) page.locator("[data-id='" + id + "'] .select-player").click();
        page.locator("[name=totalRounds]").selectOption("9");
        page.locator("#includeInactive").check();
        assertThat(page.locator("[name=includeInactive]")).hasValue("true");
        assertThat(page.locator("#seats p").first()).containsText("三郎");
        page.locator("[data-id='1'] button[value^=rename]").click();
        page.locator("input[name=name]").fill("   ");
        page.getByText("改名する").click();
        assertThat(page.locator("[role=alert]")).containsText("255");
        page.locator("input[name=name]").fill("一花");
        page.getByText("改名する").click();
        assertThat(page.locator("#seats p").nth(1)).containsText("一花");
        page.locator("[data-id='4'] button[value^=deactivate]").click();
        page.getByText("取り消して戻る").click();
        assertThat(page.locator("[data-id='4']")).containsText("有効");
        page.locator("[data-id='4'] button[value^=deactivate]").click();
        page.getByText("削除する", new Page.GetByTextOptions().setExact(true)).click();
        assertThat(page.locator("[data-id='4']")).containsText("無効化済み");
        for (int[] size : List.of(new int[]{768,800}, new int[]{1024,768}, new int[]{1280,800})) {
            page.setViewportSize(size[0],size[1]);
            org.assertj.core.api.Assertions.assertThat(page.evaluate("document.documentElement.scrollWidth <= innerWidth")).isEqualTo(true);
            org.assertj.core.api.Assertions.assertThat(page.locator("#start-game").boundingBox().height).isGreaterThanOrEqualTo(44);
            page.screenshot(new Page.ScreenshotOptions().setFullPage(true).setPath(report("s01-" + size[0] + ".png")));
        }
        page.locator("#start-game").click();
        // Losing the redirected GET must not repeat the committed POST.
        page.route("**/drafts/*/a", route -> route.fulfill(new Route.FulfillOptions().setStatus(503).setBody("fixture")));
        var accepted = page.waitForResponse(response -> response.url().equals(base + "/games")
                && response.request().method().equals("POST"), () -> page.getByText("試合を開始する").click());
        org.assertj.core.api.Assertions.assertThat(accepted.status()).isEqualTo(303);
        String destination = accepted.headers().get("location");
        page.unroute("**/drafts/*/a");
        page.navigate(URI.create(base).resolve(destination).toString());
        var replay = page.request().post(base + "/games", com.microsoft.playwright.options.RequestOptions.create()
                .setHeader("Content-Type", "application/x-www-form-urlencoded")
                .setData(accepted.request().postData()).setMaxRedirects(0));
        org.assertj.core.api.Assertions.assertThat(replay.status()).isEqualTo(303);
        org.assertj.core.api.Assertions.assertThat(replay.headers().get("location")).isEqualTo(destination);
        assertThat(page.locator("h1")).hasText("第1回戦");
        assertThat(page.locator("li").first()).containsText("三郎");
        assertThat(page.locator("main")).containsText("全9回戦");
        page.screenshot(new Page.ScreenshotOptions().setPath(report("s02.png")));
        verifyCardInput(page);
        page.getByText("プレイヤー一覧へ戻る").click();
        assertThat(page.locator("[data-id='1'] button[value^=rename]")).isDisabled();
        for (int id : List.of(1, 2, 3)) page.locator("[data-id='" + id + "'] .select-player").click();
        page.locator("#start-game").click();
        page.getByText("取り消して戻る").click();
        assertThat(page.getByText("第1回戦の入力状態に戻る")).isVisible();
        page.locator("#start-game").click();
        page.locator("[name=approved]").check();
        page.getByText("試合を開始する").click();
        assertThat(page.locator("main")).containsText("試合番号 2");
        page.getByText("プレイヤー一覧へ戻る").click();
        verifyProtectedPlayerPosts(page, base);
        page.locator("[name=approved]").check();
        page.getByText("操作セッションを終了する").click();
        assertThat(page.getByText("操作を開始する")).isVisible();
    }

    private static void verifyCardInput(Page page) throws Exception {
        String a = page.url();
        String root = a.substring(0, a.length() - 1);
        assertThat(page.locator(".round-actions button:disabled")).hasCount(4);
        assertThat(page.locator("main")).containsText("親 A");
        assertThat(page.locator("main")).containsText("入力中・未保存");
        assertThat(page.locator(".round > .card-note")).containsText("30分間");
        assertThat(page.locator("#selection .card-note")).containsText("全16役");
        org.assertj.core.api.Assertions.assertThat(page.request().get(root + "b").status()).isEqualTo(409);
        org.assertj.core.api.Assertions.assertThat(page.request().get(root + "c").status()).isEqualTo(409);
        String original = formData(page);
        checkPost(page, root, original.replaceFirst("_csrf=[^&]+", ""), "b", 403);
        checkPost(page, root, original.replace("cardIds=present", ""), "b", 400);
        checkPost(page, root, original.replace("from=a", "from=b"), "c", 409);
        checkPost(page, root, original + "&operationToken=wrong", "b", 400);
        checkPost(page, root, original + "&cCardIds=48", "b", 400);
        checkPost(page, root, original + "&cardIds=1%2C2", "b", 400);
        checkPost(page, root, original, "b", 409);
        page.navigate(a);
        verifyGrid(page);
        page.route("**/img/cards/03.png", Route::abort);
        page.reload();
        assertThat(page.locator("#image-status")).containsText("1月 松のカス（1）（札ID 3）");
        assertThat(page.locator("#advance")).isDisabled();
        page.locator(".card img").first().click();
        assertThat(page.locator("#selected-total")).hasText("1");
        page.unroute("**/img/cards/03.png");
        page.locator("#retry-images").click();
        assertThat(page.locator("#advance")).isEnabled();
        var first = page.locator(".card input").first();
        assertThat(first).isChecked();
        first.press("Space");
        assertThat(first).not().isChecked();
        first.press("Space");
        assertThat(first).isChecked();
        for (int i = 1; i <= 3; i++) {
            page.locator(".card").nth(i).click();
            assertThat(page.locator("#selected-total")).hasText(String.valueOf(i + 1));
            assertThat(page.locator(".month.odd")).hasCount((i + 1) % 2);
        }
        page.locator(".card").nth(3).click();
        page.locator("#advance").click();
        assertThat(page.locator("#summary")).isFocused();
        assertThat(page.locator("#summary a")).hasText("1月（3枚）");
        assertThat(page.locator("#month-1 .correction")).isVisible();
        page.locator("#summary a").click();
        assertThat(page.locator("#month-1")).isFocused();
        page.locator(".card").nth(2).click();
        assertThat(page.locator("#summary a")).hasCount(0);
        String stale = formData(page);
        page.locator("#advance").click();
        assertThat(page).hasURL(root + "b");
        verifyGrid(page);
        checkPost(page, root, stale, "b", 409);
        assertThat(page.locator(".card input:disabled")).hasCount(2);
        assertThat(page.locator(".card").first()).containsText("Aの札");
        var card = page.locator(".card img").first();
        card.scrollIntoViewIfNeeded();
        var bounds = card.boundingBox();
        page.mouse().click(bounds.x + bounds.width / 2, bounds.y + bounds.height / 2);
        assertThat(first).not().isChecked();
        assertThat(page.locator("#selected-total")).hasText("0");
        checkPost(page, root, formData(page) + "&cardIds=1&cardIds=3", "c", 400);
        page.reload();
        page.locator(".card").nth(4).click();
        page.locator("#advance").click();
        assertThat(page.locator("#summary a")).hasText("2月（1枚）");
        page.locator("button[value=a]").click();
        assertThat(page.locator(".card input:checked")).hasCount(2);
        page.locator(".card").nth(4).click();
        page.locator(".card").nth(5).click();
        page.locator("#advance").click();
        assertThat(page.locator("[role=alert]")).containsText("保留");
        org.assertj.core.api.Assertions.assertThat(page.request().get(root + "b").status()).isEqualTo(409);
        page.locator(".card").nth(4).click();
        page.locator(".card").nth(5).click();
        page.locator("#advance").click();
        assertThat(page.locator(".card input").nth(4)).isChecked();
        page.locator(".card").nth(5).click();
        page.screenshot(new Page.ScreenshotOptions().setFullPage(true).setPath(report("s03-selected.png")));
        page.locator("#advance").click();
        assertThat(page).hasURL(root + "c");
        assertThat(page.locator("#remaining")).containsText("44枚");
        assertThat(page.locator("#remaining p").last()).containsText("3・4・7・8");
        assertThat(page.locator("#remaining p").last()).containsText("47・48");
        assertThat(page.locator("form")).hasCount(0);
        page.navigate(a);
    }

    private static String formData(Page page) {
        return (String) page.locator("#selection").evaluate("form => new URLSearchParams(new FormData(form)).toString()");
    }

    /** Test-only EDIT seed. No production edit-start URL is exposed. */
    @Test void editBrowserUsesTheSameInputWithoutNormalNavigation() throws Exception {
        if (!WINDOWS) return; // Formal READY requires the Windows provider.
        var fixture = new WebReadinessIntegrationTest();
        fixture.setup();
        SqliteDatabase.initialize(fixture.db, ROOT);
        var cli = new GameService(fixture.db);
        for (String name : List.of("甲", "乙", "丙")) cli.registerPlayer(name);
        var players = List.of(1L, 2L, 3L);
        cli.startGame(6, players);
        var before = Files.readAllBytes(fixture.db);
        var temp = Files.createDirectory(fixture.root.resolve("browser-tmp")).toString();
        try (var web = fixture.new Web(new ApplicationLifecycle(fixture.home, fixture.db.toString()));
             var playwright = Playwright.create(new Playwright.CreateOptions()
                     .setEnv(Map.of("TEMP", temp, "TMP", temp, "TMPDIR", temp)));
             var browser = playwright.chromium().launch(new BrowserType.LaunchOptions()
                     .setArgs(List.of("--disable-background-networking", "--proxy-server=http://127.0.0.1:1")));
             var context = browser.newContext()) {
            web.await("READY");
            String base = "http://127.0.0.1:" + web.port;
            Page page = context.newPage();
            page.navigate(base + "/__readiness_csrf");
            var owner = UpdateCoordinator.caller(web.probe().session);
            var service = web.service();
            service.coordinator().start(owner);
            var start = service.prepareAction(owner, Action.START_EDIT, Target.round(1, 2));
            var seed = new DraftSeed(1, 2, 6, new Input(players, List.of(), List.of(), null, Stage.NEW, null, true),
                    new BaseSnapshot("a".repeat(64)), new ReturnContext(Screen.S10, null, 1L, 2, 0));
            var id = service.submit(owner, start, Action.START_EDIT, null, new byte[0], command ->
                    new UpdateCoordinator.Completion<>(UpdateCoordinator.CompletionKind.SUCCESS,
                            service.drafts().createEdit(command.update(), null, () -> seed))).value();
            String root = base + "/drafts/" + id + "/";
            page.navigate(root + "a");
            assertThat(page.locator("h1")).hasText("第2回戦を修正中");
            assertThat(page.locator("main")).containsText("親 B");
            assertThat(page.locator(".round-actions, button[value=setup]")).hasCount(0);
            assertThat(page.getByText("修正を取り消す")).isDisabled();
            try (var second = browser.newContext()) {
                var other = second.newPage();
                other.navigate(base + "/__readiness_csrf");
                String token = other.locator("body").innerText().trim();
                checkPost(other, root, formData(page).replaceFirst("_csrf=[^&]+", "_csrf=" + token), "b", 409);
            }
            checkPost(page, root, formData(page) + "&cardIds=1&cardIds=5", "b", 303);
            page.reload();
            assertThat(page.locator("#summary a")).hasCount(2);
            assertThat(page.locator(".card input:checked")).hasCount(2);
            page.locator(".card input:checked").first().press("Space");
            page.locator(".card input:checked").first().press("Space");
            page.route("**/img/cards/48.png", Route::abort);
            page.locator("#advance").click();
            assertThat(page).hasURL(root + "b");
            assertThat(page.locator("#image-status")).containsText("札ID 48");
            assertThat(page.locator("#advance")).isDisabled();
            page.unroute("**/img/cards/48.png");
            page.locator("#retry-images").click();
            assertThat(page.locator("#advance")).isEnabled();
            page.screenshot(new Page.ScreenshotOptions().setPath(report("s03-edit.png")));
            page.locator("#advance").click();
            assertThat(page.locator("#remaining")).containsText("48枚");
            org.assertj.core.api.Assertions.assertThat(service.view(owner).inputs().edit().data().input().stage())
                    .isEqualTo(Stage.B_VALID);
        }
        org.assertj.core.api.Assertions.assertThat(Files.readAllBytes(fixture.db)).isEqualTo(before);
    }

    private static void checkPost(Page page, String root, String body, String to, int expected) {
        var response = page.request().post(root + "selection", com.microsoft.playwright.options.RequestOptions.create()
                .setHeader("Content-Type", "application/x-www-form-urlencoded")
                .setData(body + "&to=" + to).setMaxRedirects(0));
        org.assertj.core.api.Assertions.assertThat(response.status()).isEqualTo(expected);
    }

    private static void verifyGrid(Page page) throws Exception {
        assertThat(page.locator("#advance")).isEnabled();
        assertThat(page.locator(".month")).hasCount(12);
        var expected = Files.readAllLines(ROOT.resolve("hanafuda_cards.csv")).stream().skip(1).map(row -> {
            var fields = row.split(",");
            return fields[0] + " " + fields[1] + "月 " + fields[2] + "（札ID " + fields[0] + "） /img/" + fields[5];
        }).toList();
        var actual = page.locator(".card").evaluateAll("""
                cards => cards.map(label => {
                  const img = label.querySelector('img');
                  if (!(img.complete && img.naturalWidth > 0)) throw Error('missing image');
                  return label.querySelector('input').value + ' ' + img.alt + ' ' + img.getAttribute('src');
                })
                """);
        org.assertj.core.api.Assertions.assertThat(actual).isEqualTo(expected);
        for (int width : List.of(768, 1024, 1280)) {
            page.setViewportSize(width, 800);
            org.assertj.core.api.Assertions.assertThat(page.evaluate("""
                    document.documentElement.scrollWidth <= innerWidth &&
                    [...document.querySelectorAll('.month')].every(month => {
                      const cards = [...month.querySelectorAll('.card')];
                      return cards.length === 4 && cards.every(card => card.offsetTop === cards[0].offsetTop
                        && card.offsetWidth >= 44 && card.offsetHeight >= 44);
                    })
                    """)).isEqualTo(true);
        }
    }

    private static void verifySelectionAfterOtherTabDeactivatesPlayer(Page page, String base) {
        page.locator("#includeInactive").check();
        assertThat(page.locator("[name=includeInactive]")).hasValue("true");
        for (int id : List.of(3, 5, 1)) page.locator("[data-id='" + id + "'] .select-player").click();
        page.locator("[name=totalRounds]").selectOption("6");
        var other = page.context().newPage();
        try {
            other.navigate(base + "/");
            other.locator("button[value='deactivate/5']").click();
            other.getByText("削除する", new Page.GetByTextOptions().setExact(true)).click();
            assertThat(other.locator("#players")).isVisible();
            assertThat(other.locator("[data-id='5']")).hasCount(0);
        } finally {
            other.close();
        }
        page.locator("#includeInactive").uncheck();
        assertThat(page.locator("[name=includeInactive]")).hasValue("false");
        assertThat(page.locator("#seats p").nth(1)).containsText("表示確認（#5） 使用不可");
        assertThat(page.locator("#seats p").nth(2)).containsText("一郎");
        assertThat(page.locator("[name=totalRounds]")).hasValue("6");
        assertThat(page.locator("#start-game")).isDisabled();
        var stale = page.waitForResponse(response -> response.url().equals(base + "/session/setup"),
                () -> page.getByText("プレイヤーを登録").click());
        org.assertj.core.api.Assertions.assertThat(stale.status()).isEqualTo(409);
        page.navigate(base + "/");
    }

    private static void verifyProtectedPlayerPosts(Page page, String base) {
        for (String action : List.of("rename", "deactivate")) {
            var protectedButton = page.locator("button[value='" + action + "/1']");
            assertThat(protectedButton).isDisabled();
            // Exercise the server with the session's real CSRF token and current confirmation form.
            protectedButton.evaluate("button => { button.disabled = false; button.form.requestSubmit(button); }");
            var form = page.locator("form[data-operation]");
            assertThat(form).isVisible();
            if (action.equals("rename")) page.locator("[name=name]").fill("所属中の変更");
            var rejected = page.request().post(base + "/players/1/" + action,
                    com.microsoft.playwright.options.RequestOptions.create()
                            .setHeader("Content-Type", "application/x-www-form-urlencoded")
                            .setData((String) form.evaluate("form => new URLSearchParams(new FormData(form)).toString()"))
                            .setMaxRedirects(0));
            org.assertj.core.api.Assertions.assertThat(rejected.status()).isEqualTo(409);
            org.assertj.core.api.Assertions.assertThat(rejected.text()).contains("E21", "[1, 2]");
            page.navigate(base + "/");
            assertThat(page.locator("[data-id='1'] h3")).containsText("一花");
        }
    }
}
