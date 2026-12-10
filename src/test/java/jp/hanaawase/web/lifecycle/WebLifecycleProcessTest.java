package jp.hanaawase.web.lifecycle;

import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.sql.Connection;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import jp.hanaawase.Main;
import jp.hanaawase.lifecycle.*;
import jp.hanaawase.persistence.*;
import jp.hanaawase.web.WebApplication;
import jp.hanaawase.web.application.RoundDraftService;
import jp.hanaawase.web.application.UpdateCoordinator;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
import jakarta.servlet.http.HttpServletRequest;
import static org.assertj.core.api.Assertions.*;

/** STEP05-3/B observation/resource-scope regression in real Spring/Tomcat children. Formal Web startup is tested by D. */
class WebLifecycleProcessTest {
    Path root, home, db;
    @BeforeEach void setup() throws Exception {
        Path parent = Path.of("build/phase2-verification/step05-3-C/process").toAbsolutePath();
        Files.createDirectories(parent); root = Files.createTempDirectory(parent, "run-");
        home = Files.createDirectory(root.resolve("home")); db = root.resolve("existing.db");
        SqliteDatabase.initialize(db, Path.of("."));
        var service = new GameService(db);
        for (String name : List.of("保存済み", "B", "C")) service.registerPlayer(name);
        service.startGame(3, List.of(1L, 2L, 3L));
        service.saveRound(jp.hanaawase.io.RoundJsonReader.read(Path.of("examples/round-1.json")), false);
    }
    @Test void actualWebBlocksEveryCliUpdateButAllowsReadonlyAndOtherDatabase() throws Exception {
        byte[] before = Files.readAllBytes(db);
        var modified = Files.getLastModifiedTime(db);
        try (var web = ready(home, "web", db.toString())) {
            assertThat(web.state).isEqualTo("PREPARED_AWAITING_PERMISSION");
            for (String[] action : List.of(new String[]{"init"}, new String[]{"player-add", "A"},
                    new String[]{"player-rename", "1", "B"}, new String[]{"player-disable", "1"},
                    new String[]{"game-start", "1", "2", "3"}, new String[]{"round-save", "missing.json"},
                    new String[]{"round-replace", "missing.json"}, new String[]{"round-delete", "1", "1", "yes"},
                    new String[]{"substitute", "1", "1", "4"})) {
                var args = new ArrayList<String>(List.of("cli", db.toString())); args.addAll(List.of(action));
                try (var cli = launch(home, args.toArray(String[]::new))) { cli.exited(1); assertThat(Files.readString(cli.errors)).contains("Lock already held"); }
                assertThat(Files.readAllBytes(db)).isEqualTo(before);
                assertThat(Files.getLastModifiedTime(db)).isEqualTo(modified);
                for (String suffix : List.of("-journal", "-wal", "-shm")) assertThat(Files.exists(Path.of(db + suffix))).isFalse();
            }
            try (var read = launch(home, "cli", db.toString(), "players")) { read.exited(0); }
            Path other = root.resolve("other.db");
            try (var create = launch(home, "cli", other.toString(), "init", Path.of("").toAbsolutePath().toString())) { create.exited(0); }
            try (var write = launch(home, "cli", other.toString(), "player-add", "別DB")) { write.exited(0); }
            try (var second = ready(home, "web", other.toString())) { assertThat(second.state).isEqualTo("LOCK_UNAVAILABLE"); }
            assertThat(Files.exists(home.resolve(".hanaawase"))).isFalse();
        }
        assertThat(Files.readAllBytes(db)).isEqualTo(before);
        try (var fresh = launch(home, "cli", db.toString(), "player-add", "終了後の新規要求")) { fresh.exited(0); }
    }
    @Test void cliFirstAndPathAliasRefuseActualWebWithoutDatabaseChanges() throws Exception {
        byte[] before = Files.readAllBytes(db);
        try (var cli = ready(home, "hold", db.toString()); var web = ready(home, "web", db.toString())) {
            assertThat(web.state).isEqualTo("LOCK_UNAVAILABLE");
        }
        Path otherHome = Files.createDirectory(root.resolve("another-home"));
        String alias = root.resolve("unused/../existing.db").toString();
        if (System.getProperty("os.name").startsWith("Windows")) alias = alias.toUpperCase(Locale.ROOT).replace('\\', '/');
        try (var web = ready(home, "web", db.toString()); var competing = ready(otherHome, "web", alias)) {
            assertThat(competing.state).isEqualTo("LOCK_UNAVAILABLE");
        }
        assertThat(Files.readAllBytes(db)).isEqualTo(before);
    }
    @ParameterizedTest @ValueSource(strings = {"normal", "exception", "force"})
    void terminationReleasesLocksWithoutDeletingLockFilesAndRestartChangesBootId(String mode) throws Exception {
        byte[] before = Files.readAllBytes(db);
        String boot;
        try (var web = ready(home, "web", db.toString())) {
            boot = web.boot;
            if (mode.equals("force")) {
                // Terminate the child without closing the streams used by the output reader.
                assertThat(web.process.toHandle().destroyForcibly()).isTrue();
                web.awaitExit();
            }
            else { web.send(mode); web.exited(mode.equals("normal") ? 0 : 1); }
        }
        assertThat(Files.exists(home.resolve(".hanaawase-lifecycle.lock"))).isTrue();
        assertThat(Files.exists(Path.of(db + ".lock"))).isTrue();
        try (var restarted = ready(home, "web", db.toString())) {
            assertThat(restarted.state).isEqualTo("PREPARED_AWAITING_PERMISSION"); assertThat(restarted.boot).isNotEqualTo(boot);
        }
        assertThat(Files.readAllBytes(db)).isEqualTo(before);
    }
    @Test void actualWebS00AndValidCsrfStillRejectUpdatesAndDoNotExposeInternals() throws Exception {
        try (var web = ready(home, "probes", db.toString())) {
            var client = HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build();
            for (String path : List.of("/startup", "/startup/status")) {
                var response = client.send(HttpRequest.newBuilder(web.uri(path)).GET().build(), HttpResponse.BodyHandlers.ofString());
                assertThat(response.statusCode()).isEqualTo(200);
                assertThat(response.body()).contains("data-startup-state=\"VALIDATING\"", "検証中", db.toString())
                        .doesNotContain("SQLException", "READY", "initializing.db", "SELECT");
            }
            var token = client.send(HttpRequest.newBuilder(web.uri("/__lifecycle_test_csrf")).GET().build(), HttpResponse.BodyHandlers.ofString()).body();
            var response = client.send(HttpRequest.newBuilder(web.uri("/players"))
                    .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString("_csrf=" + token + "&name=no"))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(503);
            assertThat(response.body()).doesNotContain(db.toString(), "SQLException");
        }
        try (var production = ready(home, "web", db.toString())) {
            var response = HttpClient.newHttpClient().send(HttpRequest.newBuilder(production.uri("/__lifecycle_test_csrf")).GET().build(), HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(404);
        }
    }
    @Test void productionFlagsDoNotAuthorizeCreationButTrustedTestConfigurationExercisesRealLifecycle() throws Exception {
        Path denied = root.resolve("denied.db");
        try (var production = ready(home, "webWithCreationFlag", denied.toString())) {
            assertThat(production.state).isEqualTo("AUTHORIZATION_REQUIRED"); assertThat(Files.exists(denied)).isFalse();
        }
        Path created = root.resolve("created.db");
        try (var creator = ready(home, "authorized", created.toString())) {
            assertThat(creator.state).isEqualTo(DatabasePreparationTest.supported() ? "PREPARED_AWAITING_PERMISSION" : "PREPARATION_FAILED");
            try (var competing = ready(home, "authorized", created.toString())) { assertThat(competing.state).isEqualTo("LOCK_UNAVAILABLE"); }
        }
        if (DatabasePreparationTest.supported()) try (var restarted = ready(home, "web", created.toString())) {
            assertThat(restarted.state).isEqualTo("PREPARED_AWAITING_PERMISSION");
        }
    }
    @Test void actualShutdownDrainsActiveConnectionBeforeAllowingOtherProcesses() throws Exception {
        try (var web = ready(home, "web", db.toString())) {
            web.send("drain"); web.await("PROBE_DRAINING");
            try (var rejected = launch(home, "cli", db.toString(), "player-add", "blocked")) { rejected.exited(1); }
            assertThatThrownBy(() -> LifecycleProcessLock.acquire(home)).isInstanceOf(IOException.class);
            web.send("release"); web.exited(0);
            assertThat(Files.readString(web.output)).contains("PROBE_CONNECTION_CLOSED", "PROBE_CONTEXT_CLOSED");
        }
        try (var life = LifecycleProcessLock.acquire(home); var lock = DatabaseProcessLock.acquire(db)) { assertThat(lock).isNotNull(); }
    }
    @Test void concurrentFirstPreparationIsRefusedBeforeTemporaryCreation() throws Exception {
        Path candidate = root.resolve("first.db");
        try (var first = launch(home, "authorizedBlocked", candidate.toString())) {
            first.await("PROBE_INITIALIZING");
            assertThat(Files.exists(candidate)).isFalse();
            try (var second = ready(home, "authorized", candidate.toString())) {
                assertThat(second.state).isEqualTo("LOCK_UNAVAILABLE");
                assertThat(Files.exists(candidate)).isFalse();
                try (var files = Files.list(root)) {
                    assertThat(files.filter(path -> path.getFileName().toString().endsWith(".initializing.db")).count()).isZero();
                }
            }
            first.send("release");
            String line = first.await("PROBE_READY|");
            assertThat(line).contains(DatabasePreparationTest.supported() ? "PREPARED_AWAITING_PERMISSION" : "PREPARATION_FAILED");
        }
        if (DatabasePreparationTest.supported()) assertThat(Files.exists(candidate)).isTrue();
    }
    @Test void failedConnectionCloseRetainsProcessLocksUntilProcessTermination() throws Exception {
        try (var web = ready(home, "web", db.toString())) {
            web.send("closeFailure"); web.await("PROBE_CLOSE_UNCONFIRMED");
            assertThatThrownBy(() -> LifecycleProcessLock.acquire(home)).isInstanceOf(IOException.class);
            assertThatThrownBy(() -> DatabaseProcessLock.acquire(db)).isInstanceOf(IOException.class);
            web.send("exit"); web.exited(0);
        }
        try (var life = LifecycleProcessLock.acquire(home); var lock = DatabaseProcessLock.acquire(db)) { assertThat(life).isNotNull(); }
    }
    @Test void startupExceptionAndNonloopbackConfigurationReleaseAcquiredResources() throws Exception {
        byte[] before = Files.readAllBytes(db);
        for (String mode : List.of("startupFailure", "nonloopback")) {
            try (var web = launch(home, mode, db.toString())) { web.exited(1); }
            try (var life = LifecycleProcessLock.acquire(home); var lock = DatabaseProcessLock.acquire(db)) { assertThat(lock).isNotNull(); }
        }
        assertThat(Files.readAllBytes(db)).isEqualTo(before);
    }

    Child launch(Path childHome, String... args) throws Exception {
        Path temp = Files.createDirectories(root.resolve("tmp-" + UUID.randomUUID()));
        Path errors = root.resolve("child-" + UUID.randomUUID() + ".stderr.log");
        var command = new ArrayList<String>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Duser.home=" + childHome, "-Djava.io.tmpdir=" + temp, "-Dorg.sqlite.tmpdir=" + temp,
                "-cp", System.getProperty("java.class.path"), Worker.class.getName()));
        command.addAll(List.of(args));
        return new Child(new ProcessBuilder(command).redirectError(errors.toFile()).start(), errors);
    }
    Child ready(Path childHome, String... args) throws Exception {
        var child = launch(childHome, args);
        try {
            String[] line = child.await("PROBE_READY|").split("\\|");
            child.port = Integer.parseInt(line[1]); child.state = line[2]; child.boot = line[3]; return child;
        } catch (Exception | AssertionError failure) { child.close(); throw failure; }
    }
    class Child implements AutoCloseable {
        final Process process; final Path errors, output; final BlockingQueue<String> lines = new LinkedBlockingQueue<>();
        final CompletableFuture<Void> reader = new CompletableFuture<>();
        int port; String state, boot;
        Child(Process process, Path errors) {
            this.process = process; this.errors = errors; this.output = errors.resolveSibling(errors.getFileName() + ".stdout.log");
            Thread.startVirtualThread(() -> {
                try (var input = process.inputReader(); var log = Files.newBufferedWriter(output)) {
                    String line; while ((line = input.readLine()) != null) { log.write(line); log.newLine(); log.flush(); lines.add(line); }
                    reader.complete(null);
                } catch (Exception failure) { reader.completeExceptionally(failure); }
            });
        }
        URI uri(String path) { return URI.create("http://127.0.0.1:" + port + path); }
        void send(String message) throws IOException { process.outputWriter().write(message + "\n"); process.outputWriter().flush(); }
        String await(String prefix) throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(50);
            while (System.nanoTime() < deadline) {
                String line = lines.poll(1, TimeUnit.SECONDS);
                if (line != null && line.startsWith(prefix)) return line;
                if (!process.isAlive() && lines.isEmpty()) break;
            }
            throw new AssertionError("Child notification missing: " + prefix + "; " + errors + "; " + output);
        }
        void awaitExit() throws Exception { assertThat(process.waitFor(50, TimeUnit.SECONDS)).isTrue(); reader.get(5, TimeUnit.SECONDS); }
        void exited(int expected) throws Exception {
            awaitExit();
            assertThat(process.exitValue()).as("child stderr (%s): %s", errors,
                    new String(Files.readAllBytes(errors), java.nio.charset.StandardCharsets.UTF_8)).isEqualTo(expected);
        }
        @Override public void close() throws Exception {
            if (process.isAlive()) {
                try { send("normal"); } catch (IOException ignored) { }
                if (!process.waitFor(15, TimeUnit.SECONDS)) { process.destroyForcibly(); process.waitFor(15, TimeUnit.SECONDS); }
            }
            reader.get(5, TimeUnit.SECONDS);
        }
    }
    public static class Worker {
        public static void main(String[] args) throws Exception {
            String mode = args[0];
            if (mode.equals("cli")) { Main.main(Arrays.copyOfRange(args, 1, args.length)); return; }
            if (mode.equals("hold")) {
                try (var lock = DatabaseProcessLock.acquire(Path.of(args[1]))) {
                    System.out.println("PROBE_READY|0|HELD|none"); System.out.flush(); System.in.read();
                }
                return;
            }
            var app = new SpringApplication(WebApplication.class);
            app.addPrimarySources(List.of(ObservationConfiguration.class));
            if (mode.equals("authorized")) app.addPrimarySources(List.of(Authority.class));
            if (mode.equals("authorizedBlocked")) app.addPrimarySources(List.of(BlockedAuthority.class));
            if (mode.equals("probes")) app.addPrimarySources(List.of(ProbeConfiguration.class));
            if (mode.equals("startupFailure")) app.addPrimarySources(List.of(FailedStartup.class));
            try (var context = app.run("--server.port=0", "--server.address=" + (mode.equals("nonloopback") ? "0.0.0.0" : "127.0.0.1"),
                    "--server.tomcat.basedir=" + Path.of(System.getProperty("java.io.tmpdir"), "tomcat"),
                    "--hanaawase.database-path=" + args[1], "--hanaawase.create-database="
                    + (mode.equals("authorized") || mode.equals("authorizedBlocked") || mode.equals("webWithCreationFlag")), "--spring.main.banner-mode=off")) {
                var lifecycle = context.getBean(ApplicationLifecycle.class);
                var drafts = context.getBean(RoundDraftService.class);
                var caller = UpdateCoordinator.caller(new MockHttpSession());
                var view = drafts.view(caller);
                if (view.inputs().fresh() != null || view.inputs().edit() != null) throw new AssertionError("Drafts were restored");
                System.out.println("PROBE_READY|" + context.getEnvironment().getProperty("local.server.port") + "|" + lifecycle.state() + "|" + view.operation().bootId());
                System.out.flush();
                var input = new BufferedReader(new InputStreamReader(System.in));
                String command = input.readLine();
                if ("exception".equals(command)) throw new IOException("intentional test exit");
                if ("drain".equals(command)) {
                    var held = new CountDownLatch(1); var release = new CountDownLatch(1);
                    var task = new FutureTask<Void>(() -> lifecycle.withPreparedDatabase(database -> {
                        try (var connection = database.open(false)) { held.countDown(); release.await(); }
                        System.out.println("PROBE_CONNECTION_CLOSED"); return null;
                    }));
                    Thread.startVirtualThread(task); if (!held.await(15, TimeUnit.SECONDS)) throw new AssertionError();
                    lifecycle.stopAdmission();
                    var shutdown = Thread.startVirtualThread(context::close);
                    System.out.println("PROBE_DRAINING"); System.out.flush();
                    if (!"release".equals(input.readLine())) throw new AssertionError();
                    release.countDown(); task.get(15, TimeUnit.SECONDS); shutdown.join(15000);
                    if (shutdown.isAlive()) throw new AssertionError("Shutdown did not finish");
                    System.out.println("PROBE_CONTEXT_CLOSED");
                }
                if ("closeFailure".equals(command)) {
                    lifecycle.withPreparedDatabase(database -> {
                        database.open(false);
                        var field = ValidatedDatabase.class.getDeclaredField("connections"); field.setAccessible(true);
                        @SuppressWarnings("unchecked") var connections = (Set<Connection>) field.get(database);
                        Connection actual = connections.iterator().next(); connections.remove(actual);
                        connections.add(DatabasePreparationTest.proxy(Connection.class, actual, (name, values) -> {
                            if (name.equals("close")) throw new java.sql.SQLException("injected failed close"); return DatabasePreparationTest.PASS;
                        }));
                        return null;
                    });
                    context.close();
                    if (lifecycle.state() != ApplicationLifecycle.State.CLOSE_UNCONFIRMED) throw new AssertionError();
                    System.out.println("PROBE_CLOSE_UNCONFIRMED"); System.out.flush(); input.readLine();
                }
            }
        }
    }
    @TestConfiguration(proxyBeanMethods = false) static class Authority {
        @Bean DatabasePreparation.CreationAuthority creationAuthority() { return request -> { }; }
    }
    /** Preserve the prior phase's explicit observation and trusted preparation fixtures. No production hook/flag. */
    @TestConfiguration(proxyBeanMethods = false) static class ObservationConfiguration {
        @Bean(initMethod = "start", destroyMethod = "close")
        @org.springframework.context.annotation.Primary
        ApplicationLifecycle observedLifecycle(org.springframework.core.env.Environment environment,
                org.springframework.beans.factory.ObjectProvider<DatabasePreparation.CreationAuthority> authority) {
            return new ApplicationLifecycle(Path.of(System.getProperty("user.home")), environment.getProperty("hanaawase.database-path"),
                    environment.getProperty("hanaawase.create-database", Boolean.class, false), authority.getIfAvailable());
        }
    }
    @TestConfiguration(proxyBeanMethods = false) static class FailedStartup {
        @Bean Object failAfterLifecycle(ApplicationLifecycle lifecycle) { throw new IllegalStateException("intentional startup failure"); }
    }
    @TestConfiguration(proxyBeanMethods = false) static class BlockedAuthority {
        @Bean DatabasePreparation.CreationAuthority creationAuthority() {
            return request -> {
                System.out.println("PROBE_INITIALIZING"); System.out.flush();
                if (!"release".equals(new BufferedReader(new InputStreamReader(System.in)).readLine())) throw new IOException("release missing");
            };
        }
    }
    @TestConfiguration(proxyBeanMethods = false) static class ProbeConfiguration {
        @Bean ProbeController lifecycleProbe() { return new ProbeController(); }
    }
    @RestController static class ProbeController {
        @GetMapping("/__lifecycle_test_csrf") String csrf(HttpServletRequest request) {
            return ((CsrfToken) request.getAttribute(CsrfToken.class.getName())).getToken();
        }
    }
}
