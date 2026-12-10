package jp.hanaawase.web.lifecycle;

import jp.hanaawase.Main;
import jp.hanaawase.lifecycle.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.nio.file.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;

class ProcessLocksTest {
    Path root, home, db;
    @BeforeEach void setup() throws Exception {
        Path parent = Path.of("build/phase2-verification/step05-3-A/tests").toAbsolutePath();
        Files.createDirectories(parent);
        root = Files.createTempDirectory(parent, "run-");
        home = Files.createDirectories(root.resolve("home"));
        db = root.resolve("空白 居ュ DB.db");
        Main.execute(new String[]{db.toString(), "init", Path.of("").toAbsolutePath().toString()});
    }

    @Test void pathsPriorityCandidatesAndAliases() throws Exception {
        assertThatThrownBy(() -> DatabasePaths.select(null, null, Path.of(""))).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> LifecycleProcessLock.acquire(Path.of(""))).isInstanceOf(IOException.class);
        assertThat(DatabasePaths.select(db.toString(), "\0", home)).isEqualTo(db.toRealPath());
        assertThat(DatabasePaths.select(null, db.toString(), home)).isEqualTo(db.toRealPath());
        assertThat(DatabasePaths.select(null, null, home)).isEqualTo(home.resolve(".hanaawase/data/hanaawase.db"));
        assertThat(Files.exists(home.resolve(".hanaawase"))).isFalse();
        assertThat(DatabasePaths.database(Path.of("").toAbsolutePath().relativize(db).toString())).isEqualTo(db.toRealPath());
        assertThat(DatabasePaths.database(root.resolve("other/../" + db.getFileName()).toString())).isEqualTo(db.toRealPath());
        if (windows()) {
            assertThat(DatabasePaths.database(db.toString().toUpperCase(Locale.ROOT).replace('\\', '/'))).isEqualTo(db.toRealPath());
        }
        for (String value : List.of("", " ", "\0")) {
            assertThatThrownBy(() -> DatabasePaths.select(value, db.toString(), home)).isInstanceOf(IOException.class);
        }
        assertThatThrownBy(() -> DatabasePaths.database(home.toString())).isInstanceOf(IOException.class);
        Path candidate = root.resolve("not-created/deep/new.db");
        assertThat(DatabasePaths.database(candidate.toString())).isEqualTo(candidate);
        assertThat(Files.exists(candidate.getParent())).isFalse();
    }

    @Test void hardLinkedDbAndLockAreRejectedFromBothNames() throws Exception {
        Path alias = Files.createLink(root.resolve("alias.db"), db);
        for (Path name : List.of(db, alias)) {
            assertThatThrownBy(() -> DatabasePaths.database(name.toString())).isInstanceOf(IOException.class);
            Process cli = launch("cli", name.toString(), "players");
            assertExit(cli, 1);
        }
        Path single = Files.writeString(root.resolve("single.db"), "fixture");
        Path second = Files.writeString(root.resolve("second.db"), "fixture");
        Path a = Files.writeString(root.resolve("single.db.lock"), "lock fixture");
        Files.createLink(root.resolve("second.db.lock"), a);
        assertThatThrownBy(() -> DatabaseProcessLock.acquire(single)).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> DatabaseProcessLock.acquire(second)).isInstanceOf(IOException.class);
    }

    @Test void linkedDirectoryResolvesExistingAndMissingDb() throws Exception {
        Path alias = root.resolve("directory-alias");
        if (windows()) {
            Process command = new ProcessBuilder("cmd.exe", "/c", "mklink", "/J", alias.toString(), home.toString())
                    .redirectErrorStream(true).start();
            assertExit(command, 0);
        } else Files.createSymbolicLink(alias, home);
        Path existing = Files.writeString(home.resolve("file.db"), "fixture");
        assertThat(DatabasePaths.database(alias.resolve("file.db").toString())).isEqualTo(existing.toRealPath());
        assertThat(DatabasePaths.database(alias.resolve("new/next.db").toString())).isEqualTo(home.resolve("new/next.db"));
        try (var held = DatabaseProcessLock.acquire(existing)) {
            assertThat(held.database()).isEqualTo(existing.toRealPath());
            assertThatThrownBy(() -> DatabaseProcessLock.acquire(alias.resolve("file.db"))).isInstanceOf(IOException.class);
        }
    }

    @Test void sameJvmContentionAndPartialAcquisitionRelease() throws Exception {
        try (var first = LifecycleProcessLock.acquire(home); var held = DatabaseProcessLock.acquire(db)) {
            assertThat(first).isNotNull(); assertThat(held.database()).isEqualTo(db.toRealPath());
            assertThatThrownBy(() -> LifecycleProcessLock.acquire(home)).isInstanceOf(IOException.class);
            assertThatThrownBy(() -> DatabaseProcessLock.acquire(db)).isInstanceOf(IOException.class);
            Path secondHome = Files.createDirectories(root.resolve("second-home"));
            assertThatThrownBy(() -> {
                try (var life = LifecycleProcessLock.acquire(secondHome)) {
                    assertThat(life).isNotNull();
                    try (var next = DatabaseProcessLock.acquire(db)) { assertThat(next).isNotNull(); }
                }
            }).isInstanceOf(IOException.class);
            try (var reacquired = LifecycleProcessLock.acquire(secondHome)) { assertThat(reacquired).isNotNull(); }
        }
        try (var life = LifecycleProcessLock.acquire(home); var next = DatabaseProcessLock.acquire(db)) {
            assertThat(life).isNotNull(); assertThat(next).isNotNull();
        }
    }

    @ParameterizedTest @ValueSource(strings = {"normal", "exception", "force"})
    void separateJvmLifetimeAndResidualFiles(String exit) throws Exception {
        Process worker = ready("web", db.toString());
        try {
            assertThatThrownBy(() -> LifecycleProcessLock.acquire(home)).isInstanceOf(IOException.class);
            assertThatThrownBy(() -> DatabaseProcessLock.acquire(db)).isInstanceOf(IOException.class);
            // Different DB web still fails at lifecycle; ordinary CLI on another DB is allowed.
            assertExit(launch("web", root.resolve("other.db").toString()), 1);
            Path other = root.resolve("other.db");
            assertExit(launch("cli", other.toString(), "init", Path.of("").toAbsolutePath().toString()), 0);
            assertExit(launch("cli", db.toString(), "players"), 0);
            if (exit.equals("force")) worker.destroyForcibly();
            else { worker.outputWriter().write(exit + "\n"); worker.outputWriter().flush(); }
            assertThat(worker.waitFor(15, TimeUnit.SECONDS)).isTrue();
            if (exit.equals("normal")) assertThat(worker.exitValue()).isZero();
            else assertThat(worker.exitValue()).isNotZero();
        } finally { if (worker.isAlive()) { worker.destroyForcibly(); worker.waitFor(); } }
        assertThat(Files.exists(home.resolve(".hanaawase-lifecycle.lock"))).isTrue();
        assertThat(Files.exists(db.resolveSibling(db.getFileName() + ".lock"))).isTrue();
        Process next = ready("web", db.toString());
        next.outputWriter().write("normal\n"); next.outputWriter().flush(); assertExit(next, 0);
    }

    @Test void everyCliUpdateRejectedBeforeWorkAndNoDelayedExecution() throws Exception {
        List<String[]> actions = List.of(new String[]{"init"}, new String[]{"player-add", "A"},
                new String[]{"player-rename", "1", "B"}, new String[]{"player-disable", "1"},
                new String[]{"game-start", "1", "2", "3"}, new String[]{"round-save", "missing.json"},
                new String[]{"round-replace", "missing.json"}, new String[]{"round-delete", "1", "1", "yes"},
                new String[]{"substitute", "1", "1", "4"});
        byte[] before = Files.readAllBytes(db);
        Process worker = ready("web", db.toString());
        try {
            for (String[] action : actions) {
                var args = new ArrayList<String>(List.of("cli", db.toString())); args.addAll(List.of(action));
                Process cli = launch(args.toArray(String[]::new));
                assertExit(cli, 1);
                assertThat(Files.readString(lastOutput)).contains("Lock already held");
                assertThat(Files.readAllBytes(db)).isEqualTo(before);
                assertThat(Files.exists(db.resolveSibling(db.getFileName() + "-journal"))).isFalse();
            }
        } finally { worker.outputWriter().write("normal\n"); worker.outputWriter().flush(); assertExit(worker, 0); }
        assertThat(Files.readAllBytes(db)).isEqualTo(before);
        assertExit(launch("cli", db.toString(), "player-add", "fresh"), 0);
        Process cliFirst = ready("db", db.toString());
        try { assertExit(launch("web", db.toString()), 1); }
        finally { cliFirst.outputWriter().write("normal\n"); cliFirst.outputWriter().flush(); assertExit(cliFirst, 0); }
        Process next = ready("web", db.toString());
        next.outputWriter().write("normal\n"); next.outputWriter().flush(); assertExit(next, 0);
    }

    @Test void readonlyMissingNeverCreatesDbOrLocksAndUnavailableCounterRejects() throws Exception {
        Path missing = root.resolve("missing.db");
        assertExit(launch("cli", missing.toString(), "players"), 1);
        assertThat(Files.exists(missing)).isFalse();
        assertThat(Files.exists(root.resolve("missing.db.lock"))).isFalse();
        if (windows()) {
            ProcessBuilder builder = builder("cli", db.toString(), "player-add", "blocked");
            builder.environment().put("SystemRoot", root.resolve("no-windows-tools").toString());
            byte[] before = Files.readAllBytes(db);
            assertExit(builder.start(), 1);
            assertThat(Files.readAllBytes(db)).isEqualTo(before);
        }
        assertThat(Files.exists(home.resolve(".hanaawase"))).isFalse();
    }

    @Test void readonlyConnectionCannotWriteOrCreateSidecar() throws Exception {
        Path copy = Files.copy(db, root.resolve("read-only.db"));
        byte[] before = Files.readAllBytes(copy);
        Main.execute(new String[]{copy.toString(), "players"});
        var database = new jp.hanaawase.persistence.SqliteDatabase(copy);
        assertThatThrownBy(() -> database.transaction(false, connection -> {
            try (var statement = connection.createStatement()) { statement.execute("CREATE TABLE forbidden(id)"); }
            return null;
        })).isInstanceOf(java.sql.SQLException.class);
        assertThat(Files.readAllBytes(copy)).isEqualTo(before);
        assertThat(Files.exists(root.resolve("read-only.db.lock"))).isFalse();
    }

    private Path lastOutput;
    private ProcessBuilder builder(String... args) throws Exception {
        var command = new ArrayList<String>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.add("-Duser.home=" + home);
        command.add("-Djava.io.tmpdir=" + Files.createDirectories(root.resolve("tmp")));
        command.add("-Dorg.sqlite.tmpdir=" + root.resolve("tmp"));
        command.addAll(List.of("-cp", System.getProperty("java.class.path"), Worker.class.getName()));
        command.addAll(List.of(args));
        lastOutput = root.resolve("child-" + UUID.randomUUID() + ".log");
        return new ProcessBuilder(command).redirectError(lastOutput.toFile());
    }
    private Process launch(String... args) throws Exception { return builder(args).start(); }
    private Process ready(String... args) throws Exception {
        Process process = launch(args);
        var line = new FutureTask<String>(() -> process.inputReader().readLine());
        Thread.startVirtualThread(line);
        try {
            var readiness = line.get(15, TimeUnit.SECONDS);
            assertThat(readiness).as("child stderr: %s", new String(Files.readAllBytes(lastOutput), java.nio.charset.StandardCharsets.UTF_8))
                    .isEqualTo("READY");
            return process;
        }
        catch (Exception | AssertionError failure) { process.destroyForcibly(); process.waitFor(); throw failure; }
    }
    private static void assertExit(Process process, int code) throws Exception {
        try { assertThat(process.waitFor(20, TimeUnit.SECONDS)).isTrue(); assertThat(process.exitValue()).isEqualTo(code); }
        finally { if (process.isAlive()) { process.destroyForcibly(); process.waitFor(); } }
    }
    private static boolean windows() { return System.getProperty("os.name").startsWith("Windows"); }

    public static class Worker {
        public static void main(String[] args) throws Exception {
            if (args[0].equals("cli")) { Main.main(Arrays.copyOfRange(args, 1, args.length)); return; }
            if (args[0].equals("web")) {
                try (var life = LifecycleProcessLock.acquire(Path.of(System.getProperty("user.home")))) {
                    if (life == null) throw new AssertionError();
                    hold(args[1]);
                }
            } else hold(args[1]);
        }
        private static void hold(String db) throws Exception {
            try (var lock = DatabaseProcessLock.acquire(Path.of(db))) {
                if (lock == null) throw new AssertionError();
                System.out.println("READY"); System.out.flush();
                String command = new BufferedReader(new InputStreamReader(System.in)).readLine();
                if (!"normal".equals(command)) throw new IOException("intentional test exit");
            }
        }
    }
}
