package jp.hanaawase.web.lifecycle;

import java.io.IOException;
import jp.hanaawase.web.application.UpdateCoordinator;
import jp.hanaawase.web.application.UpdateRejectedException;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Common gate for reads, display preparation, forms and updates. It grants no operation ownership. */
public final class ReadinessGuard {
    private final ApplicationLifecycle lifecycle;
    private final UpdateCoordinator coordinator;
    public ReadinessGuard(ApplicationLifecycle lifecycle, UpdateCoordinator coordinator) {
        this.lifecycle = lifecycle; this.coordinator = coordinator;
    }
    public boolean isReady() {
        if (lifecycle.startupPhase() != DatabaseUsagePreparation.State.READY) return false;
        try { lifecycle.checkInternalUsage(); return true; }
        catch (IOException | RuntimeException unavailable) { return false; }
    }
    public void requireReady() {
        if (!isReady()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "保存データの利用準備が完了していません");
    }
    public boolean recoveryRequired() { return coordinator.recoveryRequired(); }
    public boolean inProgress() { return coordinator.inProgress(); }
    /** Read-only work is permitted during update recovery; never issue forms/tokens in this scope. */
    public <T> T withDatabase(ApplicationLifecycle.DatabaseWork<T> work) throws Exception {
        requireReady();
        return lifecycle.withPreparedDatabase(database -> { requireReady(); return work.run(database); });
    }
    /** The callback must still use Coordinator ownership/admission, tokens, and the same business TX. */
    public <T> T withUpdateDatabase(ApplicationLifecycle.DatabaseWork<T> work) throws Exception {
        return withDatabase(database -> {
            if (recoveryRequired()) throw new UpdateRejectedException(UpdateRejectedException.Reason.RECOVERY_REQUIRED);
            return work.run(database);
        });
    }
}
