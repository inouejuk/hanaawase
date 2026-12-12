package jp.hanaawase.web.lifecycle;

import jakarta.servlet.http.*;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.sql.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import jp.hanaawase.lifecycle.*;
import jp.hanaawase.persistence.*;
import jp.hanaawase.web.WebApplication;
import jp.hanaawase.web.application.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
import static org.assertj.core.api.Assertions.*;

/** Full Spring/HTTP pipeline; only dependency faults and probe handlers live in test sources. */
class WebReadinessIntegrationTest {
    Path root, home, db;
    @BeforeEach void setup() throws Exception {
        Path parent = Path.of("build/phase2-verification/step05-4-D/http").toAbsolutePath(); Files.createDirectories(parent);
        root = Files.createTempDirectory(parent, "run-"); home = Files.createDirectory(root.resolve("home")); db = root.resolve("保存先 & marker.db");
    }
    Path registry() { return home.resolve(".hanaawase/config/database-state.json"); }
    HttpClient browser() { return HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build(); }
    class Web implements AutoCloseable {
        final ApplicationLifecycle life; final ConfigurableApplicationContext context; final int port;
        Web(ApplicationLifecycle life) {
            this.life = life;
            var app = new SpringApplication(WebApplication.class, Probes.class);
            app.addInitializers(c -> ((GenericApplicationContext)c).registerBean("applicationLifecycle", ApplicationLifecycle.class, () -> life,
                    definition -> definition.setDestroyMethodName("close")));
            context = app.run("--server.port=0", "--spring.main.banner-mode=off", "--logging.level.root=ERROR",
                    "--server.tomcat.basedir=" + root.resolve("tomcat-" + UUID.randomUUID()));
            port = Integer.parseInt(Objects.requireNonNull(context.getEnvironment().getProperty("local.server.port")));
        }
        HttpResponse<String> get(HttpClient client, String path) throws Exception {
            return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(5)).GET().build(), HttpResponse.BodyHandlers.ofString());
        }
        HttpResponse<String> post(HttpClient client, String path, String csrf) throws Exception {
            return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(5))
                    .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString("_csrf=" + csrf)).build(), HttpResponse.BodyHandlers.ofString());
        }
        String await(String state) throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30); String html = "";
            var client = browser();
            while (System.nanoTime() < deadline) {
                html = get(client, "/startup/status").body();
                if (html.contains("data-startup-state=\"" + state + "\"")) return html;
                Thread.sleep(20);
            }
            throw new AssertionError("Startup state missing: " + state + "; lifecycle=" + life.state() + "; " + life.failure());
        }
        Probe probe() { return context.getBean(Probe.class); }
        RoundDraftService service() { return context.getBean(RoundDraftService.class); }
        @Override public void close() { context.close(); }
    }
    @Test void automaticCreationRegisteredDataRestartAndOldOperationRejectionUseTheRealWebStartup() throws Exception {
        Path target; String boot; String csrf; FormStore.Form oldForm;
        var browser = browser();
        try (var web = new Web(new ApplicationLifecycle(home, null))) {
            String html = web.await("READY"); assertThat(html).contains("利用準備完了", "利用準備が完了しました").doesNotContain("<form", "<script", "repair-registry", "retry-initialization");
            target = web.life.internalUsageStatus().request().target();
            var record = RegistryCodec.decode(Files.readAllBytes(registry()));
            assertThat(record.state()).isEqualTo(DatabaseUsageRecord.State.READY); assertThat(record.history()).hasSize(2);
            assertThat(web.get(browser, "/players/__readiness/read").body()).isEqualTo("48");
            csrf = web.get(browser, "/__readiness_csrf").body();
            var owner = UpdateCoordinator.caller(web.probe().session); web.service().coordinator().start(owner);
            boot = web.service().view(owner).operation().bootId().toString();
            oldForm = web.service().prepareAction(owner, InputModels.Action.RENAME_PLAYER, InputModels.Target.player(1));
            web.service().issue(owner, oldForm, InputModels.Action.RENAME_PLAYER);
            assertThat(web.post(browser, "/drafts/direct/save", csrf).statusCode()).isEqualTo(503);
            assertThat(web.post(browser, "/players", csrf).statusCode()).isEqualTo(400);
            byte[] saved = Files.readAllBytes(registry());
            for (int i = 0; i < 3; i++) assertThat(web.get(browser, "/startup").statusCode()).isEqualTo(200);
            assertThat(Files.readAllBytes(registry())).isEqualTo(saved);
        }
        var service = new GameService(target);
        for (String name : List.of("A", "B", "C")) service.registerPlayer(name);
        service.startGame(3, List.of(1L, 2L, 3L)); service.saveRound(jp.hanaawase.io.RoundJsonReader.read(Path.of("examples/round-1.json")), false);
        byte[] bytes = Files.readAllBytes(target); var modified = Files.getLastModifiedTime(target);
        try (var web = new Web(new ApplicationLifecycle(home, null))) {
            web.await("READY");
            assertThat(web.life.startupDecision().candidate()).isEqualTo(DatabaseStartupDecision.Candidate.EXISTING_USE);
            assertThat(web.life.internalUsageStatus().preparation()).isNull();
            assertThat(web.post(browser, "/players", csrf).statusCode()).isEqualTo(403);
            web.get(browser, "/__readiness_csrf"); var owner = UpdateCoordinator.caller(web.probe().session);
            assertThat(web.service().view(owner).operation().bootId().toString()).isNotEqualTo(boot);
            assertThat(web.service().view(owner).inputs().fresh()).isNull(); assertThat(web.service().view(owner).inputs().edit()).isNull();
            assertThat(web.service().view(owner).inputs().unaccepted()).isEmpty();
            web.service().coordinator().start(owner);
            assertThatThrownBy(() -> web.service().issue(owner, oldForm, InputModels.Action.RENAME_PLAYER)).isInstanceOf(UpdateRejectedException.class);
        }
        assertThat(Files.readAllBytes(target)).isEqualTo(bytes); assertThat(Files.getLastModifiedTime(target)).isEqualTo(modified);
    }
    @Test void unregisteredExistingDatabaseIsRegisteredAndItsAllowedPathIsHtmlEscaped() throws Exception {
        SqliteDatabase.initialize(db, Path.of(".")); new GameService(db).registerPlayer("preserved"); byte[] bytes = Files.readAllBytes(db);
        try (var web = new Web(new ApplicationLifecycle(home, db.toString()))) {
            String html = web.await("READY");
            assertThat(html).contains("保存先 &amp; marker.db").doesNotContain("保存先 & marker.db", "initializing.db", "database-state.json", "SQLException");
            assertThat(web.life.internalUsageStatus().registry().record().history().getFirst().action()).isEqualTo(DatabaseUsageRecord.Action.REGISTER_EXISTING);
            assertThat(web.life.internalUsageStatus().preparation()).isNull();
        }
        assertThat(Files.readAllBytes(db)).isEqualTo(bytes);
    }
    @ParameterizedTest @ValueSource(strings = {"STARTING", "INITIALIZING", "VALIDATING"})
    void httpRemainsAvailableAtAcknowledgedStartupBoundariesAndAllBusinessEntrancesStayClosed(String state) throws Exception {
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        if (state.equals("VALIDATING")) SqliteDatabase.initialize(db, Path.of("."));
        var inspection = new DatabaseStartupDecision.Hooks() {
            void waitHere() throws Exception { entered.countDown(); if (!release.await(30, TimeUnit.SECONDS)) throw new AssertionError("release missing"); }
            @Override public void beforeLock(Path target) throws Exception { if (state.equals("STARTING")) waitHere(); }
            @Override public DatabaseVerifier.Result verify(LifecycleProcessLock l, DatabaseProcessLock d) throws Exception {
                if (state.equals("VALIDATING")) waitHere(); return DatabaseStartupDecision.Hooks.super.verify(l, d);
            }
        };
        var execution = new DatabaseUsagePreparation.Hooks() {
            @Override public void boundary(DatabaseUsagePreparation.Status s) throws Exception {
                if (state.equals("INITIALIZING") && s.stage().equals("START_RECORDED")) { entered.countDown(); if (!release.await(30, TimeUnit.SECONDS)) throw new AssertionError("release missing"); }
            }
        };
        var life = new ApplicationLifecycle(home, state.equals("VALIDATING") ? db.toString() : null, false, null, inspection, execution);
        Web web = new Web(life);
        try (web) {
          try {
            assertThat(entered.await(20, TimeUnit.SECONDS)).isTrue(); var client = browser();
            assertThat(web.get(client, "/startup").body()).contains("data-startup-state=\"" + state + "\"");
            byte[] record = Files.exists(registry()) ? Files.readAllBytes(registry()) : null;
            for (String path : List.of("/players/__readiness/read", "/players/__readiness/form", "/games/1/history", "/drafts/direct", "/session/start", "/")) {
                var response = web.get(client, path); assertThat(response.statusCode()).isEqualTo(302); assertThat(response.headers().firstValue("Location").orElseThrow()).endsWith("/startup");
            }
            String csrf = web.get(client, "/__readiness_csrf").body();
            for (String path : List.of("/players", "/games", "/session/start", "/drafts/direct/save", "/startup")) {
                assertThat(web.post(client, path, csrf).statusCode()).isEqualTo(503);
                assertThat(web.post(client, path, "invalid").statusCode()).isEqualTo(403);
            }
            assertThat(web.get(client, "/operations/" + UUID.randomUUID() + "/status").statusCode()).isEqualTo(200);
            assertThat(web.probe().reads).hasValue(0); assertThat(web.probe().forms).hasValue(0);
            for (int i = 0; i < 3; i++) assertThat(web.get(client, "/startup/status").body()).contains("data-startup-state=\"" + state + "\"");
            if (record != null) assertThat(Files.readAllBytes(registry())).isEqualTo(record); else assertThat(Files.exists(registry())).isFalse();
          } finally { release.countDown(); }
          web.await("READY"); assertThat(web.life.internalUsageStatus().successSave().outcome()).isEqualTo(DatabaseUsageRegistry.Outcome.SAVED);
        }
    }
    @Test void recoveryStopsFormIssuanceWhileReadyAndReadOnlyInquiriesRemainAvailable() throws Exception {
        try (var web = new Web(new ApplicationLifecycle(home, null))) {
            web.await("READY"); var client = browser(); web.get(client, "/__readiness_csrf");
            var owner = UpdateCoordinator.caller(web.probe().session); var coord = web.service().coordinator(); coord.start(owner);
            assertThat(web.get(client, "/players/__readiness/form").statusCode()).isEqualTo(200);
            assertThat(web.probe().forms).hasValue(1);
            assertThatThrownBy(() -> coord.prepare(owner, p -> { throw new IllegalStateException("SELECT diagnostic-secret"); })).isInstanceOf(IllegalStateException.class);
            assertThat(web.get(client, "/players/__readiness/form").statusCode()).isEqualTo(409); assertThat(web.probe().forms).hasValue(1);
            assertThat(web.get(client, "/players/__readiness/read").body()).isEqualTo("48");
            assertThat(web.get(client, "/startup/status").body()).contains("data-startup-state=\"READY\"", "更新停止中").doesNotContain("SELECT", "diagnostic-secret", "Exception");
            assertThat(web.get(client, "/operations/" + UUID.randomUUID() + "/recovery").statusCode()).isEqualTo(200);
            assertThat(coord.recoveryRequired()).isTrue();
        }
    }
    @ParameterizedTest @ValueSource(strings = {"start-write", "temporary", "publishAfter", "publishedValidation", "success-write", "close"})
    void realWebStartupFailureNeverExposesDiagnosticsOrAllowsBusinessWork(String fault) throws Exception {
        var inspection = new DatabaseStartupDecision.Hooks() {
            @Override public DatabaseUsageRegistry registry(LifecycleProcessLock l) throws IOException {
                return new DatabaseUsageRegistry(l, new DatabaseUsagePreparationTest.RegistryFault(fault));
            }
        };
        var execution = new DatabaseUsagePreparation.Hooks() {
            @Override public DatabasePreparation preparation() throws Exception { return new DatabasePreparation(DatabaseResources.load(), new DatabaseUsagePreparationTest.FaultIO(fault)); }
        };
        var life = new ApplicationLifecycle(home, null, false, null, inspection, execution);
        try (var web = new Web(life)) {
            String html = web.await("FAILED");
            assertThat(html).contains("安全のため停止中").doesNotContain("SQLException", "IOException", "SELECT", "injected", "initializing.db", "database-state.json", "retry-initialization", "repair-registry");
            assertThat(web.get(browser(), "/players/__readiness/form").statusCode()).isEqualTo(302);
            if (fault.equals("start-write") || fault.equals("temporary")) assertThat(Files.exists(life.internalUsageStatus().request().target())).isFalse();
            if (fault.equals("publishAfter") || fault.equals("publishedValidation") || fault.equals("success-write")) assertThat(Files.exists(life.internalUsageStatus().request().target())).isTrue();
            assertThat(web.context.getBean(ReadinessGuard.class).isReady()).isFalse();
            if (fault.equals("close")) assertThat(html).contains("接続の終了を確認できません");
        }
        if (fault.equals("close")) {
            assertThat(life.state()).isEqualTo(ApplicationLifecycle.State.CLOSE_UNCONFIRMED);
            assertThatThrownBy(() -> LifecycleProcessLock.acquire(home)).isInstanceOf(IOException.class);
            assertThatThrownBy(() -> DatabaseProcessLock.acquire(life.internalUsageStatus().request().target())).isInstanceOf(IOException.class);
        }
    }
    @Test void initializationShutdownKeepsBothLocksUntilTheAcknowledgedOperationFinishes() throws Exception {
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        var life = new ApplicationLifecycle(home, null, false, null, new DatabaseStartupDecision.Hooks() { }, new DatabaseUsagePreparation.Hooks() {
            @Override public void boundary(DatabaseUsagePreparation.Status s) throws Exception { if (s.stage().equals("START_RECORDED")) { entered.countDown(); if (!release.await(30, TimeUnit.SECONDS)) throw new AssertionError("release missing"); } }
        });
        var web = new Web(life);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            assertThat(entered.await(20, TimeUnit.SECONDS)).isTrue();
            var close = pool.submit(web::close);
            try {
                assertThatThrownBy(() -> LifecycleProcessLock.acquire(home)).isInstanceOf(IOException.class);
                assertThatThrownBy(() -> DatabaseProcessLock.acquire(life.internalUsageStatus().request().target())).isInstanceOf(IOException.class);
                assertThat(close.isDone()).isFalse();
            } finally { release.countDown(); }
            close.get(30, TimeUnit.SECONDS); assertThat(life.state()).isEqualTo(ApplicationLifecycle.State.CLOSED);
            assertThat(life.internalUsageReady()).isFalse();
        }
    }
    @ParameterizedTest @ValueSource(strings = {"used", "explicit", "corrupt", "version", "history", "registry", "initializing", "failed", "invalid", "access", "journal"})
    void actualS00DistinguishesClassifiedFailuresAndRechecksNeverRewriteThem(String kind) throws Exception {
        String explicit = db.toString();
        if (Set.of("used", "initializing", "failed").contains(kind)) {
            var id = UUID.randomUUID(); var state = kind.equals("used") ? DatabaseUsageRecord.State.READY : kind.equals("initializing") ? DatabaseUsageRecord.State.INITIALIZING : DatabaseUsageRecord.State.FAILED;
            var event = new DatabaseUsageRecord.Event(id, DatabaseUsageRecord.Action.INITIALIZE, db.toString(), null, "SQL-secret-stage", state == DatabaseUsageRecord.State.FAILED ? "SELECT diagnostic-secret" : null, java.time.Instant.now(), null);
            Files.createDirectories(registry().getParent()); Files.write(registry(), RegistryCodec.encode(new DatabaseUsageRecord(1, 0, state,
                    kind.equals("used") ? db.toString() : null, kind.equals("used") ? List.of(db.toString()) : List.of(), id, List.of(event))));
        }
        if (kind.equals("corrupt")) Files.writeString(db, "SELECT diagnostic-secret");
        if (kind.equals("journal")) { SqliteDatabase.initialize(db, Path.of(".")); Files.writeString(Path.of(db + "-wal"), "preserve nonempty side file"); }
        if (kind.equals("version")) { SqliteDatabase.initialize(db, Path.of(".")); new SqliteDatabase(db).transaction(true, c -> { try (var s = c.createStatement()) { s.execute("PRAGMA user_version=0"); } return null; }); }
        if (kind.equals("history")) { Files.createDirectory(home.resolve(".hanaawase")); explicit = null; }
        if (kind.equals("registry")) { Files.createDirectories(registry().getParent()); Files.writeString(registry(), "SELECT diagnostic-secret"); }
        if (kind.equals("invalid")) explicit = "";
        var inspection = new DatabaseStartupDecision.Hooks() {
            @Override public DatabaseUsageRegistry registry(LifecycleProcessLock l) throws IOException {
                return new DatabaseUsageRegistry(l, new DatabaseUsageRegistry.IO() {
                    @Override public byte[] read(Path path) throws IOException {
                        if (kind.equals("access")) throw new AccessDeniedException("private-path/diagnostic-secret");
                        return DatabaseUsageRegistry.IO.super.read(path);
                    }
                });
            }
        };
        var titles = Map.ofEntries(Map.entry("used", "以前使用した保存データが見つかりません"), Map.entry("explicit", "指定した保存先にデータがありません"), Map.entry("corrupt", "保存データを正常に読み込めません"), Map.entry("version", "この保存データは現在のアプリでは使用できません"), Map.entry("history", "保存データの利用履歴を確認できません"), Map.entry("registry", "利用管理情報を確認できません"), Map.entry("initializing", "前回の準備が中断された可能性があります"), Map.entry("failed", "前回の準備に失敗した記録があります"), Map.entry("invalid", "保存先の設定を確認してください"), Map.entry("access", "利用管理情報にアクセスできません"), Map.entry("journal", "保存データの検証を完了できません"));
        byte[] record = Files.exists(registry()) ? Files.readAllBytes(registry()) : null;
        byte[] data = Files.exists(db) ? Files.readAllBytes(db) : null;
        try (var web = new Web(new ApplicationLifecycle(home, explicit, false, null, inspection))) {
            var client = browser(); String html = web.await("FAILED");
            assertThat(html).contains(titles.get(kind)).doesNotContain("SELECT", "diagnostic-secret", "SQL-secret-stage", "Exception", "private-path", "repair-registry", "retry-initialization");
            if (Set.of("registry", "history", "initializing", "failed").contains(kind))
                assertThat(html).contains("保全してください", "利用ガイド").doesNotContain("<form", "専用の復旧機能はまだ利用できません");
            if (Set.of("initializing", "failed").contains(kind))
                assertThat(html).contains("初期化再試行", "管理記録修復", db.toString().replace("&", "&amp;"),
                        RegistryCodec.decode(record).operationId().toString()).doesNotContain(db.toString());
            if (kind.equals("used")) assertThat(html).contains("別パスへ復元").doesNotContain(RegistryCodec.decode(record).operationId().toString());
            assertThat(web.get(client, "/players/__readiness/read").statusCode()).isEqualTo(302);
            String csrf = web.get(client, "/__readiness_csrf").body();
            assertThat(web.post(client, "/games", csrf).statusCode()).isEqualTo(503);
            for (int i = 0; i < 3; i++) assertThat(web.get(client, "/startup/status").body()).contains(titles.get(kind));
        }
        assertThat(Files.exists(registry())).isEqualTo(record != null); if (record != null) assertThat(Files.readAllBytes(registry())).isEqualTo(record);
        assertThat(Files.exists(db)).isEqualTo(data != null); if (data != null) assertThat(Files.readAllBytes(db)).isEqualTo(data);
        if (kind.equals("journal")) assertThat(Files.readString(Path.of(db + "-wal"))).isEqualTo("preserve nonempty side file");
    }
    @TestConfiguration(proxyBeanMethods = false) static class Probes { @Bean Probe readinessProbe(ReadinessGuard guard, RoundDraftService service) { return new Probe(guard, service); } }
    @RestController static class Probe {
        final ReadinessGuard guard; final RoundDraftService service;
        final AtomicInteger reads = new AtomicInteger(), forms = new AtomicInteger(); volatile HttpSession session;
        Probe(ReadinessGuard guard, RoundDraftService service) { this.guard = guard; this.service = service; }
        @GetMapping("/__readiness_csrf") String csrf(HttpServletRequest request) { session = request.getSession(); return ((CsrfToken)request.getAttribute(CsrfToken.class.getName())).getToken(); }
        @GetMapping("/players/__readiness/read") String read() throws Exception { return guard.withDatabase(p -> { reads.incrementAndGet(); try (var c = p.open(false); var s = c.createStatement(); var r = s.executeQuery("SELECT count(*) FROM cards")) { r.next(); return r.getString(1); } }); }
        @GetMapping("/players/__readiness/form") String form(HttpServletRequest request) throws Exception {
            return guard.withUpdateDatabase(p -> { var form = service.prepareAction(UpdateCoordinator.caller(request.getSession()), InputModels.Action.RENAME_PLAYER, InputModels.Target.player(1)); forms.incrementAndGet(); return form.id().toString(); });
        }
    }
}
