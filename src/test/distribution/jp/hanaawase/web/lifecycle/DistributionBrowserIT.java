package jp.hanaawase.web.lifecycle;

import com.microsoft.playwright.*;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
                    if (WINDOWS) verifySetup(page, web.base(), database(home));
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
        page.locator("button[value=setup]").click();
        page.locator("[data-id='1'] a[href$='/stats']").click();
        assertThat(page.locator("main")).containsText("この画面は準備中です");
        page.getByText("プレイヤー一覧へ戻る").click();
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
        assertThat(page.locator("#commit")).isDisabled();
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
        for (var ids : List.of(a, b)) {
            page.locator(".card input:enabled").evaluateAll(
                    "(cards, ids) => cards.forEach(c => { if (ids.includes(Number(c.value))) c.click() })", ids);
            assertThat(page.locator("#selected-total")).hasText(String.valueOf(ids.size()));
            page.locator("#advance").click();
        }
        verifyCards(page, "#remaining [data-seat=C]", ALL.stream().filter(id -> !a.contains(id) && !b.contains(id)).toList());
        assertThat(page.locator("main")).containsText("全16役");
        assertThat(page.locator("main")).containsText("IDの違いだけなら訂正不要");
        assertThat(page.locator("main")).containsText("枚数差");
        if (fixture.equals("Q")) verifyReviewWidths(page, "s04");
        page.locator("#advance").click();
        verifyHands(page, a, b);
        assertThat(page.locator("[data-seat=A]")).containsText("一花");
        assertThat(page.locator("[data-seat=B]")).containsText("二郎");
        assertThat(page.locator("[data-seat=C]")).containsText("三郎");
        if (fixture.equals("Q")) verifyReviewWidths(page, "s05");
        org.assertj.core.api.Assertions.assertThat(Files.readAllBytes(db)).isEqualTo(before);
        page.getByText("開始画面へ／操作終了へ").click();
        assertThat(page).hasURL(base + "/");
        page.locator("[name=approved]").check();
        page.getByText("操作セッションを終了する").click();
    }

    private static void verifyReviewWidths(Page page, String screen) throws Exception {
        for (int width : List.of(768, 1024, 1280, 1920)) {
            page.setViewportSize(width, width == 1920 ? 1080 : 800);
            org.assertj.core.api.Assertions.assertThat(page.evaluate("document.documentElement.scrollWidth <= innerWidth"))
                    .as("%s at %dpx", screen, width).isEqualTo(true);
            if (screen.equals("s05")) {
                var columns = page.locator(".captured").evaluateAll(
                        "panels => new Set(panels.map(p => p.getBoundingClientRect().left)).size");
                org.assertj.core.api.Assertions.assertThat(columns).isEqualTo(width == 768 ? 1 : 3);
            }
            page.screenshot(new Page.ScreenshotOptions().setFullPage(true).setPath(report(screen + "-q-" + width + ".png")));
        }
        page.setViewportSize(1280, 800);
    }

    private static void verifyHands(Page page, List<Integer> a, List<Integer> b) {
        assertThat(page.locator("#review .captured")).hasCount(3);
        for (String text : List.of("未保存", "合計48枚", "重複なし", "月別枚数：正常", "未実装", "全16役", "非同等札"))
            assertThat(page.locator("main")).containsText(text);
        assertThat(page.locator("#commit")).isDisabled();
        assertThat(page.locator("[name=cardIds], form[action$='/commit']")).hasCount(0);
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

    /** Test-only EDIT seed. No production edit-start URL is exposed. */
    @Test void editBrowserUsesTheSameInputWithoutNormalNavigation() throws Exception {
        if (!WINDOWS) return; // Formal READY requires the Windows provider.
        var fixture = new WebReadinessIntegrationTest();
        fixture.setup();
        var database = SqliteDatabase.initialize(fixture.db, ROOT);
        var cli = new GameService(fixture.db);
        for (String name : List.of("甲", "乙", "丙")) cli.registerPlayer(name);
        var players = List.of(1L, 2L, 3L);
        cli.startGame(6, players);
        cli.startGame(6, players);
        cli.saveRound(new RoundInput(2, 1, List.of(new PlayerCards(1, ALL.subList(0, 16)),
                new PlayerCards(2, ALL.subList(16, 32)), new PlayerCards(3, ALL.subList(32, 48)))), false);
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
                    new BaseSnapshot("a".repeat(64)), new ReturnContext(Screen.S10, null, 1L, 2, 0));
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
            verifyHands(page, List.of(), List.of());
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
            // S10 itself is a later step. Only check the server-selected return destination.
            org.assertj.core.api.Assertions.assertThat(URI.create(base).resolve(cancelled.headers().get("location")).toString())
                    .isEqualTo(base + "/games/1/history");
            org.assertj.core.api.Assertions.assertThat(service.view(owner).inputs().edit()).isNull();
        }
        org.assertj.core.api.Assertions.assertThat(Files.readAllBytes(fixture.db)).isEqualTo(before);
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
            page.setViewportSize(width, 800);
            assertThat(page.locator("h1")).hasText("第2回戦");
            assertThat(page.locator("main")).containsText("試合番号 2");
            assertThat(page.locator("main")).containsText("親 B");
            assertThat(page.locator(".assigned li")).hasText(new String[]{
                    "A　甲（登録番号 1）", "B　乙（登録番号 2）", "C　丙（登録番号 3）"});
            assertThat(page.locator(".round-actions button:disabled")).hasText(new String[]{"履歴", "再開", "修正", "代打"});
            assertThat(page.locator("main")).containsText("4機能は準備中");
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
                new ReturnContext(Screen.S02, origin.id(), 2L, 2, 0));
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
        verifyHands(page, ALL.subList(0, 18), ALL.subList(18, 32));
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
        verifyHands(page, List.of(1, 2, 9, 10), List.of(5, 6, 7, 8));
    }

    /** Isolated confirmed NEW. Send the production POST without exposing a save form on S05. */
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
            page.getByText("保存済みの回戦を確認する").click();
            assertThat(page).hasURL(base + "/games/1/rounds/1");
            assertThat(page.locator("main")).containsText("140点");
            org.assertj.core.api.Assertions.assertThat(service.view(owner)).isEqualTo(saved);
            page.screenshot(new Page.ScreenshotOptions().setPath(report("saved-round-fixture.png")));
        }
        org.assertj.core.api.Assertions.assertThat(cli.game(1).confirmedRoundCount()).isOne();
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
