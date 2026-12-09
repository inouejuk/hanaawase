package jp.hanaawase.web.lifecycle;

import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import jp.hanaawase.lifecycle.*;
import jp.hanaawase.persistence.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.*;

/** Actual child termination at acknowledged barriers, never a sleep-based race. */
class DatabaseUsageInterruptionTest {
    Path root, home;
    @BeforeEach void setup() throws Exception {
        Path parent = Path.of("build/phase2-verification/step05-4-C/process").toAbsolutePath();
        Files.createDirectories(parent); root = Files.createTempDirectory(parent, "run-"); home = Files.createDirectory(root.resolve("home"));
    }
    @ParameterizedTest @ValueSource(strings = {"START_RECORDED", "TEMP_CREATED", "SQL_INSERT", "PUBLICATION", "PUBLISHED_VALIDATION", "SUCCESS_RECORD", "READY_APPLIED"})
    void killedInitializationIsNeverRecreatedOrAdoptedOnRestart(String checkpoint) throws Exception {
        String[] facts;
        try (var child = launch(checkpoint, null, false)) {
            facts = child.await("BOUNDARY|").split("\\|");
            assertThat(facts[1]).isEqualTo(checkpoint);
            var record = RegistryCodec.decode(Files.readAllBytes(home.resolve(".hanaawase/config/database-state.json")));
            assertThat(record.operationId().toString()).isEqualTo(facts[2]);
            assertThat(record.history().getLast().targetDatabase()).isEqualTo(facts[3]);
            assertThat(record.history().getLast().temporaryDatabase()).isEqualTo(facts[4]);
            assertThat(record.state()).isEqualTo(checkpoint.equals("READY_APPLIED") ? DatabaseUsageRecord.State.READY : DatabaseUsageRecord.State.INITIALIZING);
            assertThat(Files.exists(Path.of(facts[3]))).isEqualTo(Set.of("PUBLISHED_VALIDATION", "SUCCESS_RECORD", "READY_APPLIED").contains(checkpoint));
            child.kill();
        }
        Map<String, String> before = files();
        try (var restart = new ApplicationLifecycle(home, null)) {
            restart.prepareInternalUsage();
            assertThat(restart.internalUsageStatus().state()).isEqualTo(DatabaseUsagePreparation.State.FAILED);
            assertThat(restart.internalUsageStatus().preparation()).isNull();
            assertThat(restart.internalUsageStatus().startSave()).isNull();
            assertThat(restart.internalUsageStatus().failedSave()).isNull();
            assertThatThrownBy(() -> restart.withPreparedDatabase(p -> null)).isInstanceOf(IllegalStateException.class);
        }
        assertThat(files()).isEqualTo(before);
        // New path/create flag is also incapable of bypassing the interrupted operation.
        Path alternate = root.resolve("alternate.db");
        try (var restart = new ApplicationLifecycle(home, alternate.toString(), true, null)) {
            restart.prepareInternalUsage(); assertThat(restart.internalUsageStatus().state()).isEqualTo(DatabaseUsagePreparation.State.FAILED);
            assertThat(Files.exists(alternate)).isFalse();
        }
        assertThat(files()).isEqualTo(before);
        try (var life = LifecycleProcessLock.acquire(home); var db = DatabaseProcessLock.acquire(Path.of(facts[3]));
             var temporary = DatabaseProcessLock.acquire(Path.of(facts[4]))) { assertThat(life).isNotNull(); }
        Files.writeString(root.resolve("interruption-evidence.txt"), "checkpoint=" + checkpoint + "\noperation=" + facts[2]
                + "\ntarget=" + facts[3] + "\ntemporary=" + facts[4] + "\nrestart=FAILED\nfilesBeforeAndAfter=" + before);
    }
    @Test void secondJvmCannotChangeRegistryOrCreateWhileFirstOwnsInitialization() throws Exception {
        try (var first = launch("START_RECORDED", null, false)) {
            first.await("BOUNDARY|"); var before = files();
            try (var second = launch("RUN", root.resolve("other.db"), true)) {
                assertThat(second.await("RESULT|")).contains("FAILED", "LIFECYCLE_CONFLICT"); second.exited(0);
            }
            assertThat(files()).isEqualTo(before); assertThat(Files.exists(root.resolve("other.db"))).isFalse();
            first.send("continue"); assertThat(first.await("RESULT|")).contains("READY"); first.send("exit"); first.exited(0);
        }
    }
    @Test void databaseLockConflictDoesNotWriteEvenPersistentFailed() throws Exception {
        Path db = root.resolve("held.db");
        try (var held = DatabaseProcessLock.acquire(db); var child = launch("RUN", db, true)) {
            assertThat(child.await("RESULT|")).contains("FAILED", "DATABASE_CONFLICT"); child.exited(0);
            assertThat(Files.exists(home.resolve(".hanaawase"))).isFalse(); assertThat(Files.exists(db)).isFalse();
        }
    }
    Map<String, String> files() throws Exception {
        var result = new TreeMap<String, String>();
        try (var paths = Files.walk(home)) {
            for (Path path : paths.filter(Files::isRegularFile).filter(p -> !p.toString().endsWith(".lock")).toList()) {
                result.put(home.relativize(path).toString(), HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)))
                        + ":" + Files.size(path) + ":" + Files.getLastModifiedTime(path));
            }
        }
        return result;
    }
    Child launch(String checkpoint, Path target, boolean create) throws Exception {
        Path temp = Files.createDirectory(root.resolve("tmp-" + UUID.randomUUID()));
        Path log = root.resolve("child-" + UUID.randomUUID());
        var command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin/java").toString(),
                "-Duser.home=" + home, "-Djava.io.tmpdir=" + temp, "-Dorg.sqlite.tmpdir=" + temp,
                "-cp", System.getProperty("java.class.path"), Worker.class.getName(), checkpoint, target == null ? "DEFAULT" : target.toString(), Boolean.toString(create)));
        return new Child(new ProcessBuilder(command).redirectError(Path.of(log + ".stderr.log").toFile()).start(), Path.of(log + ".stdout.log"));
    }
    static class Child implements AutoCloseable {
        final Process process; final Path output;
        final BlockingQueue<String> lines = new LinkedBlockingQueue<>(); final CompletableFuture<Void> reader = new CompletableFuture<>();
        Child(Process process, Path output) {
            this.process = process; this.output = output;
            Thread.startVirtualThread(() -> {
                try (var input = process.inputReader(); var log = Files.newBufferedWriter(output)) {
                    String line; while ((line = input.readLine()) != null) { log.write(line); log.newLine(); log.flush(); lines.add(line); }
                    reader.complete(null);
                } catch (Exception e) { reader.completeExceptionally(e); }
            });
        }
        void send(String message) throws IOException { process.outputWriter().write(message + "\n"); process.outputWriter().flush(); }
        String await(String prefix) throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(40);
            while (System.nanoTime() < deadline) {
                String line = lines.poll(1, TimeUnit.SECONDS);
                if (line != null && line.startsWith(prefix)) return line;
                if (!process.isAlive() && lines.isEmpty()) break;
            }
            throw new AssertionError("Missing child barrier: " + prefix + " output=" + output);
        }
        void exited(int expected) throws Exception {
            assertThat(process.waitFor(30, TimeUnit.SECONDS)).isTrue(); reader.get(5, TimeUnit.SECONDS);
            assertThat(process.exitValue()).as(output.toString()).isEqualTo(expected);
        }
        void kill() throws Exception { process.destroyForcibly(); assertThat(process.waitFor(15, TimeUnit.SECONDS)).isTrue(); reader.get(5, TimeUnit.SECONDS); }
        @Override public void close() throws Exception { if (process.isAlive()) kill(); }
    }
    public static class Worker {
        static final BufferedReader INPUT = new BufferedReader(new InputStreamReader(System.in));
        static String checkpoint;
        static DatabasePreparation.Request request;
        static void barrier(String point) throws Exception {
            if (!point.equals(checkpoint)) return;
            System.out.println("BOUNDARY|" + point + "|" + request.operationId() + "|" + request.target() + "|" + request.temporary());
            System.out.flush(); if (INPUT.readLine() == null) throw new EOFException("Parent disconnected");
        }
        public static void main(String[] args) throws Exception {
            checkpoint = args[0]; String explicit = args[1].equals("DEFAULT") ? null : args[1];
            var registryIO = new DatabaseUsageRegistry.IO() {
                @Override public void move(Path source, Path target) throws IOException {
                    DatabaseUsageRegistry.IO.super.move(source, target);
                    if (target.getFileName().toString().equals("database-state.json")) {
                        if (RegistryCodec.decode(Files.readAllBytes(target)).state() == DatabaseUsageRecord.State.READY)
                            try { barrier("READY_APPLIED"); } catch (Exception e) { throw new IOException(e); }
                    }
                }
            };
            try (var life = new ApplicationLifecycle(Path.of(System.getProperty("user.home")), explicit, Boolean.parseBoolean(args[2]), null,
                    new DatabaseStartupDecision.Hooks() {
                        @Override public DatabaseUsageRegistry registry(LifecycleProcessLock l) throws IOException { return new DatabaseUsageRegistry(l, registryIO); }
                    })) {
                life.prepareInternalUsage(new DatabaseUsagePreparation.Hooks() {
                    @Override public void boundary(DatabaseUsagePreparation.Status status) throws Exception {
                        request = status.request(); barrier(status.stage());
                    }
                    @Override public DatabasePreparation preparation() throws Exception {
                        return new DatabasePreparation(DatabaseResources.load(), new DatabasePreparation.IO() {
                            @Override public void create(Path path) throws IOException {
                                DatabasePreparation.IO.super.create(path);
                                try { barrier("TEMP_CREATED"); } catch (Exception e) { throw new IOException(e); }
                            }
                            @Override public Connection connect(Path path) throws Exception {
                                var c = DatabasePreparation.IO.super.connect(path);
                                return DatabasePreparationTest.proxy(Connection.class, c, (name, values) -> {
                                    if (name.equals("createStatement")) return DatabasePreparationTest.proxy(Statement.class, c.createStatement(), (method, sql) -> {
                                        if (method.equals("execute") && ((String) sql[0]).startsWith("INSERT INTO \"cards\" VALUES(10,")) barrier("SQL_INSERT");
                                        return DatabasePreparationTest.PASS;
                                    });
                                    return DatabasePreparationTest.PASS;
                                });
                            }
                        });
                    }
                });
                System.out.println("RESULT|" + life.internalUsageStatus().state() + "|" + life.startupDecision().reason()); System.out.flush();
                if (life.internalUsageStatus().internallyPrepared()) INPUT.readLine();
            }
        }
    }
}
