package jp.hanaawase.lifecycle;

import java.io.IOException;
import java.nio.file.Path;

/** An observed cooperative lock conflict, distinct from path and access failures. */
public final class ProcessLockConflictException extends IOException {
    private static final long serialVersionUID = 1L;
    public ProcessLockConflictException(Path path, Throwable cause) {
        super("Lock already held: " + path, cause);
    }
}
