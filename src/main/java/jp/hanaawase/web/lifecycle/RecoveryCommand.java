package jp.hanaawase.web.lifecycle;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.*;
import java.util.*;
import jp.hanaawase.lifecycle.LifecycleProcessLock;
import jp.hanaawase.lifecycle.ProcessLockConflictException;
import jp.hanaawase.persistence.DatabaseVerifier;

import static jp.hanaawase.web.lifecycle.DatabaseUsageRecord.*;
import static jp.hanaawase.web.lifecycle.RecoveryFiles.require;

/** Offline entry point using the same home, database and locks as normal startup. */
public final class RecoveryCommand {
    private static final String PREFIX = "--hanaawase.";
    private static final String ACTION = "recovery-action";
    private static final String TARGET = "database-path";
    private static final String SOURCE = "recovery-source-path";
    private static final String ID = "recovery-operation-id";
    private static final String BACKUP = "recovery-backup-path";
    private static final String EVIDENCE = "recovery-evidence-path";
    private static final Set<String> OPTIONS = Set.of(ACTION, TARGET, SOURCE, ID, BACKUP, EVIDENCE);

    private RecoveryCommand() {}

    public static boolean requested(String[] args) {
        return Arrays.stream(args).anyMatch(arg -> arg.startsWith(PREFIX + "recovery-"));
    }

    public static int run(String[] args, PrintStream output, PrintStream errors) {
        final RecoveryHistory request;
        try {
            request = parse(args);
        } catch (IllegalArgumentException | IOException failure) {
            errors.println("復旧引数を確認してください。 " + failure.getMessage());
            return 2;
        }
        try {
            var completed = execute(Path.of(System.getProperty("user.home")), request);
            output.println("復旧結果を確認しました。復旧処理ID " + completed.operationId());
            output.println("正式対象DB " + completed.targetDatabase());
            output.println("復旧引数を外して通常起動し、S00で利用準備完了を確認してください。");
            return 0;
        } catch (ProcessLockConflictException busy) {
            errors.println("別のアプリまたは処理が排他ロックを保持しています。終了後に再実行してください。");
            return 3;
        } catch (Exception failure) {
            errors.println("復旧処理を停止しました。元DB・関連ファイルと管理記録を保全してください。");
            failure.printStackTrace(errors);
            return 1;
        }
    }

    static RecoveryHistory parse(String[] args) throws IOException {
        var options = new HashMap<String, String>();
        for (String arg : args) {
            int equals = arg.indexOf('=');
            require(arg.startsWith(PREFIX) && equals > PREFIX.length(), "引数は --hanaawase.<名前>=<値> の形式で指定してください。");
            String name = arg.substring(PREFIX.length(), equals);
            String value = arg.substring(equals + 1);
            require(OPTIONS.contains(name) && !value.isBlank() && options.putIfAbsent(name, value) == null,
                    "空・重複・非対応の引数です。 " + name);
        }
        String operation = options.get(ID);
        UUID id = operation == null ? null : UUID.fromString(operation);
        require(id == null || id.toString().equals(operation), "処理IDは記録どおりの形式で指定してください。");
        Path target = absolute(options.get(TARGET));
        require(target != null, "database-path が必要です。");
        Path source = absolute(options.get(SOURCE));
        Path backup = absolute(options.get(BACKUP));
        Path evidence = absolute(options.get(EVIDENCE));
        Action action = switch (options.getOrDefault(ACTION, "")) {
            case "retry-initialization" -> Action.RETRY_INITIALIZATION;
            case "repair-registry" -> source == null ? Action.REPAIR_REGISTRY : Action.REGISTER_RESTORED;
            default -> throw new IOException("recovery-action を確認してください。");
        };
        if (action == Action.REGISTER_RESTORED) {
            require(backup != null && evidence != null, "復元先登録にはバックアップと保全資料が必要です。");
        } else {
            require(source == null && backup == null, "元対象とバックアップは復元先登録で指定してください。");
            require(action != Action.RETRY_INITIALIZATION || id != null, "初期化の失敗処理IDが必要です。");
        }
        return new RecoveryHistory(action, target, source, id, backup, evidence);
    }

    private static Path absolute(String value) throws IOException {
        if (value == null) return null;
        Path path = Path.of(value);
        require(path.isAbsolute(), "絶対パスを指定してください。 " + path);
        return path;
    }

    interface Hooks {
        default DatabaseUsageRegistry registry(LifecycleProcessLock lock) throws IOException { return DatabaseUsageRegistry.open(lock); }
        default RecoveryFiles.Verification verification() { return DatabaseVerifier::verify; }
    }

    static Event execute(Path home, RecoveryHistory input) throws Exception {
        return execute(home, input, new Hooks() {});
    }

    static Event execute(Path home, RecoveryHistory input, Hooks hooks) throws Exception {
        try (var files = RecoveryFiles.open(home, input.target(), input.source(), input.backup(), hooks.verification())) {
            var store = hooks.registry(files.life());
            Path evidence = input.evidence();
            if (evidence != null) {
                evidence = evidence.toRealPath();
                require(Files.isDirectory(evidence) && !evidence.equals(store.path().getParent()),
                        "利用管理記録の原本とは別の保全資料ディレクトリを指定してください。");
            }
            var request = new RecoveryHistory(input.action(), files.targetLock().database(),
                    files.source(), input.failedId(), files.backup(), evidence);
            var snapshot = store.readForRecovery(evidence);
            var record = snapshot.record();
            var completed = request.completed(record);
            if (completed != null && !snapshot.reconstructed()) {
                verify(files, request, completed.recovery().backup());
                files.checkVerifiedFiles();
                if (snapshot.requiresResolution()) saved(store.finishRecovery(snapshot, files.targetLock()));
                return completed;
            }
            var pending = snapshot.pendingRecovery();
            // Initialization has already published its DB. Recheck it and finish the documented
            // success write under the original retry ID instead of preparing another DB.
            if (request.action() == Action.RETRY_INITIALIZATION && pending != null && record.state() == State.INITIALIZING
                    && record.operationId().equals(pending.operationId()) && (completed = request.completed(pending)) != null) {
                verify(files, request, null);
                saved(store.saveRecovery(snapshot, files.targetLock(), pending));
                return completed;
            }
            request.requireFailure(record, snapshot.reconstructed());
            if (evidence != null && !snapshot.reconstructed()) request.checkPreservedRecord(record);
            if (request.action() == Action.RETRY_INITIALIZATION) return retry(files, request, store, snapshot);
            if (request.action() == Action.REGISTER_RESTORED && record.state() == State.READY) files.confirmSourceFailure();
            var restore = verify(files, request, null);
            var next = request.append(record, UUID.randomUUID(), State.READY, null, "COMPLETE", null,
                    restore == null ? null : restore.backup(), restore == null ? null : restore.restoredAt(),
                    restore == null ? List.of() : restore.evidence());
            files.checkVerifiedFiles();
            saved(store.saveRecovery(snapshot, files.targetLock(), next));
            return next.history().getLast();
        }
    }

    private static RecoveryFiles.Restore verify(RecoveryFiles files, RecoveryHistory request, Backup completed) throws Exception {
        if (request.action() == Action.REGISTER_RESTORED) return files.verifyRestore(request.evidence(), completed);
        files.verifyTarget();
        return null;
    }

    private static Event retry(RecoveryFiles files, RecoveryHistory request, DatabaseUsageRegistry store,
                               DatabaseUsageRegistry.Snapshot initial) throws Exception {
        UUID id = UUID.randomUUID();
        var archive = files.inspectRetry(initial.record(), id);
        var preparation = new DatabasePreparation(DatabaseResources.load());
        var result = preparation.create(files.life(), files.targetLock(), start -> {
            require(id.equals(start.operationId()) && request.target().equals(start.target()),
                    "初期化再試行の対象が変化しました。");
            var marked = request.append(initial.record(), id, State.INITIALIZING, start.temporary(),
                    "START_RECORD", null, null, null, archive.evidence());
            saved(store.saveRecovery(initial, files.targetLock(), marked));
            files.archiveRetry(archive);
        }, id, null);
        if (!result.connectionsClosed()) files.retainLocks(result.failure());
        if (result.database() != null) {
            try (var proof = result.database()) { proof.check(); }
            catch (Exception | Error failure) { files.retainOnUnconfirmed(failure); throw failure; }
        }
        var snapshot = store.read();
        boolean owned = snapshot.kind() == DatabaseUsageRegistry.Kind.PRESENT && id.equals(snapshot.record().operationId())
                && snapshot.record().state() == State.INITIALIZING;
        boolean complete = result.outcome() == DatabasePreparation.Outcome.PREPARED && result.connectionsClosed();
        String publication = result.outcome() == DatabasePreparation.Outcome.PUBLICATION_UNCONFIRMED
                ? "UNCONFIRMED" : result.published() ? "PUBLISHED" : "NOT_PUBLISHED";
        if (owned) {
            String stage = result.stage().name() + ";publication=" + publication + ";connectionsClosed=" + result.connectionsClosed();
            var next = request.append(snapshot.record(), id, complete ? State.READY : State.FAILED,
                    result.request().temporary(), stage, complete ? null : "初期化再試行に失敗しました。 " + result.cause(),
                    null, null, archive.evidence());
            saved(store.saveRecovery(snapshot, files.targetLock(), next));
            if (complete) return next.history().getLast();
        }
        throw new IOException("初期化再試行を完了できませんでした。復旧処理ID " + id + " " + result.stage(), result.failure());
    }

    private static void saved(DatabaseUsageRegistry.SaveResult result) throws IOException {
        require(result != null, "管理記録の保存結果がありません。");
        if (result.outcome() != DatabaseUsageRegistry.Outcome.SAVED)
            throw new IOException("管理記録の保存結果 " + result.outcome(), result.failure());
    }
}
