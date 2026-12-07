package jp.hanaawase.web.application;

import java.time.Instant;
import java.util.UUID;

/** Immutable lease, independent of the Servlet container's access time. */
final class OperationSession {
    final UUID id;
    final String httpSessionId;
    final Instant acquiredAt;
    final Instant lastUsedAt;

    OperationSession(String httpSessionId, Instant now) {
        this(UUID.randomUUID(), httpSessionId, now, now);
    }

    private OperationSession(UUID id, String httpSessionId, Instant acquiredAt, Instant lastUsedAt) {
        this.id = id;
        this.httpSessionId = httpSessionId;
        this.acquiredAt = acquiredAt;
        this.lastUsedAt = lastUsedAt;
    }

    OperationSession usedAt(Instant now) {
        return new OperationSession(id, httpSessionId, acquiredAt, now);
    }

    boolean owns(UpdateCoordinator.Caller caller) {
        return httpSessionId.equals(caller.httpSessionId());
    }
}
