package jp.hanaawase.web.lifecycle;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/** Forks the actual distribution in a directory containing only the copied JAR and test output. */
final class PackagedApplication implements AutoCloseable {
    static final Path ROOT = Path.of("").toAbsolutePath();
    static final Path JAR = ROOT.resolve("target/hanaawase-1.0.0.jar");
    static final Path REPORTS = ROOT.resolve("target/distribution-reports");
    static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");
    private static final Pattern WEB_PORT = Pattern.compile("Tomcat started on port (\\d+)");
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

    record Result(int exit, String output) {}

    private final Process process;
    private final Path log;
    private final Path consoleLog;
    private String base;

    static Path work(String name) throws IOException {
        return Files.createTempDirectory(Files.createDirectories(ROOT.resolve("build/tmp/step05-6")), name + "-");
    }

    static Path home(Path work, String name) throws IOException {
        return Files.createDirectories(work.resolve(name));
    }

    static Path stage(Path work, Path jar) throws IOException {
        return Files.copy(jar, work.resolve("hanaawase.jar"));
    }

    static Path database(Path home) { return home.resolve(".hanaawase/data/hanaawase.db"); }
    static Path registry(Path home) { return home.resolve(".hanaawase/config/database-state.json"); }

    static Path report(String name) throws IOException {
        return Files.createDirectories(REPORTS).resolve(name);
    }

    private static List<String> java(Path work, Path home) throws IOException {
        Path temporary = Files.createDirectories(work.resolve("tmp"));
        var java = Path.of(System.getProperty("java.home"), "bin", WINDOWS ? "java.exe" : "java");
        return new ArrayList<>(List.of(java.toString(), "-Duser.home=" + home, "-Djava.io.tmpdir=" + temporary,
                "-Dorg.sqlite.tmpdir=" + temporary, "-Dfile.encoding=UTF-8",
                "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8"));
    }

    private static ProcessBuilder process(List<String> args, Path work, Path log) {
        return new ProcessBuilder(args).directory(work.toFile()).redirectErrorStream(true).redirectOutput(log.toFile());
    }

    PackagedApplication(String name, Path work, Path home, Path jar, int port, String... args) throws Exception {
        log = report(name + ".log");
        consoleLog = report(name + "-console.log");
        Files.writeString(log, "");
        List<String> command = java(work, home);
        command.addAll(List.of("-jar", jar.toString(), "--server.port=" + port,
                "--server.tomcat.basedir=" + work.resolve("tomcat")));
        command.addAll(List.of(args));
        if (WINDOWS) {
            var launcher = new ArrayList<>(List.of("powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File",
                    ROOT.resolve("src/test/distribution/windows-console.ps1").toString(), log.toString()));
            launcher.addAll(command);
            process = process(launcher, work, consoleLog).start();
        } else {
            process = process(command, work, log).start();
        }
        try {
            long deadline = System.nanoTime() + Duration.ofSeconds(45).toNanos();
            while (process.isAlive() && System.nanoTime() < deadline) {
                var portInLog = WEB_PORT.matcher(output(log));
                if (portInLog.find()) {
                    base = "http://127.0.0.1:" + portInLog.group(1);
                    return;
                }
                Thread.sleep(40);
            }
            String status = process.isAlive() ? "startup timed out" : "exit " + process.exitValue();
            throw new IOException("Packaged web process did not start (" + status + "): " + diagnostics());
        } catch (Exception failure) {
            try { close(); } catch (Exception cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    String base() { return base; }

    HttpResponse<String> get(String path) throws Exception {
        return send(HttpRequest.newBuilder(URI.create(base + path)).GET());
    }

    HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return HTTP.send(request.timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString());
    }

    String await(String state) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        String body;
        do {
            body = get("/startup/status").body();
            if (body.contains("data-startup-state=\"" + state + "\"")) return body;
            Thread.sleep(50);
        } while (process.isAlive() && System.nanoTime() < deadline);
        throw new AssertionError("Expected " + state + "\n" + body + "\n" + output(log));
    }

    static Result jar(String name, Path work, Path home, Path jar, String... args) throws Exception {
        List<String> command = java(work, home);
        command.addAll(List.of("-jar", jar.toString()));
        command.addAll(List.of(args));
        return run(name, work, command);
    }

    static Result cli(String name, Path work, Path home, Path jar, Path db, String... args) throws Exception {
        List<String> command = java(work, home);
        command.addAll(List.of("-Dloader.main=jp.hanaawase.Main", "-cp", jar.toString(),
                "org.springframework.boot.loader.launch.PropertiesLauncher", db.toString()));
        command.addAll(List.of(args));
        return run(name, work, command);
    }

    private static Result run(String name, Path work, List<String> command) throws Exception {
        Path log = report(name + ".log");
        Process process = process(command, work, log).start();
        try {
            if (!process.waitFor(45, TimeUnit.SECONDS)) throw new IOException("Process did not exit: " + output(log));
            return new Result(process.exitValue(), output(log));
        } finally {
            if (process.isAlive()) process.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
        }
    }

    private static String output(Path log) throws IOException {
        return Files.exists(log) ? Files.readString(log) : "";
    }

    private String diagnostics() throws IOException {
        Path stderr = Path.of(log + ".stderr");
        String controller = Files.exists(consoleLog) ? new String(Files.readAllBytes(consoleLog), StandardCharsets.UTF_8) : "";
        return controller + output(log) + output(stderr);
    }

    @Override public void close() throws Exception {
        try {
            if (!process.isAlive()) throw new IOException("Web process exited early: " + diagnostics());
            if (WINDOWS) {
                process.getOutputStream().write("stop\n".getBytes(StandardCharsets.US_ASCII));
                process.getOutputStream().flush();
            } else {
                process.destroy();
            }
            assertThat(process.waitFor(30, TimeUnit.SECONDS)).as("graceful JVM termination").isTrue();
            assertThat(output(log)).contains("Graceful shutdown complete");
            assertThat(process.exitValue()).isIn(0, WINDOWS ? 130 : 143);
        } finally {
            if (process.isAlive()) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
            }
        }
    }
}
