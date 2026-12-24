package jp.hanaawase.web.lifecycle;

import com.microsoft.playwright.*;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.GameSnapshot;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.scoring.ScoreModels.PlayerCards;
import jp.hanaawase.scoring.ScoreModels.RoundInput;
import jp.hanaawase.web.application.InputModels.*;
import jp.hanaawase.web.application.RoundCommitService;
import jp.hanaawase.web.application.RoundDraftService;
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
                    assertThat(page).hasTitle("起動準備 | 花札｜花札の得点と記録");
                    assertThat(page.locator(".site-header")).hasText("花札 花札の得点と記録");
                    assertThat(page.locator("h1")).hasText("花札の起動状態");
                    assertThat(page.locator("[data-startup-state]")).hasAttribute("data-startup-state", state);
                    assertThat(page.getByText("現在の利用範囲")).isVisible();
                    page.getByRole(com.microsoft.playwright.options.AriaRole.LINK,
                            new Page.GetByRoleOptions().setName("状態を確認する")).click();
                    assertThat(page.locator("[data-startup-state]")).hasAttribute("data-startup-state", state);
                    var resource = page.waitForResponse(response -> response.url().endsWith("/img/cards/01.png"),
                            () -> page.navigate(web.base() + "/img/cards/01.png"));
                    org.assertj.core.api.Assertions.assertThat(resource.ok()).isTrue();
                    org.assertj.core.api.Assertions.assertThat(resource.headers().get("content-type")).startsWith("image/png");
                    if (WINDOWS) verifySetup(page, web.base(), database(home));
                    page.navigate(web.base() + "/players");
                    assertThat(page).hasURL(web.base() + "/startup");
                    page.getByText("札画像の出典・ライセンス").click();
                    assertThat(page).hasTitle("札画像の出典・ライセンス | 花札｜花札の得点と記録");
                    assertThat(page.getByText("CC BY-SA 4.0")).isVisible();
                    page.getByText("起動状態へ戻る").click();
                    assertThat(page.getByText("接続できない場合（E14）", new Page.GetByTextOptions().setExact(false)))
                            .isVisible();
                    page.screenshot(new Page.ScreenshotOptions().setPath(report("s00-" + state + ".png")));
                    if (!WINDOWS) org.assertj.core.api.Assertions.assertThat(database(home)).doesNotExist();
                }
                assertThatThrownBy(() -> page.navigate(startupStatusUrl)).isInstanceOf(PlaywrightException.class)
                        .hasMessageContaining("ERR_CONNECTION_REFUSED");
                if (WINDOWS) {
                    // The fixture has finished all five allocations and stopped the application.
                    var counts = new SqliteDatabase(database(home)).transaction(false, connection -> {
                        try (var statement = connection.createStatement();
                             var rows = statement.executeQuery("""
                                     SELECT (SELECT COUNT(*) FROM games), (SELECT COUNT(*) FROM rounds),
                                         (SELECT COUNT(*) FROM round_results), (SELECT COUNT(*) FROM captured_cards),
                                         (SELECT COUNT(*) FROM round_yaku_results)
                                     """)) {
                            org.assertj.core.api.Assertions.assertThat(rows.next()).isTrue();
                            return List.of(rows.getInt(1), rows.getInt(2), rows.getInt(3), rows.getInt(4), rows.getInt(5));
                        }
                    });
                    org.assertj.core.api.Assertions.assertThat(counts).containsExactly(7, 0, 0, 0, 0);
                    Files.writeString(report("browser-round-counts.txt"),
                            "games, rounds, round_results, captured_cards, round_yaku_results: " + counts + "\n");
                }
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

    private static void verifySetup(Page page, String base, Path db) throws Exception {
        page.navigate(base + "/startup");
        page.getByText("プレイヤー一覧・試合開始へ").click();
        assertThat(page).hasTitle("プレイヤー一覧・試合開始 | 花札｜花札の得点と記録");
        assertThat(page.getByText("このPCに保存した記録")).isVisible();
        assertThat(page.locator("#players")).containsText("プレイヤーがいません");
        page.getByText("操作を開始する").click();
        for (String name : List.of("一郎", "二郎", "三郎", "控え", "表示確認")) {
            page.getByText("プレイヤーを登録").click();
            if (name.equals("一郎")) {
                var register = page.locator("form[data-operation] button");
                assertThat(register).hasText("登録する");
                register.click(); // Required name missing. Native validation must leave the form usable.
                assertThat(register).isEnabled();
                assertThat(page.locator("form[aria-busy=true], .submit-progress:visible")).hasCount(0);
                page.locator("input[name=name]").fill(name);
                submitOnce(page, register, "登録中です。");
            } else {
                page.locator("input[name=name]").fill(name);
                page.getByText("登録する", new Page.GetByTextOptions().setExact(true)).click();
            }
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
        page.locator("[data-id='4'] .stats-link").press("Enter");
        verifyStats(page, 0, "0点", null);
        assertThat(page.locator("#participation")).containsText("参加した試合はありません");
        String back = base + "/?includeInactive=true";
        page.route(back, route -> route.fulfill(new Route.FulfillOptions().setStatus(503).setBody("fixture")));
        page.locator("#stats-back").press("Enter");
        assertThat(page.locator("#return-error")).containsText("選択は保持しています");
        page.unroute(back);
        page.locator("#stats-back").press("Enter");
        assertThat(page.locator("#includeInactive")).isChecked();
        assertThat(page.locator("[name=totalRounds]")).hasValue("9");
        assertThat(page.locator("#seats p")).hasText(new java.util.regex.Pattern[]{
                java.util.regex.Pattern.compile("A.*三郎"), java.util.regex.Pattern.compile("B.*一郎"),
                java.util.regex.Pattern.compile("C.*二郎")});
        page.locator("[data-id='1'] button[value^=rename]").click();
        page.locator("input[name=name]").fill("   ");
        page.getByText("改名する").click();
        assertThat(page.locator("[role=alert]")).containsText("255");
        page.getByText("取り消して戻る").click();
        assertThat(page.locator("[name=totalRounds]")).hasValue("9");
        assertThat(page.locator("#seats p").nth(1)).containsText("一郎");
        page.locator("[data-id='1'] button[value^=deactivate]").click();
        page.getByText("取り消して戻る").click();
        assertThat(page.locator("[name=totalRounds]")).hasValue("9");
        assertThat(page.locator("#seats p").nth(1)).containsText("一郎");
        page.locator("[data-id='1'] button[value^=rename]").click();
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
        var before = Files.readAllBytes(db);
        verifyCardInput(page);
        org.assertj.core.api.Assertions.assertThat(Files.readAllBytes(db)).isEqualTo(before);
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
        for (String fixture : List.of("ALL-A", "ALL-B", "ALL-C", "SPLIT", "Q"))
            verifyAllocation(page, base, db, fixture);
    }

    // Inspect and repeat synchronously, before navigation can replace the submitted form.
    private static Response submitOnce(Page page, Locator button, String message) {
        assertThat(button).isEnabled();
        String action = (String) button.evaluate("b => b.form.action");
        var submissions = new ArrayList<Request>();
        page.route(action, route -> {
            submissions.add(route.request());
            route.resume();
        });
        try {
            var accepted = page.waitForResponse(action, () -> button.evaluate("""
                    (button, message) => {
                      const form = button.form;
                      let submissions = 0;
                      form.addEventListener('formdata', () => submissions++);
                      button.click();
                      if (!button.disabled || !form.matches('[aria-busy=true]'))
                        throw Error('submitter was not locked immediately');
                      const status = document.querySelector('.submit-progress[role=status]');
                      if (!status?.checkVisibility() || !status.textContent.includes(message))
                        throw Error('missing visible progress message');
                      if (getComputedStyle(status, '::before').animationName === 'none')
                        throw Error('missing progress animation');
                      button.click();
                      form.requestSubmit();
                      if (submissions !== 1 || !button.disabled)
                        throw Error('repeated submit was not blocked');
                    }
                    """, message));
            org.assertj.core.api.Assertions.assertThat(submissions).hasSize(1);
            org.assertj.core.api.Assertions.assertThat(accepted.request().method()).isEqualTo("POST");
            org.assertj.core.api.Assertions.assertThat(accepted.status()).isEqualTo(303);
            return accepted;
        } finally {
            page.unroute(action);
        }
    }

    private static void verifyCardInput(Page page) throws Exception {
        String a = page.url();
        String root = a.substring(0, a.length() - 1);
        verifyRoundActions(page, false);
        assertThat(page.locator("main")).containsText("親 A");
        assertThat(page.locator("main")).containsText("入力中・未保存");
        assertThat(page.locator(".round > .card-note")).containsText("30分間");
        assertThat(page.locator("#selection .card-note")).containsText("全16役");
        org.assertj.core.api.Assertions.assertThat(page.request().get(root + "b").status()).isEqualTo(409);
        org.assertj.core.api.Assertions.assertThat(page.request().get(root + "c").status()).isEqualTo(409);
        org.assertj.core.api.Assertions.assertThat(page.request().get(root + "confirm").status()).isEqualTo(409);
        String original = formData(page);
        org.assertj.core.api.Assertions.assertThat(postStatus(page, root + "confirm-c",
                original.replace("from=a", "confirmed=yes").replace("cardIds=present", "operationToken=wrong")))
                .isEqualTo(409);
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
        verifyMonthlyToggle(page);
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
        assertThat(page.locator("#advance")).isEnabled();
        assertThat(page.locator("form[aria-busy=true], .submit-progress:visible")).hasCount(0);
        assertThat(page.locator("#summary a")).hasText("1月（3枚）");
        assertThat(page.locator("#month-1 .correction")).isVisible();
        page.locator("#summary a").click();
        assertThat(page.locator("#month-1")).isFocused();
        page.locator(".card").nth(2).click();
        assertThat(page.locator("#summary a")).hasCount(0);
        String stale = formData(page);
        var selection = submitOnce(page, page.locator("#advance"), "処理中です。");
        org.assertj.core.api.Assertions.assertThat(selection.request().postData().split("&")).containsOnlyOnce("to=b");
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
        verifyMonthlyToggle(page);
        checkPost(page, root, formData(page) + "&cardIds=1&cardIds=3", "c", 400);
        page.reload();
        page.locator(".card").nth(4).click();
        page.locator("#advance").click();
        assertThat(page.locator("#summary a")).hasText("2月（1枚）");
        page.locator("button[value=setup]").click();
        page.locator("[data-id='1'] a[href*='/stats']").press("Enter");
        verifyStats(page, 0, "0点", null);
        assertThat(page.locator("#participation tr[data-game='1']")).containsText("担当なし");
        page.locator("#stats-back").press("Enter");
        page.getByText("第1回戦の入力状態に戻る").click();
        assertThat(page).hasURL(a);
        page.locator("#advance").click();
        assertThat(page).hasURL(root + "b");
        assertThat(page.locator("#summary a")).hasText("2月（1枚）");
        assertThat(page.locator(".card input").nth(4)).isChecked();
        page.locator("button[value=a]").click();
        assertThat(page.locator(".card input:checked")).hasCount(2);
        page.locator(".card").nth(4).click();
        page.locator(".card").nth(5).click();
        page.locator("#advance").click();
        assertThat(page.locator("[role=alert]")).containsText("保留");
        org.assertj.core.api.Assertions.assertThat(page.request().get(root + "b").status()).isEqualTo(409);
        page.locator("#impact [href$='#advance']").click();
        assertThat(page.locator(".card input:checked")).hasCount(4);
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
        assertThat(page.locator("#remaining form")).hasCount(0);
        assertThat(page.locator("#confirm-c input:not([type=hidden]), [name=cardIds]")).hasCount(0);
        verifyCorrections(page, root);
        page.getByText("Cの確認に戻る").click();
        page.getByText("Aを訂正").click();
        assertThat(page).hasURL(a);
    }

    private static String formData(Page page) {
        return formData(page, "#selection");
    }

    private static String formData(Page page, String selector) {
        return (String) page.locator(selector).evaluate("form => new URLSearchParams(new FormData(form)).toString()");
    }

    private static void verifyCorrections(Page page, String root) throws Exception {
        String confirm = root + "confirm-c";
        String review = root + "confirm";
        org.assertj.core.api.Assertions.assertThat(page.request().get(review).status()).isEqualTo(409);
        verifyImageRetry(page, "#advance");
        String body = formData(page, "#confirm-c") + "&confirmed=yes";
        org.assertj.core.api.Assertions.assertThat(postStatus(page, confirm, body.replaceFirst("_csrf=[^&]+", "")))
                .isEqualTo(403);
        org.assertj.core.api.Assertions.assertThat(postStatus(page, confirm, body.replaceFirst("operationToken=[^&]+", "")))
                .isEqualTo(400);
        org.assertj.core.api.Assertions.assertThat(postStatus(page, confirm,
                body.replaceFirst("operationToken=[^&]+", "operationToken=wrong"))).isEqualTo(409);
        org.assertj.core.api.Assertions.assertThat(postStatus(page, confirm, body + "&cCardIds=1")).isEqualTo(400);
        // The route now exists. Neither a missing CSRF token nor the C confirmation form can save.
        org.assertj.core.api.Assertions.assertThat(postStatus(page, root + "commit",
                body.replaceFirst("_csrf=[^&]+", ""))).isEqualTo(403);
        org.assertj.core.api.Assertions.assertThat(postStatus(page, root + "commit", body)).isEqualTo(409);
        page.locator("#advance").click();
        assertThat(page).hasURL(review);
        verifyImageRetry(page, "#commit");
        assertThat(page.locator("#commit")).isEnabled();
        org.assertj.core.api.Assertions.assertThat(postStatus(page, confirm, body)).isEqualTo(409);

        // M1. A picks 5 and 7, leaving only card 6 from B's pair. Cancel before applying.
        page.getByText("Aを編集").click();
        checkPost(page, root, formData(page) + "&cardIds=49&cardIds=49", "b", 400);
        org.assertj.core.api.Assertions.assertThat(page.request().get(review).status()).isEqualTo(409);
        page.reload();
        assertThat(page.locator("#selection [role=alert]")).containsText("[1, 2, 49, 49]");
        assertThat(page.locator("#selection input:checked")).hasCount(2);
        page.locator(".card").nth(4).click();
        page.locator(".card").nth(6).click();
        page.locator("#advance").click();
        verifyCards(page, "#added-a", List.of(5, 7));
        verifyCards(page, "#removed-b", List.of(5));
        verifyCards(page, "#kept-b", List.of(6));
        assertThat(page.locator("#impact")).containsText("再確認");
        page.screenshot(new Page.ScreenshotOptions().setFullPage(true).setPath(report("d04-m1.png")));
        String pending = formData(page, "#impact");
        checkPost(page, root, pending.replaceFirst("_csrf=[^&]+", ""), "approve", 403);
        checkPost(page, root, pending.replaceFirst("approval=[^&]+", "approval=wrong"), "approve", 409);
        checkPost(page, root, pending + "&cardIds=5", "approve", 400);
        checkPost(page, root, pending + "&removedB=6", "approve", 400);
        page.locator("#impact [href$='#advance']").click();
        assertThat(page.locator("#advance")).isFocused();
        assertThat(page.locator(".card input:checked")).hasCount(4);
        assertThat(page.locator(".card input").nth(6)).isChecked();
        org.assertj.core.api.Assertions.assertThat(postStatus(page, confirm, body)).isEqualTo(409);
        org.assertj.core.api.Assertions.assertThat(page.request().get(review).status()).isEqualTo(409);
        page.locator("#advance").click();
        checkPost(page, root, pending, "approve", 409);
        page.locator("#impact button[value=approve]").click();
        assertThat(page.locator("#summary a")).hasText("2月（1枚）");
        assertThat(page.locator(".card input").nth(5)).isChecked();
        assertThat(page.locator(".card input").nth(4)).isDisabled();
        org.assertj.core.api.Assertions.assertThat(page.request().get(root + "c").status()).isEqualTo(409);
        page.locator(".card").nth(7).click();
        page.locator("#advance").click();
        org.assertj.core.api.Assertions.assertThat(page.request().get(review).status()).isEqualTo(409);
        page.locator("#advance").click();
        verifyHands(page, List.of(1, 2, 5, 7), List.of(6, 8));
        page.getByText("Bを編集").click();
        page.locator(".card").nth(5).click();
        page.locator(".card").nth(7).click();
        page.locator("#advance").click();
        org.assertj.core.api.Assertions.assertThat(page.request().get(review).status()).isEqualTo(409);
        page.locator("#advance").click();
        verifyHands(page, List.of(1, 2, 5, 7), List.of());
    }

    private static void verifyMonthlyToggle(Page page) {
        var cards = page.locator("#month-2 .card");
        for (int count : List.of(1,2,3,4,3,2,1,0)) {
            int selected = page.locator("#month-2 input:checked").count();
            cards.nth(Math.min(count, selected)).click();
            assertThat(page.locator("#month-2 input:checked")).hasCount(count);
            assertThat(page.locator("#selected-total")).hasText(Integer.toString(count));
            assertThat(page.locator("#month-2.odd")).hasCount(count % 2);
        }
    }

    private static void verifyImageRetry(Page page, String button) {
        String path = "**/img/cards/48.png";
        page.route(path, Route::abort);
        page.reload();
        assertThat(page.locator("#image-status")).containsText("札ID 48");
        assertThat(page.locator(button)).isDisabled();
        page.unroute(path);
        page.locator("#retry-images").click();
        assertThat(page.locator("#retry-images")).isHidden();
        assertThat(page.locator("#image-status")).isEmpty();
        page.route(path, r -> r.fulfill(new Route.FulfillOptions().setStatus(200)
                .setContentType("image/png").setBody("invalid png")));
        page.reload();
        assertThat(page.locator("#image-status")).containsText("札ID 48");
        assertThat(page.locator(button)).isDisabled();
        page.unroute(path);
        page.locator("#retry-images").click();
        assertThat(page.locator("#retry-images")).isHidden();
        assertThat(page.locator("#image-status")).isEmpty();
    }

    private static final List<Integer> ALL = IntStream.rangeClosed(1, 48).boxed().toList();

    private static void verifyAllocation(Page page, String base, Path db, String fixture) throws Exception {
        List<Integer> a = switch (fixture) {
            case "ALL-A" -> ALL;
            case "SPLIT" -> ALL.stream().filter(id -> (id - 1) % 4 < 2).toList();
            case "Q" -> ALL.subList(0, 16);
            default -> List.of();
        };
        List<Integer> b = switch (fixture) {
            case "ALL-B" -> ALL;
            case "SPLIT" -> ALL.stream().filter(id -> !a.contains(id)).toList();
            case "Q" -> ALL.subList(16, 32);
            default -> List.of();
        };
        page.getByText("操作を開始する").click();
        for (int id : List.of(1, 2, 3)) page.locator("[data-id='" + id + "'] .select-player").click();
        page.locator("#start-game").click();
        page.getByText("試合を開始する").click();
        var before = Files.readAllBytes(db);
        selectHands(page, a, b);
        assertThat(page.locator("main")).containsText("全16役");
        assertThat(page.locator("main")).containsText("IDの違いだけなら訂正不要");
        assertThat(page.locator("main")).containsText("枚数差");
        if (fixture.equals("Q")) verifyWidths(page, "s04-q");
        page.locator("#advance").click();
        verifyHands(page, a, b);
        assertThat(page.locator("[data-seat=A]")).containsText("一花");
        assertThat(page.locator("[data-seat=B]")).containsText("二郎");
        assertThat(page.locator("[data-seat=C]")).containsText("三郎");
        if (fixture.equals("Q")) verifyWidths(page, "s05-q");
        org.assertj.core.api.Assertions.assertThat(Files.readAllBytes(db)).isEqualTo(before);
        page.getByText("開始画面へ／操作終了へ").click();
        assertThat(page).hasURL(base + "/");
        page.locator("[name=approved]").check();
        page.getByText("操作セッションを終了する").click();
    }

    private static void selectHands(Page page, List<Integer> a, List<Integer> b) {
        for (var ids : List.of(a, b)) {
            assertThat(page.locator("#advance")).isEnabled();
            page.locator(".card input:enabled").evaluateAll(
                    "(cards, ids) => cards.forEach(c => { if (ids.includes(Number(c.value))) c.click() })", ids);
            assertThat(page.locator("#selected-total")).hasText(String.valueOf(ids.size()));
            page.locator("#advance").click();
        }
        verifyCards(page, "#remaining [data-seat=C]", ALL.stream().filter(id -> !a.contains(id) && !b.contains(id)).toList());
    }

    private static void verifyWidths(Page page, String screen) throws Exception {
        for (int width : List.of(768, 1024, 1280, 1920)) {
            page.setViewportSize(width, switch (width) {
                case 1024 -> 768;
                case 1920 -> 1080;
                default -> 800;
            });
            org.assertj.core.api.Assertions.assertThat(page.evaluate("document.documentElement.scrollWidth <= innerWidth"))
                    .as("%s at %dpx", screen, width).isEqualTo(true);
            if (screen.equals("s05-q")) {
                var columns = page.locator(".captured").evaluateAll(
                        "panels => new Set(panels.map(p => p.getBoundingClientRect().left)).size");
                org.assertj.core.api.Assertions.assertThat(columns).isEqualTo(width == 768 ? 1 : 3);
            }
            page.screenshot(new Page.ScreenshotOptions().setFullPage(true).setPath(report(screen + "-" + width + ".png")));
        }
        page.setViewportSize(1280, 800);
    }

    private static void verifyHands(Page page, List<Integer> a, List<Integer> b) {
        verifyHands(page, a, b, Mode.NEW);
    }

    private static void verifyHands(Page page, List<Integer> a, List<Integer> b, Mode mode) {
        assertThat(page.locator("#review .captured")).hasCount(3);
        for (String text : List.of("未保存", "合計48枚", "重複なし", "月別枚数：正常", "全16役", "非同等札"))
            assertThat(page.locator("main")).containsText(text);
        assertThat(page.locator("[name=cardIds]")).hasCount(0);
        assertThat(page.locator("#commit-round[action$='/commit'] #commit")).isEnabled();
        String number = page.locator("#commit-round [name=roundNo]").inputValue();
        assertThat(page.locator("#commit")).hasText(mode == Mode.EDIT
                ? "第" + number + "回戦を更新する" : "この内容で確定して計算");
        var fields = page.locator("#commit-round").evaluate("form => [...new FormData(form).keys()].sort()");
        var expected = new ArrayList<>(List.of("_csrf", "bootId", "gameId",
                "generation", "inquiryId", "operationToken", "revision", "roundNo"));
        if (mode == Mode.EDIT) {
            expected.add("saveEdit");
            assertThat(page.locator("#commit-round [name=saveEdit]")).hasValue("yes");
        }
        org.assertj.core.api.Assertions.assertThat(fields).isEqualTo(expected);
        String inquiry = page.locator("#commit-round [name=inquiryId]").inputValue();
        assertThat(page.locator("#commit-status")).hasAttribute("href", "/operations/" + inquiry + "/status");
        verifyCards(page, "[data-seat=A]", a);
        verifyCards(page, "[data-seat=B]", b);
        verifyCards(page, "[data-seat=C]", ALL.stream().filter(id -> !a.contains(id) && !b.contains(id)).toList());
    }

    private static void verifyCards(Page page, String selector, List<Integer> ids) {
        var panel = page.locator(selector);
        assertThat(panel).isVisible();
        page.waitForFunction("() => [...document.images].every(img => img.complete)");
        assertThat(panel.locator("h3")).containsText(ids.size() + "枚");
        assertThat(page.locator("#image-status")).isEmpty();
        if (selector.contains("data-seat")) {
            if (ids.isEmpty()) assertThat(panel).containsText("さんの取り札は0枚です");
            var months = new ArrayList<String>();
            var empty = new ArrayList<String>();
            for (int m = 1; m <= 12; m++) {
                int count = 0;
                for (int id : ids) if ((id - 1) / 4 + 1 == m) count++;
                if (count > 0) months.add(m + "月　" + count + "枚");
                else empty.add(m + "月");
            }
            org.assertj.core.api.Assertions.assertThat(panel.locator(".captured-month h4").allTextContents()).isEqualTo(months);
            org.assertj.core.api.Assertions.assertThat(panel.locator(".empty-months span").allTextContents()).isEqualTo(empty);
        }
        var actual = panel.locator(".captured-card").evaluateAll("""
                cards => cards.map(card => {
                  const id = Number(card.dataset.id);
                  const img = card.querySelector('img');
                  if (!img.complete || !img.naturalWidth ||
                      new URL(img.src).pathname !== '/img/cards/' + String(id).padStart(2, '0') + '.png')
                    throw Error('missing or wrong card image ' + id);
                  const month = card.closest('.captured-month');
                  if (month && Number(month.dataset.month) !== Math.ceil(id / 4)) throw Error('wrong month');
                  return id;
                })
                """);
        org.assertj.core.api.Assertions.assertThat(actual).as(selector).isEqualTo(ids);
    }

    /** Inspect fixture drafts directly. The packaged test below exercises the real S11 POST. */
    @Test void editBrowserUsesTheSameInputWithoutNormalNavigation() throws Exception {
        if (!WINDOWS) return; // Formal READY requires the Windows provider.
        var fixture = new WebReadinessIntegrationTest();
        fixture.setup();
        var database = SqliteDatabase.initialize(fixture.db, ROOT);
        var cli = new GameService(fixture.db);
        for (String name : List.of("甲", "乙", "丙")) cli.registerPlayer(name);
        var players = List.of(1L, 2L, 3L);
        cli.startGame(6, players);
        for (int n : List.of(1, 2))
            cli.saveRound(new RoundInput(1, n, List.of(new PlayerCards(1, List.of()),
                    new PlayerCards(2, List.of()), new PlayerCards(3, ALL))), false);
        cli.startGame(6, players);
        cli.saveRound(new RoundInput(2, 1, List.of(new PlayerCards(1, ALL.subList(0, 16)),
                new PlayerCards(2, ALL.subList(16, 32)), new PlayerCards(3, ALL.subList(32, 48)))), false);
        // Each seat takes all 48 cards once. B's substitute plays only the middle round.
        String fixedName = "代打" + "x".repeat(253);
        long substitute = cli.registerPlayer(fixedName).playerId();
        long completed = cli.startGame(3, players).gameId();
        cli.registerSubstitute(completed, 2, substitute);
        for (int round = 1; round <= 3; round++) {
            cli.saveRound(new RoundInput(completed, round, List.of(
                    new PlayerCards(1, round == 1 ? ALL : List.of()),
                    new PlayerCards(round == 2 ? substitute : 2, round == 2 ? ALL : List.of()),
                    new PlayerCards(3, round == 3 ? ALL : List.of()))), false);
        }
        cli.renamePlayer(substitute, "改名後");
        long empty = cli.startGame(3, players).gameId();
        var editBase = database.transaction(false, c -> new BaseSnapshot(GameSnapshot.fingerprint(c, 1)));
        var snapshot = database.transaction(false, c -> new BaseSnapshot(GameSnapshot.fingerprint(c, 2)));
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
            verifyNewAndEdit(page, base, service, owner, players, snapshot);
            org.assertj.core.api.Assertions.assertThat(Files.readAllBytes(fixture.db)).isEqualTo(before);
            service.coordinator().start(owner);
            var start = service.prepareAction(owner, Action.START_EDIT, Target.round(1, 2));
            var seed = new DraftSeed(1, 2, 6, new Input(players, List.of(), List.of(), null, Stage.NEW, null, true),
                    editBase, new ReturnContext(Screen.S10, null, 1L, 2, 0));
            var id = service.submit(owner, start, Action.START_EDIT, null, new byte[0], command ->
                    new UpdateCoordinator.Completion<>(UpdateCoordinator.CompletionKind.SUCCESS,
                            service.drafts().createEdit(command.update(), null, () -> seed))).value();
            String root = base + "/drafts/" + id + "/";
            page.navigate(root + "a");
            assertThat(page.locator("h1")).hasText("第2回戦を修正中");
            assertThat(page.locator("main")).containsText("親 B");
            assertCancelNeedsConfirmation(page);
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
            page.locator("#advance").click();
            verifyHands(page, List.of(), List.of(), Mode.EDIT);
            assertThat(page.getByText("開始画面へ／操作終了へ")).hasCount(0);
            verifyPendingB(page, root);
            var edit = service.view(owner).inputs().edit();
            org.assertj.core.api.Assertions.assertThat(edit.data().input().stage()).isEqualTo(Stage.C_CONFIRMED);
            org.assertj.core.api.Assertions.assertThat(edit.data().input().confirmedRevision()).isEqualTo(edit.revision());
            page.locator(CANCEL + " [name=confirmed]").check();
            var cancelled = page.request().post(root + "cancel-edit", com.microsoft.playwright.options.RequestOptions.create()
                    .setHeader("Content-Type", "application/x-www-form-urlencoded")
                    .setData(formData(page, CANCEL)).setMaxRedirects(0));
            org.assertj.core.api.Assertions.assertThat(cancelled.status()).isEqualTo(303);
            String destination = URI.create(base).resolve(cancelled.headers().get("location")).toString();
            org.assertj.core.api.Assertions.assertThat(destination).isEqualTo(base + "/games/1/history?round=2#round-2");
            org.assertj.core.api.Assertions.assertThat(service.view(owner).inputs().edit()).isNull();
            var afterCancel = service.view(owner);
            page.navigate(destination);
            assertThat(page.locator("h1")).hasText("試合履歴");
            assertThat(page.locator("#rounds tr[data-round='2'] .round-score")).hasText(ALL_C.scores());
            page.navigate(base + "/games/" + empty + "/history");
            assertThat(page.locator("h1")).hasText("試合履歴");
            assertThat(page.locator("#rounds a")).hasCount(0);
            verifyCompletedResults(page, base, completed, fixedName);
            org.assertj.core.api.Assertions.assertThat(service.view(owner)).isEqualTo(afterCancel);
        }
        org.assertj.core.api.Assertions.assertThat(Files.readAllBytes(fixture.db)).isEqualTo(before);
    }

    private static void verifyRoundActions(Page page, boolean hasHistory) {
        var actions = page.locator(".round-actions");
        assertThat(actions.locator("button")).hasText(new String[]{"履歴", "再開", "修正", "代打"});
        assertThat(actions.locator("button[value=games]")).isEnabled();
        assertThat(actions.locator("button[value=substitute]")).isEnabled();
        for (String action : List.of("history", "edit-rounds")) {
            var button = actions.locator("button[value=" + action + "]");
            if (hasHistory) assertThat(button).isEnabled();
            else assertThat(button).isDisabled();
        }
        assertThat(actions.locator("button:disabled")).hasCount(hasHistory ? 0 : 2);
    }

    private static void verifyCompletedResults(Page page, String base, long game, String fixedName) throws Exception {
        String root = base + "/games/" + game;
        page.navigate(root + "/summary");
        assertThat(page.locator("h1")).hasText("累計得点");
        assertThat(page.locator("#next-round")).hasCount(0);
        assertThat(page.locator("#rankings")).containsText("担当者の交代あり");
        assertThat(page.locator("#next-dealer")).containsText("次回戦なし");
        verifyWidths(page, "s07-tie");
        page.locator("#final-result").press("Enter");
        assertThat(page).hasURL(root + "/final");
        assertThat(page.locator("h1")).hasText("最終結果");
        assertThat(page.locator("#winners")).containsText("同着優勝：A・B・C");
        assertThat(page.locator("#rankings .rank")).hasText(new String[]{"1位", "1位", "1位"});
        assertThat(page.locator("#rankings .total-score")).hasText(new String[]{"0点", "0点", "0点"});
        assertThat(page.locator("main")).containsText(fixedName);
        assertThat(page.locator("main")).not().containsText("改名後");
        verifyWidths(page, "s08-tie");
        page.locator("#history-link").click();
        assertThat(page).hasURL(root + "/history");
        assertThat(page.locator("h1")).hasText("試合履歴");
        assertThat(page.locator("#rounds td[data-seat=B] .player-name"))
                .hasText(new String[]{"乙", fixedName, "乙"});
        var second = page.locator("#rounds tr[data-round='2']");
        assertThat(second.locator(".running-score")).hasText(new String[]{"+558点", "+558点", "-1116点"});
        assertThat(second.locator(".running-rank")).hasText(new String[]{"1位", "1位", "3位"});
        verifyWidths(page, "s10-tie");
        second.locator("[data-seat=B] a.player-name").press("Enter");
        verifyStats(page, 1, "+1116点", "1116.0");
        assertThat(page.locator("main")).containsText("改名後");
        assertThat(page.locator("#role-history tr[data-game='" + game + "'][data-round='2']")).hasCount(16);
        assertThat(page.locator("#role-history")).containsText(fixedName);
        assertThat(page.locator("#role-history tr[data-role]:has-text('加算対象外')")).hasCount(5);
        verifyWidths(page, "s13-renamed");
        page.locator("#stats-back").press("Enter");
        assertThat(page.locator("h1")).hasText("試合履歴");
        second.locator("a[href='/games/" + game + "/rounds/2']").click();
        assertThat(page).hasURL(root + "/rounds/2");
        assertThat(page.locator("#current-dealer")).containsText(fixedName);
        assertThat(page.locator(".round-score")).hasText(new String[]{"-558点", "+1116点", "-558点"});
    }

    private static void verifyStats(Page page, int count, String total, String average) {
        assertThat(page.locator("h1")).hasText("個人成績・役履歴");
        assertThat(page.locator("main")).containsText("このPCに保存した記録");
        assertThat(page.locator("#confirmed-count")).hasText(count + "回戦");
        assertThat(page.locator("#total-score")).hasText(total);
        assertThat(page.locator("#average")).hasText(average == null ? "未算出" : average + "点／回戦");
        assertThat(page.locator("form[method=post]")).hasCount(0);
    }

    /** G6 with Q saved. Only the creation of NEW and EDIT is fixture code. */
    private static void verifyNewAndEdit(Page page, String base, RoundDraftService service,
            UpdateCoordinator.Caller owner, List<Long> players, BaseSnapshot snapshot) throws Exception {
        service.coordinator().start(owner);
        var resume = service.prepareAction(owner, Action.RESUME_GAME, Target.game(2));
        var waiting = new DraftSeed(2, 2, 6, new Input(players, List.of(), List.of(), null, Stage.NEW, null, false),
                snapshot, new ReturnContext(Screen.S01, null, null, null, 0));
        var id = service.submit(owner, resume, Action.RESUME_GAME, null, new byte[0], command ->
                new UpdateCoordinator.Completion<>(UpdateCoordinator.CompletionKind.SUCCESS,
                        service.drafts().createNew(command.update(), () -> waiting))).value();
        String root = base + "/drafts/" + id + "/";
        page.navigate(base + "/");
        var untouched = service.view(owner);
        page.locator("a[href$='/participants']").click();
        assertThat(page).hasURL(root + "participants");
        assertThat(page.locator("main")).containsText("未確認");
        assertThat(page.locator("main")).containsText("親 B");
        assertThat(page.locator("[name=playerAId]")).hasValue("1");
        assertThat(page.locator("[name=playerBId]")).hasValue("2");
        assertThat(page.locator("[name=playerCId]")).hasValue("3");
        for (var path : List.of("a", "b", "c", "confirm"))
            org.assertj.core.api.Assertions.assertThat(page.request().get(root + path).status()).isEqualTo(409);
        String participants = "form[action$='/participants']";
        assertThat(page.locator(participants + " button")).hasText("この3人で入力へ");
        String unchanged = formData(page, participants);
        org.assertj.core.api.Assertions.assertThat(postStatus(page, root + "participants",
                unchanged.replaceFirst("_csrf=[^&]+", ""))).isEqualTo(403);
        org.assertj.core.api.Assertions.assertThat(postStatus(page, root + "commit", unchanged)).isEqualTo(409);
        org.assertj.core.api.Assertions.assertThat(service.view(owner)).isEqualTo(untouched);
        String version = unchanged.replaceAll("&?player[ABC]Id=[0-9]+", "");
        checkPost(page, root, version + "&from=a&cardIds=present&cardIds=1&cardIds=2", "b", 409);
        org.assertj.core.api.Assertions.assertThat(service.view(owner)).isEqualTo(untouched);
        for (String wrong : List.of(unchanged.replace("roundNo=2", "roundNo=1"),
                unchanged.replace("gameId=2", "gameId=1"))) {
            org.assertj.core.api.Assertions.assertThat(postStatus(page, root + "participants", wrong)).isEqualTo(409);
        }
        var invalid = page.request().post(root + "participants", com.microsoft.playwright.options.RequestOptions.create()
                .setHeader("Content-Type", "application/x-www-form-urlencoded")
                .setData(unchanged.replace("playerBId=2", "playerBId=1")).setMaxRedirects(0));
        org.assertj.core.api.Assertions.assertThat(invalid.status()).isEqualTo(400);
        org.assertj.core.api.Assertions.assertThat(invalid.text()).contains("各枠に所属する異なる3人");
        org.assertj.core.api.Assertions.assertThat(service.view(owner).inputs().fresh().data()).isEqualTo(waiting);
        page.reload();
        page.screenshot(new Page.ScreenshotOptions().setPath(report("participants.png")));
        var posted = page.waitForResponse(r -> r.url().equals(root + "participants") && r.request().method().equals("POST"),
                () -> page.locator(participants + " button").click());
        org.assertj.core.api.Assertions.assertThat(posted.status()).isEqualTo(303);
        assertThat(page).hasURL(root + "a");
        org.assertj.core.api.Assertions.assertThat(postStatus(page, root + "participants", unchanged)).isEqualTo(409);
        for (int width : List.of(768, 1024, 1280)) {
            if (width == 1024) {
                page.setViewportSize(1024, 768);
                assertThat(page.locator("h1")).hasText("第2回戦");
                assertThat(page.locator("main")).containsText("親 B");
                verifyRoundActions(page, true);
                page.screenshot(new Page.ScreenshotOptions().setPath(report("s02-round2-1024x768.png")));
            }
            page.setViewportSize(width, 800);
            assertThat(page.locator("h1")).hasText("第2回戦");
            assertThat(page.locator("main")).containsText("試合番号 2");
            assertThat(page.locator("main")).containsText("親 B");
            assertThat(page.locator(".assigned li")).hasText(new String[]{
                    "A　甲（登録番号 1）", "B　乙（登録番号 2）", "C　丙（登録番号 3）"});
            verifyRoundActions(page, true);
            var columns = page.locator(".round-actions button").evaluateAll("""
                    buttons => {
                      if (buttons.some(b => b.offsetHeight < 44 || b.offsetWidth < 44)) throw Error('small button');
                      return new Set(buttons.map(b => b.offsetLeft)).size;
                    }
                    """);
            org.assertj.core.api.Assertions.assertThat(columns).isEqualTo(width == 768 ? 2 : 4);
            page.screenshot(new Page.ScreenshotOptions().setPath(report("s02-round2-" + width + ".png")));
        }
        // N. Local selection and read-only navigation cannot renew the operation lease.
        var initial = service.view(owner);
        page.locator(".card").nth(0).click();
        page.locator(".card").nth(1).click();
        org.assertj.core.api.Assertions.assertThat(service.view(owner)).isEqualTo(initial);
        page.locator("#advance").click();
        for (int i = 4; i < 8; i++) page.locator(".card").nth(i).click();
        page.locator("#advance").click();
        assertThat(page.locator("#remaining")).containsText("42枚");
        var atC = service.view(owner);
        try (var results = page.context().newPage()) {
            results.navigate(base + "/games/2/history");
            assertThat(results.locator("h1")).hasText("試合履歴");
            results.locator("#rounds a[href='/games/2/rounds/1']").click();
            results.locator("#standings").click();
            assertThat(results.locator("h1")).hasText("累計得点");
        }
        org.assertj.core.api.Assertions.assertThat(service.view(owner)).isEqualTo(atC);
        page.getByText("開始画面へ／操作終了へ").click();
        assertThat(page).hasURL(base + "/");
        page.locator("a[href$='/a']").click();
        assertThat(page).hasURL(root + "a");
        org.assertj.core.api.Assertions.assertThat(service.view(owner)).isEqualTo(atC);
        page.locator("#advance").click();
        page.locator("#advance").click();
        page.locator("#advance").click();
        verifyHands(page, List.of(1, 2), List.of(5, 6, 7, 8));
        var confirmed = service.view(owner).inputs().fresh();
        var atReview = service.view(owner);
        try (var setup = page.context().newPage()) {
            setup.navigate(base + "/");
            for (int player : List.of(3,1,2)) setup.locator("[data-id='" + player + "'] .select-player").click();
            setup.locator("[name=totalRounds]").selectOption("9");
            setup.locator("#includeInactive").check();
            assertThat(setup.locator("#includeInactive")).isEnabled();
            setup.locator("[data-id='1'] .stats-link").press("Enter");
            setup.locator("#stats-back").press("Enter");
            assertThat(setup.locator("#includeInactive")).isChecked();
            setup.locator("#includeInactive").uncheck();
            assertThat(setup.locator("#includeInactive")).isEnabled();
            assertThat(setup.locator("[name=totalRounds]")).hasValue("9");
            for (int i = 0; i < 3; i++)
                assertThat(setup.locator("#seats p").nth(i)).containsText(List.of("丙", "甲", "乙").get(i));
        }
        org.assertj.core.api.Assertions.assertThat(service.view(owner)).isEqualTo(atReview);
        page.getByText("Aを編集").click();
        page.locator(".card").nth(2).click();
        page.locator("button[value=setup]").click();
        assertThat(page).hasURL(base + "/");
        var origin = service.view(owner).inputs().fresh();
        var expected = new Input(players, List.of(1, 2), List.of(5, 6, 7, 8), List.of(1, 2, 3),
                Stage.C_CONFIRMED, confirmed.revision(), true);
        org.assertj.core.api.Assertions.assertThat(origin.data()).isEqualTo(
                new DraftSeed(2, 2, 6, expected, snapshot, waiting.returnContext()));
        // Cancel both replacement and end by leaving without consent.
        for (int player = 1; player <= 3; player++)
            page.locator("[data-id='" + player + "'] .select-player").click();
        page.locator("#start-game").click();
        assertThat(page.locator("[name=approved]")).not().isChecked();
        page.getByText("取り消して戻る").click();
        assertThat(page.locator("form[action$='/session/end'] [name=approved]")).not().isChecked();
        page.getByText("操作セッションを終了する").click();
        page.locator("a[href$='/a']").click();
        assertThat(page).hasURL(root + "a");
        assertThat(page.locator("#summary a")).hasText("1月（3枚）");
        org.assertj.core.api.Assertions.assertThat(service.view(owner).inputs().fresh()).isEqualTo(origin);
        org.assertj.core.api.Assertions.assertThat(page.request().get(root + "confirm").status()).isEqualTo(409);
        verifyOriginProtection(page, base, service, owner, origin);
        page.locator("button[value=setup]").click();
        page.locator("[name=approved]").check();
        page.getByText("操作セッションを終了する").click();
        assertThat(page.getByText("操作を開始する")).isVisible();
        org.assertj.core.api.Assertions.assertThat(service.view(owner).inputs().fresh()).isNull();
    }

    private static final String CANCEL = "form[action$='/cancel-edit']";

    private static void assertCancelNeedsConfirmation(Page page) {
        assertThat(page.locator(".round-actions, button[value=setup]")).hasCount(0);
        assertThat(page.locator(CANCEL + " button")).hasText("修正を取り消す");
        assertThat(page.locator(CANCEL + " [name=confirmed]")).not().isChecked();
        org.assertj.core.api.Assertions.assertThat(page.locator(CANCEL).evaluate("form => form.checkValidity()"))
                .isEqualTo(false);
    }

    private static void verifyOriginProtection(Page page, String base, RoundDraftService service,
            UpdateCoordinator.Caller owner, DraftView origin) {
        String originUrl = page.url();
        String stale = formData(page);
        var action = service.prepareAction(owner, Action.START_EDIT, Target.round(2, 1));
        var input = new Input(origin.data().input().playersBySeat(), ALL.subList(0, 16), ALL.subList(16, 32),
                null, Stage.B_VALID, null, true);
        var seed = new DraftSeed(2, 1, 6, input, origin.data().baseSnapshot(),
                new ReturnContext(Screen.S02, origin.id(), 2L, 1, 0));
        var edit = service.submit(owner, action, Action.START_EDIT, null, new byte[0], command ->
                new UpdateCoordinator.Completion<>(UpdateCoordinator.CompletionKind.SUCCESS,
                        service.drafts().createEdit(command.update(), new DraftRef(origin.id(), origin.revision()),
                                () -> seed))).value();
        String root = base + "/drafts/" + edit + "/";
        checkPost(page, base + "/drafts/" + origin.id() + "/", stale, "b", 409);
        page.navigate(root + "a");
        assertCancelNeedsConfirmation(page);
        checkPost(page, root, formData(page), "setup", 409);
        page.locator(CANCEL + " [name=confirmed]").check();
        String prior = formData(page, CANCEL);
        page.locator(".card").nth(16).click();
        page.locator(".card").nth(17).click();
        page.locator("#advance").click();
        page.locator("#impact button[value=approve]").click();
        assertCancelNeedsConfirmation(page);
        assertThat(page.locator(".card input:checked")).hasCount(14);
        page.locator("#advance").click();
        assertCancelNeedsConfirmation(page);
        page.locator("#advance").click();
        verifyHands(page, ALL.subList(0, 18), ALL.subList(18, 32), Mode.EDIT);
        assertCancelNeedsConfirmation(page);
        var current = service.view(owner);
        org.assertj.core.api.Assertions.assertThat(current.inputs().fresh()).isEqualTo(origin);
        org.assertj.core.api.Assertions.assertThat(postStatus(page, root + "cancel-edit", prior)).isEqualTo(409);
        page.locator(CANCEL + " [name=confirmed]").check();
        String cancel = formData(page, CANCEL);
        org.assertj.core.api.Assertions.assertThat(postStatus(page, root + "cancel-edit",
                cancel.replace("confirmed=yes", "confirmed=no"))).isEqualTo(400);
        org.assertj.core.api.Assertions.assertThat(postStatus(page, root + "cancel-edit",
                cancel.replaceFirst("_csrf=[^&]+", ""))).isEqualTo(403);
        org.assertj.core.api.Assertions.assertThat(service.view(owner)).isEqualTo(current);
        page.locator(CANCEL + " button").click();
        assertThat(page).hasURL(originUrl);
        assertThat(page.locator("#summary a")).hasText("1月（3枚）");
        var after = service.view(owner).inputs();
        org.assertj.core.api.Assertions.assertThat(after.fresh()).isEqualTo(origin);
        org.assertj.core.api.Assertions.assertThat(after.edit()).isNull();
        org.assertj.core.api.Assertions.assertThat(postStatus(page, root + "cancel-edit", cancel)).isEqualTo(409);
    }

    /** P2-C74-02 MODD3 begins with an unfinished B, created by going back in the browser. */
    private static void verifyPendingB(Page page, String root) throws Exception {
        page.getByText("Aを編集").click();
        page.locator(".card").nth(0).click();
        page.locator(".card").nth(1).click();
        page.locator("#advance").click();
        page.locator("#impact button[value=approve]").click();
        for (int index : List.of(4, 5, 6)) page.locator(".card").nth(index).click();
        page.locator("button[value=a]").click();
        page.locator(".card").nth(8).click();
        page.locator(".card").nth(9).click();
        page.locator("#advance").click();
        assertThat(page.locator("#impact")).containsText("Bの選択内容はすべて維持されます");
        verifyCards(page, "#removed-b", List.of());
        verifyCards(page, "#kept-b", List.of(5, 6, 7));
        page.locator("#impact button[value=approve]").click();
        assertThat(page.locator("#summary a")).hasText("2月（3枚）");
        checkPost(page, root, formData(page), "c", 303);
        org.assertj.core.api.Assertions.assertThat(page.request().get(root + "c").status()).isEqualTo(409);
        page.reload();
        assertThat(page.locator(".card input:checked")).hasCount(3);
        assertThat(page.locator("#month-2 .correction")).isVisible();
        page.screenshot(new Page.ScreenshotOptions().setFullPage(true).setPath(report("s03-edit-modd3.png")));
        page.locator(".card").nth(7).click();
        page.locator("#advance").click();
        assertThat(page.locator("#remaining")).containsText("40枚");
        page.locator("#advance").click();
        verifyHands(page, List.of(1, 2, 9, 10), List.of(5, 6, 7, 8), Mode.EDIT);
    }

    /** Isolated confirmed NEW. Send the production POST directly and inspect read-only recovery. */
    @Test void confirmedNewFixtureSavesOnceAndOpensTheResultFromManualInquiry() throws Exception {
        if (!WINDOWS) return;
        var fixture = new WebReadinessIntegrationTest();
        fixture.setup();
        var database = SqliteDatabase.initialize(fixture.db, ROOT);
        var cli = new GameService(fixture.db);
        for (String name : List.of("甲", "乙", "丙")) cli.registerPlayer(name);
        var players = List.of(1L, 2L, 3L);
        cli.startGame(3, players);
        var snapshot = database.transaction(false, c -> new BaseSnapshot(GameSnapshot.fingerprint(c, 1)));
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
            String csrf = page.locator("body").innerText().trim();
            var owner = UpdateCoordinator.caller(web.probe().session);
            var service = web.service();
            service.coordinator().start(owner);
            var seed = new DraftSeed(1, 1, 3, new Input(players, ALL.subList(0, 16), ALL.subList(16, 32),
                    null, Stage.C_CONFIRMED, 0L, true), snapshot, new ReturnContext(Screen.S01, null, null, null, 0));
            var start = service.prepareAction(owner, Action.RESUME_GAME, Target.game(1));
            var id = service.submit(owner, start, Action.RESUME_GAME, null, new byte[0], command ->
                    new UpdateCoordinator.Completion<>(UpdateCoordinator.CompletionKind.SUCCESS,
                            service.drafts().createNew(command.update(), () -> seed))).value();
            var commits = web.context.getBean(RoundCommitService.class);
            var issued = web.probe().guard.withUpdateDatabase(db -> commits.issue(owner, db, service.prepareForm(owner, id)));
            var version = issued.form().version();
            String body = "_csrf=" + csrf + "&bootId=" + version.bootId() + "&generation=" + version.generation()
                    + "&revision=" + version.revision() + "&gameId=1&roundNo=1&operationToken=" + issued.value()
                    + "&inquiryId=" + issued.inquiryId();
            String url = base + "/drafts/" + id + "/commit";
            org.assertj.core.api.Assertions.assertThat(postStatus(page, url, body)).isEqualTo(303);
            var saved = service.view(owner);
            org.assertj.core.api.Assertions.assertThat(saved.inputs().fresh()).isNull();
            org.assertj.core.api.Assertions.assertThat(postStatus(page, url, body)).isEqualTo(303);
            page.navigate(base + "/operations/" + issued.inquiryId() + "/status");
            assertThat(page.locator("main")).containsText("保存成功");
            page.getByText("保存済みの回戦を確認する", new Page.GetByTextOptions().setExact(true)).click();
            assertThat(page).hasURL(base + "/games/1/rounds/1");
            assertThat(page.locator("main")).containsText("140点");
            org.assertj.core.api.Assertions.assertThat(service.view(owner)).isEqualTo(saved);
            page.screenshot(new Page.ScreenshotOptions().setPath(report("saved-round-fixture.png")));
            // A real S06 read failure on this disposable fixture must not change the saved operation.
            var result = page.url();
            try {
                setFixtureImage(database, "broken");
                org.assertj.core.api.Assertions.assertThat(page.reload().status()).isEqualTo(503);
                assertThat(page.locator("[role=alert]")).containsText("表示だけを再取得");
                assertThat(page.locator("#saved-round, form[action$='/commit']")).hasCount(0);
                page.screenshot(new Page.ScreenshotOptions().setPath(report("s06-unavailable.png")));
            } finally {
                setFixtureImage(database, "cards/01.png");
            }
            page.locator("main a[href='/games/1/rounds/1']").click();
            assertThat(page).hasURL(result);
            assertThat(page.locator(".round-score")).hasText(new String[]{"+140点", "-135点", "-5点"});
            org.assertj.core.api.Assertions.assertThat(service.view(owner)).isEqualTo(saved);
        }
        org.assertj.core.api.Assertions.assertThat(cli.game(1).confirmedRoundCount()).isOne();
    }

    private static void setFixtureImage(SqliteDatabase database, String path) throws Exception {
        database.transaction(true, c -> {
            try (var update = c.prepareStatement("UPDATE cards SET image_path=? WHERE card_id=1")) {
                update.setString(1, path);
                org.assertj.core.api.Assertions.assertThat(update.executeUpdate()).isOne();
            }
            return null;
        });
    }

    // P2-C14/16/17/18. Keep a separate first-round result per allocation for restart checks.
    private record Allocation(String label, List<Integer> a, List<Integer> b, String... scores) { }
    private static final Allocation Q = new Allocation("Q", ALL.subList(0, 16), ALL.subList(16, 32),
            "+140点", "-135点", "-5点");
    private static final Allocation ALL_A = new Allocation("ALL-A", ALL, List.of(), "+1116点", "-558点", "-558点");
    private static final Allocation ALL_B = new Allocation("ALL-B", List.of(), ALL, "-558点", "+1116点", "-558点");
    private static final Allocation ALL_C = new Allocation("ALL-C", List.of(), List.of(), "-558点", "-558点", "+1116点");
    private static final List<Allocation> SAVES = List.of(Q, ALL_A, ALL_B, ALL_C,
            // No roles. A takes January, March, May and June (27+27+17+17). B and C
            // each take two in every other month (143 and 33 points respectively).
            new Allocation("ZERO", List.of(1,2,3,4,9,10,11,12,17,18,19,20,21,22,23,24),
                    List.of(5,6,13,14,25,26,29,30,35,36,37,38,41,42,45,46), "0点", "+55点", "-55点"));

    @Test void packagedRoundCommitAndRestart() throws Exception {
        var work = work("round-save");
        var home = home(work, "home");
        var jar = stage(work, JAR);
        var db = database(home);
        var temp = Files.createDirectory(work.resolve("browser-tmp")).toString();
        var external = new ArrayList<String>();
        var evidence = new ArrayList<String>();
        List<String> savedTables = null;
        try (var playwright = Playwright.create(new Playwright.CreateOptions()
                     .setEnv(Map.of("TEMP", temp, "TMP", temp, "TMPDIR", temp)));
             var browser = playwright.chromium().launch(new BrowserType.LaunchOptions()
                     .setArgs(List.of("--disable-background-networking", "--proxy-server=http://127.0.0.1:1")))) {
            for (boolean restart : List.of(false, true)) {
                try (var web = new PackagedApplication(restart ? "round-restart" : "round-web", work, home, jar, 0);
                     var context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1280, 800)
                             .setServiceWorkers(com.microsoft.playwright.options.ServiceWorkerPolicy.BLOCK))) {
                    web.await(WINDOWS ? "READY" : "FAILED");
                    restrictToServer(context, web.base(), external);
                    var page = context.newPage();
                    try {
                        if (!WINDOWS) {
                            // No first-run provider on Ubuntu. No direct route can bypass S00.
                            for (String path : List.of("/games/1/rounds/1", "/drafts/" + UUID.randomUUID() + "/confirm",
                                    "/games/1/summary", "/games/1/final", "/games/1/history", "/games", "/players/1/stats")) {
                                page.navigate(web.base() + path);
                                assertThat(page).hasURL(web.base() + "/startup");
                                assertThat(page.locator("[data-startup-state]")).hasAttribute("data-startup-state", "FAILED");
                                assertThat(page.locator("#saved-round, #commit-round, #rankings, #rounds, #personal-score")).hasCount(0);
                            }
                            org.assertj.core.api.Assertions.assertThat(db).doesNotExist();
                            evidence.add("First-run blocked S05, S06, S07, S08, S09, S10 and S13");
                            break;
                        }
                        page.navigate(web.base() + "/startup");
                        assertThat(page.locator("[data-startup-state]")).hasAttribute("data-startup-state", "READY");
                        if (!restart) {
                            page.getByText("プレイヤー一覧・試合開始へ").click();
                            page.getByText("操作を開始する").click();
                            registerPlayers(page);
                        }
                        for (int i = 0; i < SAVES.size(); i++) {
                            var allocation = SAVES.get(i);
                            String result = web.base() + "/games/" + (i + 1) + "/rounds/1";
                            if (restart) page.navigate(result);
                            else page = saveFromReview(page, web.base(), result, allocation);
                            assertThat(page).hasURL(result);
                            var before = Files.readAllBytes(db);
                            verifySavedRound(page, db, i + 1, allocation);
                            var reload = page.reload();
                            org.assertj.core.api.Assertions.assertThat(reload.status()).isEqualTo(200);
                            org.assertj.core.api.Assertions.assertThat(reload.headers().get("cache-control")).contains("no-store");
                            assertThat(page.locator(".round-score")).hasText(allocation.scores());
                            if (allocation.label().equals("Q")) {
                                var tables = verifySavedResults(page, web.base(), allocation, restart);
                                if (restart) org.assertj.core.api.Assertions.assertThat(tables).isEqualTo(savedTables);
                                else savedTables = tables;
                                evidence.add((restart ? "Restart " : "Save ") + "Q S07/S10 tables: " + tables);
                            }
                            org.assertj.core.api.Assertions.assertThat(Files.readAllBytes(db)).isEqualTo(before);
                            evidence.add((restart ? "Restart " : "Save ") + allocation.label() + " "
                                    + page.locator(".round-score").allTextContents());
                            if (restart) continue;
                            page.screenshot(new Page.ScreenshotOptions().setFullPage(true)
                                    .setPath(report("s06-" + allocation.label() + ".png")));
                            page.getByText("プレイヤー一覧へ戻る").click();
                            assertThat(page.locator("a[href^='/drafts/'], [name=approved]")).hasCount(0);
                            if (i == SAVES.size() - 1) {
                                for (var row : Map.of(3, "28.0", 1, "-16.0", 2, "-12.0").entrySet())
                                    assertThat(page.locator("[data-id='" + row.getKey() + "'] strong"))
                                            .hasText(row.getValue() + "点／回戦");
                            }
                            if (i == 0) {
                                for (var row : Map.of(3, "140.0", 1, "-135.0", 2, "-5.0").entrySet())
                                    assertThat(page.locator("[data-id='" + row.getKey() + "'] strong"))
                                            .hasText(row.getValue() + "点／回戦");
                                var blocked = cli("round-cli-blocked", work, home, jar, db, "player-add", "blocked");
                                org.assertj.core.api.Assertions.assertThat(blocked.exit()).isEqualTo(1);
                                org.assertj.core.api.Assertions.assertThat(Files.readAllBytes(db)).isEqualTo(before);
                            }
                        }
                    } catch (Exception | AssertionError failure) {
                        try { page.screenshot(new Page.ScreenshotOptions().setPath(report("round-failure.png"))); }
                        catch (Exception captureFailure) { failure.addSuppressed(captureFailure); }
                        throw failure;
                    }
                }
            }
        }
        org.assertj.core.api.Assertions.assertThat(external).isEmpty();
        evidence.add("External requests: " + external);
        Files.write(report("round-results.txt"), evidence);
    }

    private static void restrictToServer(BrowserContext context, String base, List<String> external) {
        context.route("**/*", route -> {
            String url = route.request().url();
            if (url.startsWith(base + "/")) route.resume();
            else {
                external.add(URI.create(url).getAuthority());
                route.abort();
            }
        });
    }

    private static void registerPlayers(Page page) {
        for (String name : List.of("乙", "丙", "甲")) {
            page.getByText("プレイヤーを登録").click();
            page.locator("input[name=name]").fill(name);
            page.getByText("登録する", new Page.GetByTextOptions().setExact(true)).click();
            assertThat(page.locator("#players")).containsText(name);
        }
    }

    /** P2-C23-01 / C28. Preserve pending NEW, then edit from history with no NEW. */
    @Test void packagedRoundEditAndRestart() throws Exception {
        if (!WINDOWS) return;
        var work = work("round-edit");
        var home = home(work, "home");
        var jar = stage(work, JAR);
        var db = database(home);
        var temp = Files.createDirectory(work.resolve("browser-tmp")).toString();
        var external = new ArrayList<String>();
        try (var playwright = Playwright.create(new Playwright.CreateOptions()
                     .setEnv(Map.of("TEMP", temp, "TMP", temp, "TMPDIR", temp)));
             var browser = playwright.chromium().launch(new BrowserType.LaunchOptions()
                     .setArgs(List.of("--disable-background-networking", "--proxy-server=http://127.0.0.1:1")))) {
            for (boolean restart : List.of(false, true)) {
                try (var web = new PackagedApplication(restart ? "edit-restart" : "edit-web", work, home, jar, 0);
                     var context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1280, 800)
                             .setServiceWorkers(com.microsoft.playwright.options.ServiceWorkerPolicy.BLOCK))) {
                    web.await("READY");
                    restrictToServer(context, web.base(), external);
                    var page = context.newPage();
                    try {
                        if (!restart) {
                            page.navigate(web.base() + "/");
                            page.getByText("操作を開始する").click();
                            registerPlayers(page);
                            page.getByText("プレイヤーを登録").click();
                            page.locator("input[name=name]").fill("丁");
                            page.getByText("登録する", new Page.GetByTextOptions().setExact(true)).click();
                            startGame(page, 3);
                            selectHands(page, Q.a(), Q.b());
                            saveAndAdvance(page, 1);
                            // Register 丁 but explicitly choose 乙 again for NEW, even if round 1 changes.
                            for (int player : List.of(4, 1)) {
                                selectSeatB(page);
                                chooseWithoutCards(page, player, 2);
                            }
                            editFromInput(page, db);
                            playRemainingRounds(page);
                            page = editCompletedGame(page, web.base());
                        } else page.navigate(web.base() + "/games/1/history");
                        var before = Files.readAllBytes(db);
                        assertThat(page.locator("#rounds td[data-seat=B] .player-name"))
                                .hasText(new String[]{"丁", "乙", "乙"});
                        var edited = List.of(ALL_B, Q, ALL_A);
                        for (int n = 1; n <= edited.size(); n++) {
                            assertThat(page.locator("#rounds tr[data-round='" + n + "'] .round-score"))
                                    .hasText(edited.get(n - 1).scores());
                        }
                        assertThat(page.locator("#rounds tr[data-round='3'] .running-rank"))
                                .hasText(new String[]{"1位", "2位", "3位"});
                        page.locator("#final-result").click();
                        assertThat(page.locator("#winners")).hasText("優勝：A");
                        assertThat(page.locator("#rankings .total-score"))
                                .hasText(new String[]{"+698点", "+423点", "-1121点"});
                        page.locator("#history-link").click();
                        page.locator("#rounds a[href='/games/1/rounds/1']").click();
                        assertThat(page.locator(".player-name")).hasText(new String[]{"甲", "丁", "丙"});
                        assertThat(page.locator(".round-score")).hasText(ALL_B.scores());
                        assertThat(page.locator("[data-seat=B] .roles li")).hasCount(16);
                        assertThat(page.locator("[data-seat=B] .roles li.excluded")).hasCount(5);
                        page.getByText("プレイヤー一覧へ戻る").click();
                        assertThat(page.locator("[data-id='4'] strong")).hasText("1116.0点／回戦");
                        assertThat(page.locator("[data-id='1'] strong")).hasText("-346.5点／回戦");
                        page.locator("[data-id='4'] a[href*='/stats']").click();
                        verifyStats(page, 1, "+1116点", "1116.0");
                        assertThat(page.locator("#role-history tr[data-game='1'][data-round='1']")).hasCount(16);
                        page.locator("#stats-back").click();
                        org.assertj.core.api.Assertions.assertThat(Files.readAllBytes(db)).isEqualTo(before);
                        if (restart) verifyMultipleGamesAndRefill(page);
                    } catch (Exception | AssertionError failure) {
                        try { page.screenshot(new Page.ScreenshotOptions().setPath(report("edit-failure.png"))); }
                        catch (Exception captureFailure) { failure.addSuppressed(captureFailure); }
                        throw failure;
                    }
                }
            }
        }
        var games = new GameService(db);
        var summary = games.summary(1, null);
        org.assertj.core.api.Assertions.assertThat(summary.rounds()).extracting(r -> r.dealer().playerId())
                .containsExactly(3L, 1L, 2L);
        org.assertj.core.api.Assertions.assertThat(summary.winningSeats()).containsExactly(1);
        var second = games.summary(2, null);
        org.assertj.core.api.Assertions.assertThat(second.game().status()).isEqualTo("COMPLETED");
        org.assertj.core.api.Assertions.assertThat(second.rounds()).extracting(r -> r.results().get(1).playerId())
                .containsExactly(1L, 4L, 4L, 1L, 1L, 1L);
        org.assertj.core.api.Assertions.assertThat(games.personalStats(4).totalScore()).isEqualTo(2097);
        org.assertj.core.api.Assertions.assertThat(external).isEmpty();
        Files.write(report("round-edit.txt"), List.of(
                "S02 cancel and save Q -> ALL-B, player 4, replay and inquiry. NEW pending 1/2/3, B player 1.",
                "Completed S10 Q -> ALL-A. Lost 303, manual inquiry, restart. Winner B -> A. Totals 698/423/-1121.",
                "G6 with same players, B=1,4,4,1,1,1. Completed, deleted round 3, checked rename/deactivate lock.",
                "Refilled 3 with ALL-B, winner B. Player 4 across both games: 1116 -> 846 -> 981 -> 2097.",
                "External requests: " + external));
    }

    /** Keep the first game's edited scores. Only the second game's middle round changes. */
    private static void verifyMultipleGamesAndRefill(Page page) {
        page.getByText("操作を開始する").click();
        startGame(page, 6);
        for (int number = 1; number <= 6; number++) {
            if (number == 2 || number == 4) {
                selectSeatB(page);
                chooseWithoutCards(page, number == 2 ? 4 : 1, number);
            }
            assertThat(page.locator(".assigned li").nth(1)).containsText(number == 2 || number == 3 ? "丁" : "乙");
            saveRefillRound(page, number, Q);
        }
        assertThat(page.locator("#rankings .total-score")).hasText(new String[]{"+840点", "-30点", "-810点"});
        page.getByText("新しい試合を始める").click();
        var player = page.locator("[data-id='4']");
        assertThat(player.locator("button[value^=rename]")).isEnabled();
        assertThat(player.locator("button[value^=deactivate]")).isEnabled();
        page.locator("[data-id='1'] a[href*='/stats']").click();
        verifyStats(page, 6, "-1233点", "-205.5");
        page.locator("#stats-back").click();
        player.locator("a[href*='/stats']").click();
        verifyStats(page, 3, "+846点", "282.0");
        assertThat(page.locator("#participation tr[data-game]")).hasCount(2);
        page.locator("#participation a[href='/games/2/history?round=3#round-3']").click();
        assertThat(page.locator("#round-3 [data-seat=B] .player-name")).hasText("丁");
        page.locator("#delete-round").click();
        page.locator("#confirm-delete").click();
        assertThat(page.locator("#rounds tr[data-round='3']")).containsText("欠番");
        assertThat(page.locator("#final-result")).hasCount(0);
        page.getByText("プレイヤー一覧へ戻る").click();
        assertThat(player).containsText("試合番号 2");
        assertThat(player.locator("button[value^=rename]")).isDisabled();
        assertThat(player.locator("button[value^=deactivate]")).isDisabled();
        player.locator("a[href*='/stats']").click();
        verifyStats(page, 2, "+981点", "490.5");
        assertThat(page.locator("#participation a[href='/games/2/history?round=3#round-3']")).hasCount(0);
        page.locator("#stats-back").click();
        page.getByText("保存した試合を再開").click();
        page.locator("#game-2 form[action$='/resume'] button").click();
        confirmRefill(page, 3, "4");
        saveRefillRound(page, 3, ALL_B, "#final-result");
        assertThat(page.locator("#winners")).hasText("優勝：B");
        assertThat(page.locator("#rankings .total-score")).hasText(new String[]{"+441点", "+142点", "-583点"});
        page.getByText("新しい試合を始める").click();
        assertThat(player.locator("button[value^=rename]")).isEnabled();
        assertThat(player.locator("button[value^=deactivate]")).isEnabled();
        player.locator("a[href*='/stats']").click();
        verifyStats(page, 3, "+2097点", "699.0");
        assertThat(page.locator("#role-history tr[data-game='2'][data-round='3']")).hasCount(16);
    }

    private static void editFromInput(Page page, Path db) throws Exception {
        var before = Files.readAllBytes(db);
        String origin = page.url();
        for (int id : List.of(1, 2, 3)) page.locator(".card input[value='" + id + "']").check();
        for (boolean cancel : List.of(true, false)) {
            page.locator("button[value=edit-rounds]").press("Enter");
            if (cancel) verifyWidths(page, "s11-list");
            page.locator("a[href$='/rounds/1/edit?from=input']").click();
            if (cancel) verifyImageRetry(page, "#advance");
            var form = page.locator("#start-edit");
            assertThat(form.locator("[name=playerAId]")).hasValue("3");
            assertThat(form.locator("[name=playerBId]")).hasValue("1");
            assertThat(form.locator("[name=playerCId]")).hasValue("2");
            verifyCards(page, "#review [data-seat=A]", Q.a());
            verifyCards(page, "#review [data-seat=B]", Q.b());
            verifyCards(page, "#review [data-seat=C]", ALL.subList(32, 48));
            form.locator("[name=playerBId]").selectOption("4");
            if (cancel) verifyWidths(page, "s11-confirm");
            form.locator("#advance").click();
            assertThat(page.locator("h1")).hasText("第1回戦を修正中");
            assertCancelNeedsConfirmation(page);
            assertThat(page.locator(".assigned")).containsText("丁");
            assertThat(page.locator("#selected-total")).hasText("16");
            page.locator(".card input:checked").evaluateAll("cards => cards.forEach(c => c.click())");
            page.locator("#advance").click();
            verifyCards(page, "#removed-b", List.of());
            verifyCards(page, "#kept-b", Q.b());
            if (cancel) {
                page.locator("#impact a").click();
                assertThat(page.locator("#selected-total")).hasText("0");
                page.locator(CANCEL + " [name=confirmed]").check();
                page.locator(CANCEL + " button").click();
                assertThat(page).hasURL(origin);
                org.assertj.core.api.Assertions.assertThat(Files.readAllBytes(db)).isEqualTo(before);
            } else {
                page.locator("#impact button[value=approve]").click();
                assertThat(page.locator("#selected-total")).hasText("16");
                page.locator(".card input:not(:checked)").evaluateAll("cards => cards.forEach(c => c.click())");
                page.locator("#advance").click();
                verifyCards(page, "#remaining [data-seat=C]", List.of());
                page.locator("#advance").click();
                verifyHands(page, List.of(), ALL, Mode.EDIT);
                assertThat(page.locator("#review [data-seat=B]")).containsText("丁");
                String status = page.locator("#commit-status").getAttribute("href");
                String commit = URI.create(page.url()).resolve("commit").toString();
                String body = formData(page, "#commit-round");
                var accepted = page.waitForResponse(commit, () -> page.locator("#commit").press("Enter"));
                org.assertj.core.api.Assertions.assertThat(accepted.status()).isEqualTo(303);
                assertThat(page).hasURL(origin);
                assertThat(page.locator("[role=status].validated")).containsText("第1回戦を更新しました");
                var saved = Files.readAllBytes(db);
                org.assertj.core.api.Assertions.assertThat(postStatus(page, commit, body)).isEqualTo(303);
                page.navigate(URI.create(origin).resolve(status).toString());
                page.locator("#edit-return").click();
                assertThat(page).hasURL(origin);
                org.assertj.core.api.Assertions.assertThat(Files.readAllBytes(db)).isEqualTo(saved);
            }
            assertThat(page.locator(".assigned")).containsText("乙");
            assertThat(page.locator("#summary a")).hasText("1月（3枚）");
            for (int id : List.of(1, 2, 3)) assertThat(page.locator(".card input[value='" + id + "']")).isChecked();
        }
    }

    private static void playRemainingRounds(Page page) {
        for (int n : List.of(2, 3)) {
            assertThat(page.locator("h1")).hasText("第" + n + "回戦");
            for (var ids : List.of(Q.a(), Q.b())) {
                page.locator(".card input:enabled:not(:checked)").evaluateAll(
                        "(cards, ids) => cards.forEach(c => { if (ids.includes(Number(c.value))) c.click() })", ids);
                page.locator("#advance").click();
            }
            page.locator("#advance").click();
            page.locator("#commit").click();
            assertThat(page.locator(".round-score")).hasText(Q.scores());
            page.locator("#standings").click();
            page.locator(n == 2 ? "#next-round" : "#final-result").click();
        }
        assertThat(page.locator("#winners")).hasText("優勝：B");
    }

    private static Page editCompletedGame(Page page, String base) throws Exception {
        page.locator("#history-link").click();
        page.locator("#choose-round-3").click();
        page.locator("#edit-round").click();
        page.locator("#start-edit #advance").click();
        assertThat(page.locator("h1")).hasText("第3回戦を修正中");
        page.locator(".card input:not(:checked)").evaluateAll("cards => cards.forEach(c => c.click())");
        page.locator("#advance").click();
        verifyCards(page, "#removed-b", Q.b());
        verifyCards(page, "#kept-b", List.of());
        page.locator("#impact button[value=approve]").click();
        assertThat(page.locator("#selected-total")).hasText("0");
        page.locator("#advance").click();
        page.locator("#advance").click();
        verifyHands(page, ALL, List.of(), Mode.EDIT);
        String review = page.url();
        var recovery = inquireAfterDroppedReply(page, base, URI.create(review).resolve("commit").toString());
        recovery.locator("#edit-return").click();
        assertThat(recovery).hasURL(base + "/games/1/history?round=3#round-3");
        assertThat(recovery.locator("#round-3")).isVisible();
        assertThat(recovery.locator("#round-3 .round-score")).hasText(ALL_A.scores());
        verifyWidths(recovery, "s10-after-edit");
        org.assertj.core.api.Assertions.assertThat(recovery.request().get(review).status()).isEqualTo(404);
        return recovery;
    }

    /** G6 / GAP. Both deletions and every replacement use the packaged application's Web forms. */
    @Test void packagedRoundDeletionAndRefill() throws Exception {
        if (!WINDOWS) return;
        var work = work("round-delete");
        var home = home(work, "home");
        var jar = stage(work, JAR);
        var db = database(home);
        var temp = Files.createDirectory(work.resolve("browser-tmp")).toString();
        var external = new ArrayList<String>();
        try (var playwright = Playwright.create(new Playwright.CreateOptions()
                     .setEnv(Map.of("TEMP", temp, "TMP", temp, "TMPDIR", temp)));
             var browser = playwright.chromium().launch(new BrowserType.LaunchOptions()
                     .setArgs(List.of("--disable-background-networking", "--proxy-server=http://127.0.0.1:1")))) {
            for (boolean restart : List.of(false, true)) {
                try (var web = new PackagedApplication(restart ? "delete-restart" : "delete-web", work, home, jar, 0);
                     var context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1280, 800)
                             .setServiceWorkers(com.microsoft.playwright.options.ServiceWorkerPolicy.BLOCK))) {
                    web.await("READY");
                    restrictToServer(context, web.base(), external);
                    var page = context.newPage();
                    try {
                        page.navigate(web.base() + "/");
                        page.getByText("操作を開始する").click();
                        if (restart) {
                            assertThat(page.locator("#last-delete-status")).hasCount(0);
                            assertThat(page.locator("[data-id='1'] button[value^=rename]")).isDisabled();
                            page.getByText("保存した試合を再開").click();
                            assertThat(page.locator("#game-1")).containsText("5／6回戦確定");
                            assertThat(page.locator("#game-1")).containsText("第6回戦");
                            page.locator("#game-1 form[action$='/resume'] button").click();
                            assertThat(page.locator("[name=playerBId] option:checked")).containsText("無効化済み");
                            confirmRefill(page, 6, "4");
                            saveRefillRound(page, 6, ALL_B);
                            assertThat(page.locator("#winners")).hasText("優勝：B");
                            assertThat(page.locator("#rankings .total-score"))
                                    .hasText(new String[]{"+441点", "+142点", "-583点"});
                            page.getByText("新しい試合を始める").click();
                            assertThat(page.locator("[data-id='1'] button[value^=rename]")).isEnabled();
                            page.locator("#includeInactive").check();
                            assertThat(page.locator("[data-id='4']")).containsText("無効化済み");
                            assertThat(page.locator("[data-id='4'] strong")).hasText("282.0点／回戦");
                            page.locator("[data-id='4'] a[href*='/stats']").press("Enter");
                            verifyStats(page, 3, "+846点", "282.0");
                            assertThat(page.locator("main")).containsText("無効化済み");
                            assertThat(page.locator("#role-history tr[data-round='6']")).hasCount(16);
                            page.locator("#stats-back").press("Enter");
                            assertThat(page.locator("#includeInactive")).isChecked();
                            assertThat(page.locator("[data-id='4']")).containsText("無効化済み");
                        } else {
                            registerPlayers(page);
                            page.getByText("プレイヤーを登録").click();
                            page.locator("input[name=name]").fill("丁");
                            page.getByText("登録する", new Page.GetByTextOptions().setExact(true)).click();
                            startGame(page, 6);
                            for (int n = 1; n <= 3; n++) saveRefillRound(page, n, Q);
                            selectSeatB(page);
                            chooseWithoutCards(page, 4, 4);
                            saveRefillRound(page, 4, Q);
                            deleteSecondDuringFifth(page, web.base(), db);
                            saveRefillRound(page, 2, Q);
                            // Although round 2 was saved last, the predecessor of round 5 is round 4.
                            confirmRefill(page, 5, "4");
                            saveRefillRound(page, 5, Q);
                            saveRefillRound(page, 6, Q);
                            assertThat(page.locator("#winners")).hasText("優勝：A");
                            assertThat(page.locator("#rankings .total-score"))
                                    .hasText(new String[]{"+840点", "-30点", "-810点"});
                            deleteCompletedSixth(page, web.base());
                        }
                    } catch (Exception | AssertionError failure) {
                        try { page.screenshot(new Page.ScreenshotOptions().setPath(report("delete-failure.png"))); }
                        catch (Exception captureFailure) { failure.addSuppressed(captureFailure); }
                        throw failure;
                    }
                }
            }
        }
        var games = new GameService(db);
        var summary = games.summary(1, null);
        org.assertj.core.api.Assertions.assertThat(summary.game().status()).isEqualTo("COMPLETED");
        org.assertj.core.api.Assertions.assertThat(summary.rounds()).extracting(r -> r.roundNo())
                .containsExactly(1, 2, 3, 4, 5, 6);
        org.assertj.core.api.Assertions.assertThat(summary.rounds()).extracting(r -> r.results().get(1).playerId())
                .containsExactly(1L, 1L, 1L, 4L, 4L, 4L);
        org.assertj.core.api.Assertions.assertThat(summary.rounds()).extracting(r -> r.dealer().playerId())
                .containsExactly(3L, 1L, 2L, 3L, 4L, 2L);
        org.assertj.core.api.Assertions.assertThat(games.personalStats(1).totalScore()).isEqualTo(-405);
        var substitute = games.personalStats(4);
        org.assertj.core.api.Assertions.assertThat(substitute.player().active()).isFalse();
        org.assertj.core.api.Assertions.assertThat(substitute.confirmedRoundCount()).isEqualTo(3);
        org.assertj.core.api.Assertions.assertThat(substitute.totalScore()).isEqualTo(846);
        org.assertj.core.api.Assertions.assertThat(external).isEmpty();
        Files.write(report("round-delete.txt"), List.of(
                "G6: Q x 4. D05/D04 cancellation preserved pending 1/2/3 and DB bytes. Deleted 2, replay 303.",
                "Refilled 2 with B=1, then confirmed 5 with B=4 from round 4. Completed A/C/B 840/-30/-810.",
                "Deactivated B=4, deleted 6, dropped 303. Manual inquiry, reopened and restarted with 5/6 saved.",
                "Inactive B=4 confirmed for 6 ALL-B. Final B/A/C 441/142/-583. Players 1/4 totals -405/846.",
                "External requests: " + external));
    }

    private static void saveRefillRound(Page page, int number, Allocation allocation) {
        saveRefillRound(page, number, allocation, number == 6 ? "#final-result" : "#next-round");
    }

    private static void saveRefillRound(Page page, int number, Allocation allocation, String next) {
        assertThat(page.locator("h1")).hasText("第" + number + "回戦");
        assertThat(page.locator(".round-title .eyebrow")).containsText("親 " + "ABC".charAt((number - 1) % 3));
        assertThat(page.locator("#selected-total")).hasText("0");
        selectHands(page, allocation.a(), allocation.b());
        page.locator("#advance").click();
        page.locator("#commit").click();
        assertThat(page.locator(".round-score")).hasText(allocation.scores());
        page.locator("#standings").click();
        page.locator(next).click();
    }

    private static void confirmRefill(Page page, int number, String playerB) {
        assertThat(page.locator("h1")).hasText("第" + number + "回戦の担当者確認");
        assertThat(page.locator("#selection")).hasCount(0);
        assertThat(page.locator("[name=playerAId]")).hasValue("3");
        assertThat(page.locator("[name=playerBId]")).hasValue(playerB);
        assertThat(page.locator("[name=playerCId]")).hasValue("2");
        page.getByText("この3人で入力へ").click();
        assertThat(page.locator(".assigned li").nth(1)).containsText("登録番号 " + playerB);
        assertThat(page.locator(".card input:checked")).hasCount(0);
    }

    private static void deleteSecondDuringFifth(Page page, String base, Path db) throws Exception {
        String old = page.url();
        var before = Files.readAllBytes(db);
        String target = base + "/games/1/rounds/2/delete";
        var submissions = new ArrayList<String>();
        page.onRequest(request -> {
            if (request.method().equals("POST") && request.url().equals(target)) submissions.add(request.postData());
        });
        for (int id : List.of(1, 2, 3)) page.locator(".card input[value='" + id + "']").check();
        for (boolean checkDiscard : List.of(false, true)) {
            page.locator("button[value=history]").click();
            page.locator("#choose-round-2").click();
            page.locator("#delete-round").click();
            assertThat(page.locator("#delete-round-form")).hasAttribute("action", "/games/1/rounds/2/delete");
            assertThat(page.locator("main")).containsText("第2回戦");
            for (String warning : List.of("この回戦の取り札・得点・役を削除します", "累計・順位・個人成績を再計算します", "復元はできません"))
                assertThat(page.locator("main")).containsText(warning);
            if (checkDiscard) {
                page.locator("#confirm-delete").press("Enter");
                var dialog = page.locator("#discard-round-input");
                assertThat(dialog).isVisible();
                assertThat(dialog).containsText("第5回戦");
                assertThat(dialog).containsText("第2回戦");
                verifyWidths(page, "d04-delete");
                page.locator("#cancel-discard").click();
                assertThat(dialog).isHidden();
            } else verifyWidths(page, "d05-delete");
            page.locator("#cancel-delete").click();
            page.locator("a[href$='/a']").first().click();
            assertThat(page).hasURL(old);
            assertThat(page.locator(".assigned")).containsText("丁");
            assertThat(page.locator("#summary a")).hasText("1月（3枚）");
            for (int id : List.of(1, 2, 3)) assertThat(page.locator(".card input[value='" + id + "']")).isChecked();
            org.assertj.core.api.Assertions.assertThat(submissions).isEmpty();
            org.assertj.core.api.Assertions.assertThat(Files.readAllBytes(db)).isEqualTo(before);
        }
        page.locator("button[value=history]").click();
        page.locator("#choose-round-2").click();
        page.locator("#delete-round").click();
        page.locator("#confirm-delete").click();
        var response = submitOnce(page, page.locator("#confirm-discard"), "処理中です。");
        org.assertj.core.api.Assertions.assertThat(response.url()).isEqualTo(target);
        org.assertj.core.api.Assertions.assertThat(response.status()).isEqualTo(303);
        org.assertj.core.api.Assertions.assertThat(submissions).containsExactly(response.request().postData());
        assertThat(page).hasURL(base + "/games/1/history");
        assertThat(page.locator("#deleted-round")).containsText("第2回戦");
        assertThat(page.locator("#rounds tr[data-round='2']")).containsText("未登録");
        assertThat(page.locator("#rounds tr[data-round='2'] .round-score")).hasCount(0);
        assertThat(page.locator("#rounds tr[data-round='4'] td[data-seat=B]")).containsText("丁");
        assertThat(page.locator("#rounds tr[data-round='4'] .running-score"))
                .hasText(new String[]{"+420点", "-405点", "-15点"});
        assertThat(page.locator("#next-dealer")).containsText("第2回戦");
        assertThat(page.locator("#next-dealer")).containsText("親 B");
        var deleted = Files.readAllBytes(db);
        org.assertj.core.api.Assertions.assertThat(page.request().get(old).status()).isEqualTo(404);
        org.assertj.core.api.Assertions.assertThat(postStatus(page, target, response.request().postData())).isEqualTo(303);
        page.reload();
        page.locator("#resume-round").click();
        confirmRefill(page, 2, "1");
        org.assertj.core.api.Assertions.assertThat(Files.readAllBytes(db)).isEqualTo(deleted);
    }

    private static void deleteCompletedSixth(Page page, String base) {
        page.getByText("新しい試合を始める").click();
        assertThat(page.locator("[data-id='1'] button[value^=rename]")).isEnabled();
        page.locator("[data-id='4'] button[value^=deactivate]").click();
        page.getByText("削除する", new Page.GetByTextOptions().setExact(true)).click();
        page.getByText("保存した試合を再開").click();
        page.locator("#game-1 a[href='/games/1/history']").click();
        page.locator("#choose-round-6").click();
        page.locator("#delete-round").click();
        assertThat(page.locator("#discard-round-input")).hasCount(0);
        String inquiry = page.locator("#delete-round-form [name=inquiryId]").inputValue();
        String target = base + "/games/1/rounds/6/delete";
        var replies = new ArrayList<Integer>();
        var failures = new ArrayList<String>();
        page.onRequestFailed(request -> { if (request.url().equals(target)) failures.add(request.failure()); });
        page.route(target, route -> {
            var response = route.fetch(new Route.FetchOptions().setMaxRedirects(0));
            replies.add(response.status());
            response.dispose();
            route.abort("connectionreset");
        });
        page.locator("#confirm-delete").click(new Locator.ClickOptions().setNoWaitAfter(true));
        page.waitForCondition(() -> !failures.isEmpty());
        page.unroute(target);
        org.assertj.core.api.Assertions.assertThat(replies).containsExactly(303);
        var recovery = page.context().newPage();
        recovery.navigate(base + "/");
        assertThat(recovery.locator("[data-id='1'] button[value^=rename]")).isDisabled();
        assertThat(recovery.locator("[data-id='1'] button[value^=deactivate]")).isDisabled();
        assertThat(recovery.locator("#last-delete-status")).hasAttribute("href", "/operations/" + inquiry + "/status");
        recovery.locator("#last-delete-status").click();
        recovery.locator("#delete-history").click();
        assertThat(recovery.locator("#deleted-round")).containsText("第6回戦");
        assertThat(recovery.locator("#rounds tr[data-round='6']")).containsText("未登録");
        assertThat(recovery.locator("#rankings .total-score")).hasText(new String[]{"+700点", "-25点", "-675点"});
        assertThat(recovery.locator("#final-result")).hasCount(0);
        recovery.navigate(base + "/games/1/final");
        assertThat(recovery).hasURL(base + "/games/1/summary");
        assertThat(recovery.locator("#next-dealer")).containsText("第6回戦");
    }

    /** S12 owns membership. Only the confirmation of a round determines who actually played. */
    @Test void packagedSubstitutionAndReturn() throws Exception {
        if (!WINDOWS) return;
        var work = work("substitution");
        var home = home(work, "home");
        var jar = stage(work, JAR);
        var db = database(home);
        var temp = Files.createDirectory(work.resolve("browser-tmp")).toString();
        var external = new ArrayList<String>();
        var q = SAVES.getFirst();
        try (var playwright = Playwright.create(new Playwright.CreateOptions()
                     .setEnv(Map.of("TEMP", temp, "TMP", temp, "TMPDIR", temp)));
             var browser = playwright.chromium().launch(new BrowserType.LaunchOptions()
                     .setArgs(List.of("--disable-background-networking", "--proxy-server=http://127.0.0.1:1")))) {
            for (boolean restart : List.of(false, true)) {
                try (var web = new PackagedApplication(restart ? "sub-restart" : "sub-web", work, home, jar, 0);
                     var context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1280, 800)
                             .setServiceWorkers(com.microsoft.playwright.options.ServiceWorkerPolicy.BLOCK))) {
                    web.await("READY");
                    restrictToServer(context, web.base(), external);
                    var page = context.newPage();
                    try {
                        page.navigate(web.base() + "/startup");
                        page.getByText("プレイヤー一覧・試合開始へ").click();
                        page.getByText("操作を開始する").click();
                        if (!restart) {
                            registerPlayers(page);
                            for (String name : List.of("丁", "戊")) {
                                page.getByText("プレイヤーを登録").click();
                                page.locator("input[name=name]").fill(name);
                                page.getByText("登録する", new Page.GetByTextOptions().setExact(true)).click();
                                assertThat(page.locator("#players")).containsText(name);
                            }
                            startGame(page, 3);
                            selectHands(page, q.a(), q.b());
                            saveAndAdvance(page, 1);
                            selectHands(page, q.a(), q.b());
                            page.locator("#advance").click();
                            page.getByText("Aを編集").click();
                            selectSeatB(page);
                            assertThat(page.locator(".substitute-row")).hasCount(3);
                            assertThat(page.locator("#current-player")).containsText("乙");
                            verifyWidths(page, "s12");
                            var choose = page.locator("[data-player='4'] button[command=show-modal]");
                            choose.press("Enter");
                            var dialog = page.locator("#change-4");
                            assertThat(dialog.locator("[data-impact]")).containsText("Bの札");
                            assertThat(dialog.locator("button[command=close]")).isFocused();
                            verifyWidths(page, "s12-d04");
                            page.keyboard().press("Escape");
                            assertThat(choose).isFocused();
                            page.locator("[data-player='1'] form button").click();
                            assertThat(page.locator("[role=status].validated")).containsText("変更なし");
                            assertThat(page.locator("#selected-total")).hasText("16");
                            selectSeatB(page);
                            choose.click();
                            dialog.locator("form button").click();
                            assertThat(page.locator("[role=status].validated")).containsText("交代予定");
                            assertThat(page.locator(".assigned")).containsText("丁");
                            assertThat(page.locator("#selected-total")).hasText("16");
                            page.locator("#advance").click();
                            assertThat(page.locator("#selected-total")).hasText("0");
                            page.locator(".card input:enabled").evaluateAll(
                                    "(cards, ids) => cards.forEach(c => { if (ids.includes(Number(c.value))) c.click() })", q.b());
                            page.locator("#advance").click();
                            saveAndAdvance(page, 2);
                            assertThat(page.locator(".assigned")).containsText("丁");
                            selectSeatB(page);
                            chooseWithoutCards(page, 5, 3);
                            assertThat(page.locator(".assigned")).containsText("戊");
                        } else {
                            page.getByText("保存した試合を再開").click();
                            page.locator("article[data-game-id='1'] button:has-text('この試合を再開')").click();
                            assertThat(page.locator("h1")).hasText("第3回戦の担当者確認");
                            assertThat(page.locator("[name=playerBId]")).hasValue("4");
                            assertThat(page.locator("[name=playerBId] option[value='5']")).containsText("戊");
                            page.getByText("この3人で入力へ").click();
                            selectSeatB(page);
                            assertThat(page.locator("[data-player='5']")).containsText("同じ枠へ復帰");
                            assertThat(page.locator("[data-player='1']")).containsText("同じ枠へ復帰");
                            chooseWithoutCards(page, 1, 3);
                            assertThat(page.locator(".assigned")).containsText("乙");
                            selectHands(page, q.a(), q.b());
                            saveAndAdvance(page, 3);
                        }
                    } catch (Exception | AssertionError failure) {
                        try { page.screenshot(new Page.ScreenshotOptions().setPath(report("substitution-failure.png"))); }
                        catch (Exception captureFailure) { failure.addSuppressed(captureFailure); }
                        throw failure;
                    }
                }
                if (!restart) {
                    var persisted = new GameService(db);
                    org.assertj.core.api.Assertions.assertThat(persisted.inProgressGameIds(5)).containsExactly(1L);
                    org.assertj.core.api.Assertions.assertThat(persisted.personalStats(5).confirmedRoundCount()).isZero();
                }
            }
        }
        var games = new GameService(db);
        var summary = games.summary(1, null);
        org.assertj.core.api.Assertions.assertThat(summary.game().participants()).hasSize(5);
        org.assertj.core.api.Assertions.assertThat(summary.rounds()).extracting(r -> r.dealer().playerId()).containsExactly(3L, 4L, 2L);
        org.assertj.core.api.Assertions.assertThat(summary.rounds()).extracting(r -> r.results().stream()
                .filter(p -> p.seatNo() == 2).findFirst().orElseThrow().playerId()).containsExactly(1L, 4L, 1L);
        org.assertj.core.api.Assertions.assertThat(summary.standings()).filteredOn(s -> s.seatNo() == 2)
                .extracting(s -> s.totalScore()).containsExactly(-405L);
        org.assertj.core.api.Assertions.assertThat(summary.changes()).hasSize(2);
        for (long id : List.of(1L, 4L, 5L)) {
            var stats = games.personalStats(id);
            long count = id == 1 ? 2 : id == 4 ? 1 : 0;
            org.assertj.core.api.Assertions.assertThat(stats.confirmedRoundCount()).isEqualTo(count);
            org.assertj.core.api.Assertions.assertThat(stats.totalScore()).isEqualTo(-135 * count);
            org.assertj.core.api.Assertions.assertThat(stats.averageScore()).isEqualTo(count == 0 ? null : -135.0);
        }
        org.assertj.core.api.Assertions.assertThat(external).isEmpty();
        Files.write(report("substitution.txt"), List.of("Game 1, Q x 3, B players 1,4,1. B total -405. Dealers 3,4,2.",
                "Restart after assigning 5. Recovered membership, actual candidate 4. Appearances 1=2 4=1 5=0.",
                "External requests: " + external));
    }

    private static void selectSeatB(Page page) {
        page.locator("button[value=substitute]").click();
        assertThat(page.locator("h1")).hasText("代打・復帰");
        page.locator(".assigned a[data-seat='2']").click();
        assertThat(page.locator(".assigned a[data-seat='2']")).hasAttribute("aria-current", "true");
    }

    private static void chooseWithoutCards(Page page, int player, int round) {
        page.locator("[data-player='" + player + "'] button[command=show-modal]").click();
        assertThat(page.locator("dialog[open] [data-impact]")).hasCount(0);
        page.locator("dialog[open] form button").click();
        assertThat(page.locator("h1")).hasText("第" + round + "回戦");
    }

    private static void saveAndAdvance(Page page, int round) {
        page.locator("#advance").click();
        page.locator("#commit").click();
        assertThat(page.locator(".round-score")).hasText(SAVES.getFirst().scores());
        page.locator("#standings").click();
        assertThat(page.locator("#rankings .total-score")).hasText(
                new String[]{"+" + 140 * round + "点", "-" + 5 * round + "点", "-" + 135 * round + "点"});
        if (round < 3) {
            page.locator("#next-round").click();
            assertThat(page.locator(".round-title .eyebrow")).containsText("親 " + "ABC".charAt(round));
        } else {
            page.locator("#final-result").click();
            assertThat(page.locator("#winners")).hasText("優勝：A");
        }
    }

    /** Independent JAR processes and browser sessions. All game operations come from Web forms. */
    @Test void packagedFullGameAndResume() throws Exception {
        if (!WINDOWS) return; // The first-run provider is Windows-only. S09 is blocked on Ubuntu above.
        var work = work("full-game");
        var home = home(work, "home");
        var jar = stage(work, JAR);
        var db = database(home);
        var temp = Files.createDirectory(work.resolve("browser-tmp")).toString();
        var external = new ArrayList<String>();
        var evidence = new ArrayList<String>();
        try (var playwright = Playwright.create(new Playwright.CreateOptions()
                     .setEnv(Map.of("TEMP", temp, "TMP", temp, "TMPDIR", temp)));
             var browser = playwright.chromium().launch(new BrowserType.LaunchOptions()
                     .setArgs(List.of("--disable-background-networking", "--proxy-server=http://127.0.0.1:1")))) {
            String oldInquiry = null;
            for (String run : List.of("game-web", "game-restart", "game-recovery")) {
                try (var web = new PackagedApplication(run, work, home, jar, 0);
                     var context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1280, 800)
                             .setServiceWorkers(com.microsoft.playwright.options.ServiceWorkerPolicy.BLOCK))) {
                    web.await("READY");
                    restrictToServer(context, web.base(), external);
                    var page = context.newPage();
                    try {
                        page.navigate(web.base() + "/startup");
                        page.getByText("プレイヤー一覧・試合開始へ").click();
                        if (run.equals("game-web")) {
                            page.getByText("操作を開始する").click();
                            registerPlayers(page);
                            startGame(page, 12);
                            playRounds(page, web.base(), 1, 12, 1, 12, evidence);
                            page.locator("#rankings [data-seat=A] .assignment a.player-name").press("Enter");
                            verifyStats(page, 12, "+1680点", "140.0");
                            assertThat(page.locator("#participation tr[data-game='1'] a[href*='?round=']")).hasCount(12);
                            assertThat(page.locator("#role-counts tr[data-role='OMOTE_SUGAWARA']")).containsText("12回");
                            page.locator("#stats-back").press("Enter");
                            assertThat(page).hasURL(web.base() + "/games/1/final");
                            evidence.add("S08 -> S13 player 3: 12 appearances, +1680, 140.0. Returned to S08.");
                            page.getByText("新しい試合を始める").click();
                            startGame(page, 3);
                            playRounds(page, web.base(), 2, 3, 1, 1, evidence);
                            page.locator(".card input[value='47'], .card input[value='48']").evaluateAll(
                                    "cards => cards.forEach(c => c.click())");
                            page.locator("#advance").click();
                            assertThat(page.locator(".card input:disabled")).hasCount(2);
                            evidence.add("Stop with game 2 round 2 unsaved at B");
                        } else if (run.equals("game-restart")) {
                            resumeWithSwitch(page, db);
                            evidence.add("Restart, S09, D04 cancel and switch, confirm game 2 round 2");
                            playRounds(page, web.base(), 2, 3, 2, 3, evidence);
                            page.locator("#history-link").click();
                            page.locator("a[href^='/games']:has-text('別の試合')").click();
                            var completed = page.locator("article[data-game-id='2']");
                            assertThat(completed).containsText("終了");
                            assertThat(completed.locator("form[action$='/resume']")).hasCount(0);
                            page.locator("article[data-game-id='3'] button:has-text('この試合を再開')").click();
                            confirmAssignment(page, 1);
                            assertThat(page.locator(".eyebrow")).containsText("試合番号 3");
                            assertThat(page.locator("#selected-total")).hasText("0");
                            evidence.add("Game 3 resumed at first round, no cards restored");
                            oldInquiry = verifyStaleTabAndSaveFailures(page, db);
                            evidence.add("Stale tab 409. Q retained after E07 (503), E09 UNKNOWN (409), read-only S13.");
                        } else {
                            var before = Files.readAllBytes(db);
                            assertThat(page.locator("#last-round-status, a[href^='/drafts/']")).hasCount(0);
                            page.navigate(web.base() + oldInquiry);
                            assertThat(page.locator("#operation-heading")).hasText("操作記録を確認できない");
                            page.locator("nav a[href*='includeInactive=true']").click();
                            page.locator("[data-id='3'] a[href*='/stats']").click();
                            verifyStats(page, 15, "+2100点", "140.0");
                            assertThat(page.locator("[role=alert]")).hasCount(0);
                            page.locator("#stats-back").click();
                            page.getByText("保存した試合を再開").click();
                            assertThat(page.locator("#game-3")).containsText("0／6回戦確定");
                            page.locator("#game-3 a[href='/games/3/history']").click();
                            assertThat(page.locator("#rounds .round-score")).hasCount(0);
                            assertThat(page.locator("#resume-round, #edit-round, #delete-round")).hasCount(0);
                            org.assertj.core.api.Assertions.assertThat(Files.readAllBytes(db)).isEqualTo(before);
                            evidence.add("Restart after UNKNOWN. Old inquiry unavailable, S13 15, game 3 still 0/6.");
                        }
                    } catch (Exception | AssertionError failure) {
                        try { page.screenshot(new Page.ScreenshotOptions().setPath(report("game-failure.png"))); }
                        catch (Exception captureFailure) { failure.addSuppressed(captureFailure); }
                        throw failure;
                    }
                }
            }
        }
        var games = new GameService(db);
        org.assertj.core.api.Assertions.assertThat(games.summary(1, null).rounds()).hasSize(12);
        org.assertj.core.api.Assertions.assertThat(games.summary(2, null).rounds()).hasSize(3);
        org.assertj.core.api.Assertions.assertThat(games.summary(3, null).rounds()).isEmpty();
        org.assertj.core.api.Assertions.assertThat(external).isEmpty();
        evidence.add("Persisted rounds: 12, 3, 0. External requests: " + external);
        Files.write(report("full-game.txt"), evidence);
    }

    /** The browser submits the actual forms. Only the isolated test DB supplies the two write faults. */
    private static String verifyStaleTabAndSaveFailures(Page page, Path db) throws Exception {
        var before = Files.readAllBytes(db);
        try (var stale = page.context().newPage()) {
            stale.navigate(page.url());
            stale.locator(".card input[value='48']").check();
            stale.locator(".card input[value='47']").check();
            selectHands(page, Q.a(), Q.b());
            var reverted = stale.waitForResponse(URI.create(stale.url()).resolve("selection").toString(),
                    () -> stale.locator("#advance").click());
            org.assertj.core.api.Assertions.assertThat(reverted.status()).isEqualTo(409);
            assertThat(stale.locator("[role=alert]")).isVisible();
        }
        page.locator("#advance").click();
        verifyHands(page, Q.a(), Q.b());
        org.assertj.core.api.Assertions.assertThat(Files.readAllBytes(db)).isEqualTo(before);
        String status = page.locator("#commit-status").getAttribute("href");
        failSave(page, db, false);
        assertThat(page.locator("[role=alert]")).containsText("E07");
        page.locator("a[href='" + status + "']").click();
        assertThat(page.locator("#operation-heading")).hasText("失敗確定");
        page.locator("#retry-round").click();
        verifyHands(page, Q.a(), Q.b());
        String retry = page.locator("#commit-status").getAttribute("href");
        org.assertj.core.api.Assertions.assertThat(retry).isNotEqualTo(status);
        failSave(page, db, true);
        assertThat(page.locator("[role=alert]")).containsText("E09");
        page.locator("a[href='" + retry + "']").click();
        assertThat(page.locator("#operation-heading")).hasText("結果不明");
        assertThat(page.locator("#retry-round")).hasCount(0);
        assertThat(page.locator("main")).containsText("再起動");
        page.locator("nav a[href*='includeInactive=true']").click();
        assertThat(page.locator("#setup, form[action='/session/start']")).hasCount(0);
        page.locator("[data-id='3'] a[href*='/stats']").click();
        verifyStats(page, 15, "+2100点", "140.0");
        assertThat(page.locator("[role=alert]")).containsText("更新を停止");
        assertThat(page.locator("#participation tr[data-game='3']")).containsText("担当なし");
        page.screenshot(new Page.ScreenshotOptions().setPath(report("s13-unknown.png")));
        return retry;
    }

    private static void failSave(Page page, Path db, boolean unknown) throws Exception {
        // ROLLBACK ends the SQLite transaction before the application's ROLLBACK can be confirmed.
        var database = new SqliteDatabase(db);
        database.transaction(true, connection -> {
            try (var statement = connection.createStatement()) {
                statement.execute("CREATE TRIGGER browser_fault AFTER INSERT ON captured_cards "
                        + "WHEN NEW.card_id=27 BEGIN SELECT RAISE(" + (unknown ? "ROLLBACK" : "ABORT") + ",'fixture'); END");
            }
            return null;
        });
        try {
            var before = Files.readAllBytes(db);
            var response = page.waitForResponse(URI.create(page.url()).resolve("commit").toString(),
                    () -> page.locator("#commit").click());
            org.assertj.core.api.Assertions.assertThat(response.status()).isEqualTo(unknown ? 409 : 503);
            org.assertj.core.api.Assertions.assertThat(Files.readAllBytes(db)).isEqualTo(before);
        } finally {
            database.transaction(true, connection -> {
                try (var statement = connection.createStatement()) { statement.execute("DROP TRIGGER browser_fault"); }
                return null;
            });
        }
    }

    private static void playRounds(Page page, String base, int game, int total, int first, int last,
            List<String> evidence) {
        var q = SAVES.getFirst();
        String root = base + "/games/" + game;
        String previousPost = null;
        for (int n = first; n <= last; n++) {
            assertThat(page.locator("h1")).hasText("第" + n + "回戦");
            var info = page.locator(".round-title .eyebrow");
            assertThat(info).containsText("試合番号 " + game);
            assertThat(info).containsText("全" + total + "回戦");
            assertThat(info).containsText("親 " + "ABC".charAt((n - 1) % 3));
            assertThat(page.locator(".assigned li")).hasText(new String[]{
                    "A　甲（登録番号 3）", "B　乙（登録番号 1）", "C　丙（登録番号 2）"});
            verifyRoundActions(page, n > 1);
            assertThat(page.locator("#selected-total")).hasText("0");
            if (game == 1 && n == 2) verifyHistoryReturn(page);
            if (game == 1 && n == 4) {
                String draft = page.url();
                var firstCard = page.locator(".card input[value='1']");
                firstCard.check();
                page.locator("button[value=history]").click();
                page.getByText("累計得点を見る").click();
                assertThat(page.locator("#next-round")).hasText("第4回戦の入力を続ける");
                assertThat(page.locator("form[action$='/drafts']")).hasCount(0);
                page.locator("a#next-round").click();
                assertThat(page).hasURL(draft);
                assertThat(firstCard).isChecked();
                firstCard.uncheck();
            }
            selectHands(page, q.a(), q.b());
            page.locator("#advance").click();
            if (game == 1 && n == 1) submitOnce(page, page.locator("#commit"), "保存処理中です。");
            else page.locator("#commit").click();
            assertThat(page).hasURL(root + "/rounds/" + n);
            assertThat(page.locator(".round-score")).hasText(q.scores());
            page.locator("#standings").click();
            assertThat(page).hasURL(root + "/summary");
            assertThat(page.locator("#rounds .round-score")).hasCount(3 * n);
            String[] totals = {"+" + 140 * n + "点", "-" + 5 * n + "点", "-" + 135 * n + "点"};
            assertThat(page.locator("#rankings .total-score")).hasText(totals);
            evidence.add("Game " + game + " round " + n + " Q, A/C/B: " + String.join(" ", totals));
            if (n < total) {
                assertThat(page.locator("#final-result")).hasCount(0);
                var next = page.locator("#next-round");
                assertThat(next).hasText("第" + (n + 1) + "回戦を始める");
                var accepted = game == 1 && n == 3 ? submitOnce(page, next, "処理中です。")
                        : page.waitForResponse(root + "/drafts", () -> next.press("Enter"));
                org.assertj.core.api.Assertions.assertThat(accepted.url()).isEqualTo(root + "/drafts");
                org.assertj.core.api.Assertions.assertThat(accepted.status()).isEqualTo(303);
                previousPost = accepted.request().postData();
                if (n == 1) org.assertj.core.api.Assertions.assertThat(postStatus(page, root + "/drafts", previousPost))
                        .isEqualTo(409);
            } else {
                assertThat(page.locator("#next-round")).hasCount(0);
                assertThat(page.locator("#next-dealer")).hasText("次回戦なし");
                org.assertj.core.api.Assertions.assertThat(postStatus(page, root + "/drafts", previousPost)).isEqualTo(409);
                page.locator("#final-result").click();
                assertThat(page).hasURL(root + "/final");
                assertThat(page.locator("#winners")).hasText("優勝：A");
                assertThat(page.locator("#rankings .total-score")).hasText(totals);
            }
        }
    }

    private static void verifyHistoryReturn(Page page) {
        String draft = page.url();
        for (int id : List.of(1, 2, 3)) page.locator(".card input[value='" + id + "']").check();
        page.locator("button[value=history]").click();
        assertThat(page.locator("h1")).hasText("試合履歴");
        assertThat(page.locator("#next-dealer")).containsText("親 B（乙）");
        page.locator("#rounds tr[data-round='1'] th a").click();
        assertThat(page.locator("h1")).hasText("回戦結果");
        assertThat(page.locator("#next-dealer")).containsText("親 B（乙）");
        page.locator("#history-link").click();
        assertThat(page.locator("#round-1")).isVisible();
        String detail = page.url();
        page.locator("#rounds tr[data-round='1'] [data-seat=B] a.player-name").press("Enter");
        verifyStats(page, 1, "-135点", "-135.0");
        page.locator("#stats-back").press("Enter");
        assertThat(page).hasURL(detail);
        page.locator("a[href$='/a']").first().click();
        assertThat(page).hasURL(draft);
        assertThat(page.locator("#selected-total")).hasText("3");
        for (int id : List.of(1, 2, 3)) {
            var card = page.locator(".card input[value='" + id + "']");
            assertThat(card).isChecked();
            card.uncheck();
        }
    }

    private static void resumeWithSwitch(Page page, Path db) throws Exception {
        assertThat(page.locator("a[href^='/drafts/']")).hasCount(0);
        page.getByText("操作を開始する").click();
        page.getByText("保存した試合を再開").click();
        assertThat(page.locator("article[data-game-id]")).hasCount(2);
        var completed = page.locator("article[data-game-id='1']");
        assertThat(completed.locator("form[action$='/resume']")).hasCount(0);
        completed.locator("a[href='/games/1/final']").click();
        assertThat(page.locator("#rankings .total-score")).hasText(new String[]{"+1680点", "-60点", "-1620点"});
        page.getByText("新しい試合を始める").click();
        startGame(page, 6);
        var before = Files.readAllBytes(db);
        String old = page.url();
        page.locator(".card input[value='1']").check();
        page.locator("button[value=games]").click();
        assertThat(page.locator("article[data-game-id]")).hasCount(3);
        verifyWidths(page, "s09");
        var resume = page.locator("article[data-game-id='2'] button:has-text('この試合を再開')");
        resume.click();
        var dialog = page.locator("dialog[open]");
        assertThat(dialog).isVisible();
        verifyWidths(page, "s09-d04");
        dialog.getByText("取消").click();
        assertThat(dialog).hasCount(0);
        page.locator("a[href$='/a']").first().click();
        assertThat(page).hasURL(old);
        assertThat(page.locator(".card input[value='1']")).isChecked();
        page.locator("button[value=games]").click();
        resume.click();
        dialog.getByText("準備成功後に切り替える").click();
        confirmAssignment(page, 2);
        org.assertj.core.api.Assertions.assertThat(page.request().get(old).status()).isEqualTo(404);
        org.assertj.core.api.Assertions.assertThat(Files.readAllBytes(db)).isEqualTo(before);
    }

    private static void confirmAssignment(Page page, int round) {
        assertThat(page.locator("h1")).hasText("第" + round + "回戦の担当者確認");
        assertThat(page.locator("#selection")).hasCount(0);
        assertThat(page.locator("[name=playerAId]")).hasValue("3");
        assertThat(page.locator("[name=playerBId]")).hasValue("1");
        assertThat(page.locator("[name=playerCId]")).hasValue("2");
        page.getByText("この3人で入力へ").click();
        assertThat(page.locator("h1")).hasText("第" + round + "回戦");
    }

    private static List<String> verifySavedResults(Page page, String base, Allocation allocation, boolean restart) {
        var tables = new ArrayList<String>();
        page.locator("#standings").press("Enter");
        assertThat(page).hasURL(base + "/games/1/summary");
        assertThat(page.locator("h1")).hasText("累計得点");
        if (restart) assertThat(page.locator("#next-round")).isDisabled();
        else assertThat(page.locator("#next-round")).isEnabled();
        assertThat(page.locator("#next-dealer")).containsText("親 B");
        assertThat(page.locator("#final-result")).hasCount(0);
        assertThat(page.locator("#rankings .rank")).hasText(new String[]{"1位", "2位", "3位"});
        assertThat(page.locator("#rankings .total-score")).hasText(new String[]{"+140点", "-5点", "-135点"});
        assertThat(page.locator("#rounds .round-score")).hasText(allocation.scores());
        assertThat(page.locator("#rounds tr[data-round='2']")).containsText("未登録");
        tables.add(page.locator("#rankings").innerText());
        tables.add(page.locator("#rounds").innerText());
        page.locator("#history-link").click();
        assertThat(page).hasURL(base + "/games/1/history");
        assertThat(page.locator("h1")).hasText("試合履歴");
        assertThat(page.locator("#rounds .running-score")).hasText(allocation.scores());
        assertThat(page.locator("#rounds .running-rank")).hasText(new String[]{"1位", "3位", "2位"});
        tables.add(page.locator("#rounds").innerText());
        page.locator("#rounds a[href='/games/1/rounds/1']").click();
        assertThat(page).hasURL(base + "/games/1/rounds/1");
        assertThat(page.locator(".round-score")).hasText(allocation.scores());
        return tables;
    }

    private static void startGame(Page page, int total) {
        for (int id : List.of(3, 1, 2)) page.locator("[data-id='" + id + "'] .select-player").click();
        page.locator("[name=totalRounds]").selectOption(String.valueOf(total));
        page.locator("#start-game").click();
        page.getByText("試合を開始する").click();
        assertThat(page.locator("h1")).hasText("第1回戦");
    }

    private static Page saveFromReview(Page page, String base, String result, Allocation allocation) {
        startGame(page, 3);
        String commit = URI.create(page.url()).resolve("commit").toString();
        boolean q = allocation.label().equals("Q");
        if (q) {
            selectHands(page, ALL.subList(0, 14), ALL.subList(16, 30));
            page.locator("#advance").click();
            assertThat(page.locator("#commit")).isEnabled();
            String old = formData(page, "#commit-round");
            page.getByText("Aを編集").click();
            for (int id : List.of(15, 16)) page.locator(".card input[value='" + id + "']").check();
            page.locator("#advance").click();
            page.locator("#impact button[value=approve]").click();
            for (int id : List.of(31, 32)) page.locator(".card input[value='" + id + "']").check();
            page.locator("#advance").click();
            org.assertj.core.api.Assertions.assertThat(postStatus(page, commit, old)).isEqualTo(409);
        } else selectHands(page, allocation.a(), allocation.b());
        page.locator("#advance").click();
        verifyHands(page, allocation.a(), allocation.b());
        String review = page.url();
        String body = formData(page, "#commit-round");
        if (allocation.label().equals("ZERO")) {
            var recovery = inquireAfterDroppedReply(page, base, commit);
            recovery.getByText("保存済みの回戦を確認する", new Page.GetByTextOptions().setExact(true)).click();
            org.assertj.core.api.Assertions.assertThat(recovery.request().get(review).status()).isEqualTo(404);
            return recovery;
        } else {
            var accepted = page.waitForResponse(commit, () -> {
                if (q) page.locator("#commit").evaluate("""
                        button => {
                          button.click();
                          if (!button.disabled || !document.querySelector('#commit-progress').textContent.includes('処理中'))
                            throw Error('repeated submit not blocked');
                          button.click();
                        }
                        """);
                else page.locator("#commit").press("Enter");
            });
            org.assertj.core.api.Assertions.assertThat(accepted.status()).isEqualTo(303);
            assertThat(page).hasURL(result);
            if (q) org.assertj.core.api.Assertions.assertThat(postStatus(page, commit, body)).isEqualTo(303);
        }
        org.assertj.core.api.Assertions.assertThat(page.request().get(review).status()).isEqualTo(404);
        return page;
    }

    // Drop only the browser's reply after observing the real server's 303.
    private static Page inquireAfterDroppedReply(Page page, String base, String commit) {
        String status = page.locator("#commit-status").getAttribute("href");
        var failures = new ArrayList<String>();
        var responses = new ArrayList<Integer>();
        page.onRequestFailed(request -> { if (request.url().equals(commit)) failures.add(request.failure()); });
        page.route(commit, route -> {
            var response = route.fetch(new Route.FetchOptions().setMaxRedirects(0));
            responses.add(response.status());
            response.dispose();
            route.abort("connectionreset");
        });
        page.locator("#commit").click(new Locator.ClickOptions().setNoWaitAfter(true));
        page.waitForCondition(() -> !failures.isEmpty());
        page.unroute(commit);
        org.assertj.core.api.Assertions.assertThat(responses).containsExactly(303);
        var recovery = page.context().newPage();
        recovery.navigate(base + "/");
        assertThat(recovery.locator("#last-round-status")).hasAttribute("href", status);
        recovery.locator("#last-round-status").click();
        assertThat(recovery.locator("main")).containsText("保存成功");
        return recovery;
    }

    private static void verifySavedRound(Page page, Path db, int game, Allocation allocation) throws Exception {
        var service = new GameService(db);
        var summary = service.summary(game, null); // rechecks saved assignments, points and roles via Phase1
        org.assertj.core.api.Assertions.assertThat(summary.rounds()).hasSize(1);
        var players = summary.rounds().getFirst().results();
        var c = ALL.stream().filter(id -> !allocation.a().contains(id) && !allocation.b().contains(id)).toList();
        org.assertj.core.api.Assertions.assertThat(players).extracting(p -> p.cardIds()).containsExactly(allocation.a(), allocation.b(), c);
        assertThat(page.locator(".round-title .validated")).hasText("保存済み");
        assertThat(page.locator(".round-title .eyebrow")).hasText("試合番号 " + game + "　第1回戦／3");
        assertThat(page.locator("#current-dealer")).containsText("甲");
        assertThat(page.locator("#next-dealer")).containsText("B");
        assertThat(page.locator("#round-total")).containsText("0点");
        assertThat(page.locator("#standings")).hasAttribute("href", "/games/" + game + "/summary");
        assertThat(page.locator("#history-link")).hasAttribute("href", "/games/" + game + "/history?round=1#round-1");
        assertThat(page.locator(".player-name")).hasText(new String[]{"甲", "乙", "丙"});
        assertThat(page.locator(".round-score")).hasText(allocation.scores());
        for (var player : players) {
            var seat = page.locator(".result-seat[data-seat='" + "ABC".charAt(player.seatNo() - 1) + "']");
            var score = player.score();
            assertThat(seat.locator(".player-name")).hasText(player.nameAtGame());
            assertThat(seat.locator(".card-count")).hasText(score.cardCount() + "枚");
            assertThat(seat.locator(".card-points")).hasText(score.cardPoints() + "点");
            assertThat(seat.locator(".yaku-points")).hasText(score.yakuPoints() + "点");
            assertThat(seat.locator(".round-score")).hasText((score.roundScore() > 0 ? "+" : "") + score.roundScore() + "点");
            if (!player.cardIds().isEmpty()) {
                seat.locator("summary").click();
                assertThat(seat.locator("details p")).hasText(String.join("・",
                        player.cardIds().stream().map(String::valueOf).toList()));
            }
            if (player.roles().isEmpty()) assertThat(seat).containsText("成立役なし");
            else {
                assertThat(seat.locator(".roles li")).hasCount(player.roles().size());
                for (var role : player.roles()) {
                    var row = seat.locator(".roles li" + (role.applied() ? ":not(.excluded)" : ".excluded"))
                            .filter(new Locator.FilterOptions().setHasText(role.name()));
                    assertThat(row).containsText(role.points() + "点");
                    assertThat(row).containsText(role.applied() ? "加算" : "加算対象外");
                }
            }
        }
        if (allocation.label().startsWith("ALL")) {
            assertThat(page.locator(".roles li")).hasCount(16);
            assertThat(page.locator(".roles li.excluded")).hasCount(5);
        }
    }

    private static int postStatus(Page page, String url, String data) {
        return page.request().post(url, com.microsoft.playwright.options.RequestOptions.create()
                .setHeader("Content-Type", "application/x-www-form-urlencoded")
                .setData(data).setMaxRedirects(0)).status();
    }

    private static void checkPost(Page page, String root, String body, String to, int expected) {
        org.assertj.core.api.Assertions.assertThat(postStatus(page, root + "selection", body + "&to=" + to))
                .isEqualTo(expected);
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
