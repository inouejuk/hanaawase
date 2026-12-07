package jp.hanaawase.web.application;

import java.time.Instant;
import java.util.UUID;

/** Published operational metadata only; never exposes a mutable form or a session identifier. */
public record UpdateView(UUID bootId, long generation, Ownership ownership,
        boolean inProgress, boolean recoveryRequired, Instant acquiredAt, Instant lastUsedAt) {
    public enum Ownership { NONE, OWNER, OTHER, EXPIRED }
}
