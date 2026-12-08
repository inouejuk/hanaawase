package jp.hanaawase.lifecycle;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayDeque;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** Shared, non-creating path policy. Registry values are supplied by the future lifecycle. */
public final class DatabasePaths {
    private DatabasePaths() { }

    public static Path select(String explicit, String registered, Path home) throws IOException {
        if (explicit == null && registered == null) validateHome(home);
        return database(explicit != null ? explicit : registered != null ? registered
                : home.toRealPath().resolve(".hanaawase/data/hanaawase.db").toString());
    }

    static void validateHome(Path home) throws IOException {
        if (home == null || home.toString().isBlank() || !Files.isDirectory(home.toRealPath())) {
            throw new IOException("user.home must identify an existing directory");
        }
    }

    public static Path database(String value) throws IOException {
        if (value == null || value.isBlank()) throw new IOException("Database path is empty");
        final Path requested;
        try { requested = Path.of(value).toAbsolutePath().normalize(); }
        catch (InvalidPathException invalid) { throw new IOException("Invalid database path", invalid); }
        if (requested.getFileName() == null) throw new IOException("Database must be a file");
        // Reject ambiguous Windows aliases before any file creation (ADS, devices, trailing dots).
        if (windows()) for (Path part : requested) {
            String name = part.toString();
            if (name.endsWith(".") || name.endsWith(" ") || name.contains(":" )
                    || name.matches("(?i)(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(\\..*)?")) {
                throw new IOException("Unsupported Windows path component: " + name);
            }
        }
        Path result = realOrCandidate(requested);
        checkExisting(result);
        return result;
    }

    static Path realOrCandidate(Path path) throws IOException {
        var tail = new ArrayDeque<Path>();
        Path parent = path;
        while (true) {
            try {
                Files.readAttributes(parent, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                break;
            } catch (NoSuchFileException missing) {
                if (parent.getFileName() == null) throw missing;
                tail.addFirst(parent.getFileName());
                parent = parent.getParent();
            }
        }
        Path real = parent.toRealPath(); // Broken links / inaccessible reparse targets fail here.
        if (!tail.isEmpty() && !Files.isDirectory(real)) throw new IOException("Parent is not a directory: " + real);
        for (Path part : tail) real = real.resolve(part);
        return real;
    }

    public static void checkExisting(Path path) throws IOException {
        final BasicFileAttributes attributes;
        try { attributes = Files.readAttributes(path, BasicFileAttributes.class); }
        catch (NoSuchFileException missing) { return; } // Candidate, not an unreadable existing DB.
        if (!attributes.isRegularFile()) throw new IOException("Not a regular database file: " + path);
        requireSingleLink(path);
    }

    static void requireSingleLink(Path path) throws IOException {
        if (linkCount(path) != 1) throw new IOException("Hard-linked files are unsupported: " + path);
    }

    static long linkCount(Path path) throws IOException {
        if (!windows()) {
            try { return ((Number) Files.getAttribute(path, "unix:nlink")).longValue(); }
            catch (UnsupportedOperationException | IllegalArgumentException failure) {
                throw new IOException("Cannot safely determine hard-link count: " + path, failure);
            }
        }
        String listing = fsutil("hardlink", "list", path.toString());
        long count = 0;
        for (String line : listing.split("\\r?\\n")) {
            if (line.isBlank()) continue;
            if (!line.startsWith("\\")) throw new IOException("Unrecognized hard-link listing: " + path);
            count++;
        }
        if (count < 1) throw new IOException("No hard-link count: " + path);
        return count;
    }

    /** Stable file identity where Java's basic fileKey is unavailable (notably Windows). */
    public static String fileIdentity(Path path) throws IOException {
        Object key = Files.readAttributes(path, BasicFileAttributes.class).fileKey();
        if (key != null) return key.toString();
        if (!windows()) throw new IOException("File identity is unavailable");
        var matcher = java.util.regex.Pattern.compile("0x(?:[0-9a-fA-F]{32}|[0-9a-fA-F]{16})(?![0-9a-fA-F])")
                .matcher(fsutil("file", "queryfileid", path.toString()));
        if (!matcher.find()) throw new IOException("Unrecognized file identity");
        String id = matcher.group().toLowerCase(java.util.Locale.ROOT);
        if (matcher.find()) throw new IOException("Ambiguous file identity");
        return Files.getFileStore(path).name() + ":" + id;
    }

    private static String fsutil(String... arguments) throws IOException {
        String root = System.getenv("SystemRoot");
        if (root == null) throw new IOException("SystemRoot unavailable for hard-link inspection");
        var command = new java.util.ArrayList<String>();
        command.add(Path.of(root, "System32", "fsutil.exe").toString());
        command.addAll(java.util.List.of(arguments));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        var output = new FutureTask<byte[]>(() -> process.getInputStream().readNBytes(1024 * 1024 + 1));
        Thread reader = Thread.startVirtualThread(output);
        try {
            if (!process.waitFor(5, TimeUnit.SECONDS)) throw new IOException("File inspection timed out");
            byte[] bytes = output.get(5, TimeUnit.SECONDS);
            if (process.exitValue() != 0 || bytes.length > 1024 * 1024) throw new IOException("File inspection failed");
            return new String(bytes, java.nio.charset.StandardCharsets.ISO_8859_1);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Hard-link inspection interrupted", interrupted);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException failure) {
            throw new IOException("Cannot read hard-link count", failure);
        } finally {
            if (process.isAlive()) process.destroyForcibly();
            reader.interrupt();
            process.getInputStream().close();
        }
    }

    private static boolean windows() { return System.getProperty("os.name").startsWith("Windows"); }
}
