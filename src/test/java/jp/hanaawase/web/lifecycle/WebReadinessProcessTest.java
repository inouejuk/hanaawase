package jp.hanaawase.web.lifecycle;

import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.sql.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import jp.hanaawase.Main;
import jp.hanaawase.lifecycle.*;
import jp.hanaawase.persistence.*;
import jp.hanaawase.web.WebApplication;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.context.support.GenericApplicationContext;
import static org.assertj.core.api.Assertions.*;

/** Real production default wiring and child-JVM OS ownership, with explicit acknowledged fault barriers. */
class WebReadinessProcessTest {
    Path root, home;
    @BeforeEach void setup() throws Exception {
        Path parent = Path.of("build/phase2-verification/step05-4-D/process").toAbsolutePath(); Files.createDirectories(parent);
        root = Files.createTempDirectory(parent, "run-"); home = Files.createDirectory(root.resolve("home"));
    }
    @ParameterizedTest @ValueSource(booleans = {false, true})
    void defaultProductionFactoryCreatesAndRegistersWithoutAnyTestAuthorityAndKeepsTestUrlsAbsent(boolean manual) throws Exception {
        Path db = manual ? root.resolve("manual-created.db") : home.resolve(".hanaawase/data/hanaawase.db");
        try (var web = launch("web", manual ? db : null, manual)) {
            web.listening(); assertThat(web.awaitState("READY")).contains("利用準備完了");
            var record = RegistryCodec.decode(Files.readAllBytes(home.resolve(".hanaawase/config/database-state.json")));
            assertThat(record.state()).isEqualTo(DatabaseUsageRecord.State.READY); assertThat(record.currentDatabase()).isEqualTo(db.toString());
            assertThat(record.history()).hasSize(2); assertThat(Files.exists(db)).isTrue();
            for (String path : List.of("/__readiness_csrf", "/players/__readiness/read", "/__lifecycle_test_csrf", "/__test/form")) {
                assertThat(web.get(path).statusCode()).isEqualTo(path.startsWith("/players") ? 302 : 404);
            }
            byte[] recordBytes = Files.readAllBytes(home.resolve(".hanaawase/config/database-state.json"));
            for (int i = 0; i < 3; i++) web.get("/startup/status");
            assertThat(Files.readAllBytes(home.resolve(".hanaawase/config/database-state.json"))).isEqualTo(recordBytes);
        }
        try (var life = LifecycleProcessLock.acquire(home); var lock = DatabaseProcessLock.acquire(db)) { assertThat(lock).isNotNull(); }
    }
    @Test void initializingWebRejectsSecondJvmAndCliBeforeAnyDatabaseOrRegistryMutation() throws Exception {
        Path db = home.resolve(".hanaawase/data/hanaawase.db"), registry = home.resolve(".hanaawase/config/database-state.json");
        try (var first = launch("blocked", null, false)) {
            first.listening(); first.await("BOUNDARY|START_RECORDED");
            assertThat(first.get("/startup").body()).contains("data-startup-state=\"INITIALIZING\"");
            byte[] before = Files.readAllBytes(registry); Path other = root.resolve("other.db");
            try (var second = launch("web", other, true)) {
                second.listening(); assertThat(second.awaitState("FAILED")).contains("別のアプリまたは管理処理が利用中", ".hanaawase-lifecycle.lock");
                assertThat(Files.readAllBytes(registry)).isEqualTo(before); assertThat(Files.exists(other)).isFalse();
            }
            try (var cli = launch("cli", db, false, "init", Path.of(".").toAbsolutePath().toString())) { cli.exited(1); }
            assertThat(Files.exists(db)).isFalse(); assertThat(Files.readAllBytes(registry)).isEqualTo(before);
            first.send("release"); first.awaitState("READY"); byte[] dbBefore = Files.readAllBytes(db);
            try (var cli = launch("cli", db, false, "player-add", "refused")) { cli.exited(1); }
            try (var cli = launch("cli", db, false, "players")) { cli.exited(0); }
            try (var cli = launch("cli", other, false, "init", Path.of(".").toAbsolutePath().toString())) { cli.exited(0); }
            assertThat(Files.readAllBytes(db)).isEqualTo(dbBefore);
        }
    }
    @ParameterizedTest @ValueSource(booleans = {false, true})
    void shutdownDuringSqlRetainsProcessLocksUntilTransactionAndConnectionFinish(boolean force) throws Exception {
        Path db = home.resolve(".hanaawase/data/hanaawase.db");
        try (var web = launch("sqlBlocked", null, false)) {
            web.listening(); web.await("BOUNDARY|SQL_INSERT");
            assertThat(web.get("/startup/status").body()).contains("data-startup-state=\"INITIALIZING\"");
            if (force) {
                web.kill(); var before = preservedFiles();
                try (var restarted = launch("web", null, false)) {
                    restarted.listening(); assertThat(restarted.awaitState("FAILED")).contains("前回の準備が中断された可能性があります");
                }
                assertThat(preservedFiles()).isEqualTo(before); assertThat(Files.exists(db)).isFalse(); return;
            }
            web.send("stop"); web.await("STOP_REQUESTED");
            assertThatThrownBy(() -> LifecycleProcessLock.acquire(home)).isInstanceOf(IOException.class);
            assertThatThrownBy(() -> DatabaseProcessLock.acquire(db)).isInstanceOf(IOException.class);
            assertThat(web.seen.stream().noneMatch(line -> line.startsWith("CLOSED|"))).isTrue();
            web.send("release"); assertThat(web.await("CLOSED|")).isEqualTo("CLOSED|CLOSED");
            try (var life = LifecycleProcessLock.acquire(home); var lock = DatabaseProcessLock.acquire(db)) { assertThat(life).isNotNull(); }
        }
    }
    Map<String, String> preservedFiles() throws Exception {
        var result = new TreeMap<String, String>();
        try (var paths = Files.walk(home)) {
            for (Path path : paths.filter(Files::isRegularFile).filter(p -> !p.toString().endsWith(".lock")).toList())
                result.put(home.relativize(path).toString(), HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))) + ":" + Files.size(path) + ":" + Files.getLastModifiedTime(path));
        }
        return result;
    }
    @Test void closeUncertaintyAfterReadyKeepsOriginalFailureAndBothLocksUntilActualProcessDeath() throws Exception {
        Path db = home.resolve(".hanaawase/data/hanaawase.db"), registry = home.resolve(".hanaawase/config/database-state.json");
        try (var web = launch("web", null, false)) {
            web.listening(); web.awaitState("READY"); byte[] data = Files.readAllBytes(db), record = Files.readAllBytes(registry);
            web.send("uncertainClose"); assertThat(web.await("POISONED|")).isEqualTo("POISONED|true|false");
            assertThat(web.awaitState("FAILED")).contains("接続の終了を確認できません").doesNotContain("diagnostic-secret", "SQLException");
            assertThat(Files.readAllBytes(registry)).isEqualTo(record);
            web.send("stop"); web.await("STOP_REQUESTED"); assertThat(web.await("CLOSED|")).isEqualTo("CLOSED|CLOSE_UNCONFIRMED");
            assertThatThrownBy(() -> LifecycleProcessLock.acquire(home)).isInstanceOf(IOException.class);
            assertThatThrownBy(() -> DatabaseProcessLock.acquire(db)).isInstanceOf(IOException.class);
            web.kill(); assertThat(Files.readAllBytes(db)).isEqualTo(data); assertThat(Files.readAllBytes(registry)).isEqualTo(record);
        }
        try (var life = LifecycleProcessLock.acquire(home); var lock = DatabaseProcessLock.acquire(db)) { assertThat(life).isNotNull(); }
    }
    @Test void cliFirstAndInvalidPathHaveCorrectFormalS00ReasonsWithoutPersistentFailedWrites() throws Exception {
        Path db = root.resolve("held.db"); SqliteDatabase.initialize(db, Path.of(".")); byte[] bytes = Files.readAllBytes(db);
        try (var holder = launch("hold", db, false)) {
            holder.await("HELD");
            try (var web = launch("web", db, false)) {
                web.listening(); assertThat(web.awaitState("FAILED")).contains("保存データが別の処理で利用中");
                assertThat(Files.exists(home.resolve(".hanaawase/config/database-state.json"))).isFalse();
            }
        }
        try (var web = launch("invalid", null, false)) {
            web.listening(); assertThat(web.awaitState("FAILED")).contains("保存先の設定を確認してください").doesNotContain("管理記録用ロックを取得できません");
            assertThat(Files.exists(home.resolve(".hanaawase/config/database-state.json"))).isFalse();
        }
        assertThat(Files.readAllBytes(db)).isEqualTo(bytes);
    }
    Child launch(String mode, Path db, boolean create, String... tail) throws Exception {
        Path temp = Files.createDirectory(root.resolve("tmp-" + UUID.randomUUID())); Path log = root.resolve("child-" + UUID.randomUUID());
        var command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin/java").toString(),
                "-Duser.home=" + home, "-Djava.io.tmpdir=" + temp, "-Dorg.sqlite.tmpdir=" + temp, "-cp", System.getProperty("java.class.path"),
                Worker.class.getName(), mode, db == null ? "DEFAULT" : db.toString(), Boolean.toString(create)));
        command.addAll(List.of(tail)); return new Child(new ProcessBuilder(command).redirectError(Path.of(log + ".stderr.log").toFile()).start(), Path.of(log + ".stdout.log"));
    }
    class Child implements AutoCloseable {
        final Process process; final Path output; final List<String> seen = new CopyOnWriteArrayList<>();
        final BlockingQueue<String> lines = new LinkedBlockingQueue<>(); final CompletableFuture<Void> reader = new CompletableFuture<>(); int port;
        Child(Process process, Path output) {
            this.process = process; this.output = output;
            Thread.startVirtualThread(() -> {
                try (var input = process.inputReader(); var log = Files.newBufferedWriter(output)) {
                    String line; while ((line = input.readLine()) != null) { log.write(line); log.newLine(); log.flush(); seen.add(line); lines.add(line); }
                    reader.complete(null);
                } catch (Exception e) { reader.completeExceptionally(e); }
            });
        }
        void listening() throws Exception { port = Integer.parseInt(await("LISTENING|").split("\\|")[1]); }
        String await(String prefix) throws Exception {
            for (String line : seen) if (line.startsWith(prefix)) return line;
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(50);
            while (System.nanoTime() < deadline) {
                String line = lines.poll(1, TimeUnit.SECONDS); if (line != null && line.startsWith(prefix)) return line;
                if (!process.isAlive() && lines.isEmpty()) break;
            }
            throw new AssertionError("Missing notification " + prefix + " at " + output);
        }
        HttpResponse<String> get(String path) throws Exception {
            return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(5)).GET().build(), HttpResponse.BodyHandlers.ofString());
        }
        String awaitState(String state) throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (System.nanoTime() < deadline) { String html = get("/startup/status").body(); if (html.contains("data-startup-state=\"" + state + "\"")) return html; Thread.sleep(20); }
            throw new AssertionError("Missing HTTP state " + state + " at " + output);
        }
        void send(String message) throws IOException { process.outputWriter().write(message + "\n"); process.outputWriter().flush(); }
        void exited(int expected) throws Exception { assertThat(process.waitFor(40, TimeUnit.SECONDS)).isTrue(); reader.get(5, TimeUnit.SECONDS); assertThat(process.exitValue()).as(output.toString()).isEqualTo(expected); }
        void kill() throws Exception { process.destroyForcibly(); assertThat(process.waitFor(15, TimeUnit.SECONDS)).isTrue(); reader.get(5, TimeUnit.SECONDS); }
        @Override public void close() throws Exception {
            if (process.isAlive()) { try { send("release"); send("exit"); } catch (IOException ignored) { } if (!process.waitFor(20, TimeUnit.SECONDS)) kill(); }
            reader.get(5, TimeUnit.SECONDS);
        }
    }
    public static class Worker {
        static final CountDownLatch RELEASE = new CountDownLatch(1);
        static void barrier(String point) throws InterruptedException { System.out.println("BOUNDARY|" + point); System.out.flush(); RELEASE.await(); }
        public static void main(String[] args) throws Exception {
            String mode = args[0], explicit = args[1].equals("DEFAULT") ? null : args[1]; boolean create = Boolean.parseBoolean(args[2]);
            if (mode.equals("cli")) { var cli = new ArrayList<>(List.of(explicit)); cli.addAll(Arrays.asList(args).subList(3, args.length)); Main.main(cli.toArray(String[]::new)); return; }
            if (mode.equals("hold")) { try (var lock = DatabaseProcessLock.acquire(Path.of(explicit))) { System.out.println("HELD"); System.out.flush(); System.in.read(); } return; }
            var app = new SpringApplication(WebApplication.class);
            if (Set.of("blocked", "sqlBlocked", "startingBlocked", "validatingBlocked").contains(mode)) {
                var life = new ApplicationLifecycle(Path.of(System.getProperty("user.home")), explicit, create, null, new DatabaseStartupDecision.Hooks() {
                    @Override public void beforeLock(Path target) throws Exception { if (mode.equals("startingBlocked")) barrier("STARTING"); }
                    @Override public DatabaseVerifier.Result verify(LifecycleProcessLock l, DatabaseProcessLock d) throws Exception {
                        if (mode.equals("validatingBlocked")) barrier("VALIDATING");
                        return DatabaseStartupDecision.Hooks.super.verify(l, d);
                    }
                }, new DatabaseUsagePreparation.Hooks() {
                    @Override public void boundary(DatabaseUsagePreparation.Status status) throws Exception { if (mode.equals("blocked") && status.stage().equals("START_RECORDED")) barrier("START_RECORDED"); }
                    @Override public DatabasePreparation preparation() throws Exception {
                        return new DatabasePreparation(DatabaseResources.load(), new DatabasePreparation.IO() {
                            @Override public Connection connect(Path path) throws Exception {
                                var c = DatabasePreparation.IO.super.connect(path);
                                return DatabasePreparationTest.proxy(Connection.class, c, (name, values) -> {
                                    if (name.equals("createStatement")) return DatabasePreparationTest.proxy(Statement.class, c.createStatement(), (method, sql) -> {
                                        if (mode.equals("sqlBlocked") && method.equals("execute") && ((String)sql[0]).startsWith("INSERT INTO \"cards\" VALUES(10,")) barrier("SQL_INSERT");
                                        return DatabasePreparationTest.PASS;
                                    });
                                    return DatabasePreparationTest.PASS;
                                });
                            }
                        });
                    }
                });
                app.addInitializers(c -> ((GenericApplicationContext)c).registerBean("applicationLifecycle", ApplicationLifecycle.class, () -> life,
                        definition -> definition.setDestroyMethodName("close")));
            }
            var options = new ArrayList<>(List.of("--server.port=0", "--spring.main.banner-mode=off", "--logging.level.root=ERROR",
                    "--server.tomcat.basedir=" + Path.of(System.getProperty("java.io.tmpdir"), "tomcat"), "--hanaawase.create-database=" + create));
            if (explicit != null || mode.equals("invalid")) options.add("--hanaawase.database-path=" + (mode.equals("invalid") ? "" : explicit));
            try (var context = app.run(options.toArray(String[]::new))) {
                var life = context.getBean(ApplicationLifecycle.class); var guard = context.getBean(ReadinessGuard.class);
                System.out.println("LISTENING|" + context.getEnvironment().getProperty("local.server.port")); System.out.flush();
                var input = new BufferedReader(new InputStreamReader(System.in)); String command;
                while ((command = input.readLine()) != null) {
                    if (command.equals("release")) RELEASE.countDown();
                    if (command.equals("exit")) break;
                    if (command.equals("stop")) {
                        life.stopAdmission(); System.out.println("STOP_REQUESTED"); System.out.flush();
                        Thread.startVirtualThread(() -> { context.close(); System.out.println("CLOSED|" + life.state()); System.out.flush(); });
                    }
                    if (command.equals("uncertainClose")) {
                        var original = life.withPreparedDatabase(proof -> {
                            proof.open(false);
                            var field = ValidatedDatabase.class.getDeclaredField("connections"); field.setAccessible(true);
                            @SuppressWarnings("unchecked") var connections = (Set<Connection>) field.get(proof);
                            Connection actual = connections.iterator().next(); connections.remove(actual);
                            var firstClose = new java.util.concurrent.atomic.AtomicBoolean(true);
                            connections.add(DatabasePreparationTest.proxy(Connection.class, actual, (name, values) -> {
                                if (name.equals("close")) { actual.close(); if (firstClose.getAndSet(false)) throw new SQLException("diagnostic-secret close response lost"); return null; } return DatabasePreparationTest.PASS;
                            }));
                            SQLException first;
                            try { proof.close(); throw new AssertionError("close must be unconfirmed"); } catch (SQLException expected) { first = expected; }
                            try { proof.close(); throw new AssertionError("later close must not clear uncertainty"); }
                            catch (SQLException retained) { if (retained != first) throw new AssertionError("original failure lost"); }
                            return first;
                        });
                        boolean ready = guard.isReady(); System.out.println("POISONED|" + (life.failure() == original) + "|" + ready); System.out.flush();
                    }
                }
                RELEASE.countDown();
            }
        }
    }
}
