package jp.hanaawase.web;

import java.nio.file.*;
import jp.hanaawase.web.lifecycle.ApplicationLifecycle;

/** An explicitly unknown history preserves the earlier HTTP tests' unavailable-DB precondition. */
public final class UnreadyLifecycleTestSupport {
    private UnreadyLifecycleTestSupport() { }
    public static ApplicationLifecycle create(String purpose) throws Exception {
        Path parent = Path.of("build/phase2-verification/step05-4-D/legacy-http", purpose).toAbsolutePath();
        Files.createDirectories(parent); Path home = Files.createTempDirectory(parent, "home-");
        Files.createDirectory(home.resolve(".hanaawase"));
        return new ApplicationLifecycle(home, null);
    }
}
