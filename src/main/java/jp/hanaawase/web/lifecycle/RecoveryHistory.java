package jp.hanaawase.web.lifecycle;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Files;
import java.time.Instant;
import java.util.*;

import static jp.hanaawase.web.lifecycle.DatabaseUsageRecord.*;

/** Identity checks shared by the two offline recovery commands. */
record RecoveryHistory(Action action, Path target, Path source, UUID failedId, Path backup, Path evidence) {
    Path failedTarget() { return source == null ? target : source; }

    void checkPreservedRecord(DatabaseUsageRecord live) throws IOException {
        if (evidence == null) return;
        var file = evidence.resolve("database-state.json");
        if (!jp.hanaawase.lifecycle.DatabasePaths.database(file.toString()).equals(file))
            throw new IOException("保全した記録のパスが変化しました。");
        var preserved = RegistryCodec.decode(Files.readAllBytes(file));
        var recent = live.history().getLast();
        boolean observedInterruption = recent.stage().equals("REGISTRY_SAVE_INTERRUPTED")
                && live.revision() == preserved.revision()
                && live.history().subList(0, live.history().size() - 1).equals(preserved.history())
                && live.usedDatabases().equals(preserved.usedDatabases())
                && Objects.equals(live.currentDatabase(), preserved.currentDatabase());
        if (!preserved.equals(live) && !observedInterruption)
            throw new IOException("現在の履歴と保全した利用管理記録が一致しません。");
    }

    /** A normal startup appends REGISTER_EXISTING for the same DB. Any other later operation supersedes the receipt. */
    Event completed(DatabaseUsageRecord record) throws IOException {
        if (record.state() != State.READY || !target.equals(Path.of(record.currentDatabase()))) return null;
        for (var it = record.history().listIterator(record.history().size()); it.hasPrevious();) {
            var event = it.previous();
            if (!target.equals(Path.of(event.targetDatabase())) || event.failureReason() != null) break;
            if (event.action() == Action.REGISTER_EXISTING && event.stage().startsWith("COMPLETE")) continue;
            var facts = event.recovery();
            if (event.action() == action && facts != null && "COMPLETE".equals(facts.result())
                    && failedTarget().equals(Path.of(facts.sourceDatabase()))
                    && Objects.equals(facts.sourceOperationId(), failedId)
                    && Objects.equals(backup, facts.backup() == null ? null : Path.of(facts.backup().path()))
                    && requestedEvidenceMatches(facts)) return event;
            break;
        }
        return null;
    }
    private boolean requestedEvidenceMatches(Recovery facts) {
        int implicitFiles = switch (action) {
            case RETRY_INITIALIZATION -> 1;
            case REGISTER_RESTORED -> 3;
            default -> 0;
        };
        return evidence == null ? facts.evidence().size() == implicitFiles
                : facts.evidence().size() == implicitFiles + 1 && facts.evidence().getLast().equals(evidence.toString());
    }

    void requireFailure(DatabaseUsageRecord record, boolean reconstructed) throws IOException {
        if (record.history().isEmpty()) throw new IOException("利用履歴を確定できません。");
        var last = record.history().getLast();
        if (!failedTarget().equals(Path.of(last.targetDatabase()))) throw new IOException("元の失敗対象が一致しません。");
        if (record.state() == State.READY) {
            // A B-stage refusal precedes operation creation. Its last READY ID identifies a success.
            if (failedId != null || evidence == null || (action != Action.REGISTER_RESTORED
                    && !(action == Action.REPAIR_REGISTRY && reconstructed)))
                throw new IOException("指定した処理に対応する未解決の失敗がありません。");
        } else if ((record.state() != State.INITIALIZING && record.state() != State.FAILED)
                || !record.operationId().equals(failedId)) {
            throw new IOException("失敗処理IDが必要です。対象と最新の処理記録を確認してください。");
        }
        if (action == Action.RETRY_INITIALIZATION && (last.action() != Action.INITIALIZE
                && last.action() != Action.RETRY_INITIALIZATION))
            throw new IOException("新規初期化の失敗ではありません。");
        if (record.currentDatabase() != null && !failedTarget().equals(Path.of(record.currentDatabase())))
            throw new IOException("元の失敗対象と現在の正式DBが異なります。");
        if (action == Action.REGISTER_RESTORED && previouslyUsed(record, target))
            throw new IOException("復元先は未使用だった別のパスを指定してください。");
    }

    private static boolean previouslyUsed(DatabaseUsageRecord record, Path path) {
        if (record.usedDatabases().stream().map(Path::of).anyMatch(path::equals)) return true;
        for (var event : record.history()) {
            if (path.equals(Path.of(event.targetDatabase()))
                    || event.temporaryDatabase() != null && path.equals(Path.of(event.temporaryDatabase()))) return true;
            var facts = event.recovery();
            if (facts != null && (path.equals(Path.of(facts.sourceDatabase()))
                    || facts.backup() != null && path.equals(Path.of(facts.backup().path()))
                    || facts.evidence().stream().map(Path::of).anyMatch(path::equals))) return true;
        }
        return false;
    }

    DatabaseUsageRecord append(DatabaseUsageRecord previous, UUID recoveryId, State state, Path temporary,
                               String stage, String failure, Backup verifiedBackup, Instant restoredAt,
                               List<String> materials) {
        var now = Instant.now();
        var refs = new LinkedHashSet<>(materials);
        if (evidence != null) refs.add(evidence.toString());
        var facts = new Recovery(failedTarget().toString(), failedId, restoredAt, now,
                state == State.READY ? "COMPLETE" : state.name(), verifiedBackup, List.copyOf(refs));
        var event = new Event(recoveryId, action, target.toString(), temporary == null ? null : temporary.toString(),
                stage, failure, now, facts);
        var history = new ArrayList<>(previous.history());
        history.add(event);
        var used = new ArrayList<>(previous.usedDatabases());
        String current = previous.currentDatabase();
        if (state == State.READY) {
            current = target.toString();
            if (!used.contains(current)) used.add(current);
        }
        return new DatabaseUsageRecord(1, Math.incrementExact(previous.revision()), state, current, used, recoveryId, history);
    }
}
