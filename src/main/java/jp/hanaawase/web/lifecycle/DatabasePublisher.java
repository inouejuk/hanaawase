package jp.hanaawase.web.lifecycle;

import java.io.IOException;
import java.nio.file.*;
import java.util.Locale;

/** No replacement and no copy/ATOMIC_MOVE fallback. Supported publication scope is explicit. */
final class DatabasePublisher {
    static void publish(Path source, Path target) throws IOException {
        if (!System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("windows")
                || Runtime.version().feature() != 21
                || source.toString().startsWith("\\\\") || target.toString().startsWith("\\\\")
                || !source.getFileSystem().provider().getClass().getName().equals("sun.nio.fs.WindowsFileSystemProvider")
                || !source.getParent().toRealPath().equals(target.getParent().toRealPath())
                || !Files.getFileStore(source).type().equalsIgnoreCase("NTFS")) {
            throw new IOException("Non-replacing database publication is unsupported on this platform");
        }
        // OpenJDK 21 WindowsFileCopy.move without options uses MoveFileEx(flags=0).
        // On the same NTFS directory it fails if the destination appears after any precheck.
        // ATOMIC_MOVE instead uses REPLACE_EXISTING in this provider and must not be used.
        Files.move(source, target);
    }
}
