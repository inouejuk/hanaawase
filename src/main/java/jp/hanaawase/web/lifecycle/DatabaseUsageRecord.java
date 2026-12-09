package jp.hanaawase.web.lifecycle;

import java.nio.file.Path;
import java.time.Instant;
import java.util.*;

/** Persistent facts only. These states grant neither startup permission nor database access. */
public record DatabaseUsageRecord(int formatVersion, long revision, State state, String currentDatabase,
                                  List<String> usedDatabases, UUID operationId, List<Event> history) {
    public enum State { UNINITIALIZED, INITIALIZING, READY, FAILED }
    public enum Action { INITIALIZE, REGISTER_EXISTING, RETRY_INITIALIZATION, REPAIR_REGISTRY, REGISTER_RESTORED }
    public record Backup(String path, Instant takenAt, String sourceDatabase, int schemaVersion,
                         String validationRecord, String sha256) {
        public Backup {
            absolute(path); Objects.requireNonNull(takenAt); absolute(sourceDatabase); text(validationRecord);
            require(schemaVersion == 1, "Only database schema version 1 is supported");
            require(sha256 == null || sha256.matches("[0-9a-fA-F]{64}"), "Invalid backup hash");
        }
    }
    public record Recovery(String sourceDatabase, UUID sourceOperationId, Instant restoredAt, Instant registeredAt,
                           String result, Backup backup, List<String> evidence) {
        public Recovery {
            absolute(sourceDatabase); Objects.requireNonNull(registeredAt); text(result);
            evidence = List.copyOf(evidence); evidence.forEach(DatabaseUsageRecord::absolute);
        }
    }
    public record Event(UUID operationId, Action action, String targetDatabase, String temporaryDatabase,
                        String stage, String failureReason, Instant at, Recovery recovery) {
        public Event {
            Objects.requireNonNull(operationId); Objects.requireNonNull(action); absolute(targetDatabase);
            if (temporaryDatabase != null) {
                absolute(temporaryDatabase); require(!temporaryDatabase.equals(targetDatabase), "Temporary equals target");
            }
            text(stage); if (failureReason != null) text(failureReason); Objects.requireNonNull(at);
            if (action == Action.REGISTER_RESTORED) {
                require(recovery != null && recovery.backup() != null && recovery.restoredAt() != null
                        && !recovery.sourceDatabase().equals(targetDatabase) && !recovery.evidence().isEmpty(), "Incomplete restoration facts");
            }
        }
    }
    public DatabaseUsageRecord {
        require(formatVersion == 1 && revision >= 0, "Unsupported record version/revision");
        Objects.requireNonNull(state); usedDatabases = List.copyOf(usedDatabases); history = List.copyOf(history);
        usedDatabases.forEach(DatabaseUsageRecord::absolute);
        require(new HashSet<>(usedDatabases).size() == usedDatabases.size(), "Duplicate used path");
        if (currentDatabase != null) {
            absolute(currentDatabase); require(usedDatabases.contains(currentDatabase), "Current path is not in used history");
        }
        if (state == State.UNINITIALIZED) require(currentDatabase == null && usedDatabases.isEmpty()
                && operationId == null && history.isEmpty(), "Used history cannot become uninitialized");
        else {
            require(operationId != null && !history.isEmpty() && operationId.equals(history.getLast().operationId()), "Missing operation facts");
            if (state == State.READY) require(currentDatabase != null && currentDatabase.equals(history.getLast().targetDatabase()), "Ready record needs its current database operation");
            if (state == State.FAILED) require(history.getLast().failureReason() != null, "Failed record needs reason");
        }
    }
    public static DatabaseUsageRecord unused() { return new DatabaseUsageRecord(1, 0, State.UNINITIALIZED, null, List.of(), null, List.of()); }
    private static void absolute(String value) {
        text(value); Path path = Path.of(value);
        require(path.isAbsolute() && path.normalize().toString().equals(value), "Expected normalized absolute path");
    }
    private static void text(String value) { require(value != null && !value.isBlank(), "Missing text"); }
    private static void require(boolean valid, String message) { if (!valid) throw new IllegalArgumentException(message); }
}
