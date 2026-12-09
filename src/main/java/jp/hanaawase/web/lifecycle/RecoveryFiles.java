package jp.hanaawase.web.lifecycle;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.*;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import jp.hanaawase.lifecycle.*;
import jp.hanaawase.persistence.*;

/** File and connection ownership for one offline command. Never grants Web readiness. */
final class RecoveryFiles implements AutoCloseable {
    private final LifecycleProcessLock life;
    private final Path target, source, backup;
    private final Map<Path, DatabaseProcessLock> locks = new LinkedHashMap<>();
    private final Map<Path, FileStamp> verifiedFiles = new LinkedHashMap<>();
    private final DatabaseResources resources;
    private final DatabaseVerifier verifier;
    private final Verification verification;
    private boolean retained;
    static final List<String> SIDECARS = List.of("-journal", "-shm", "-wal");

    interface Verification {
        DatabaseVerifier.Result verify(DatabaseVerifier verifier, LifecycleProcessLock lifecycle, DatabaseProcessLock database);
    }

    static RecoveryFiles open(Path home, Path target, Path source, Path backup, Verification verification) throws Exception {
        var life = LifecycleProcessLock.acquire(home);
        RecoveryFiles files = null;
        try {
            files = new RecoveryFiles(life, target, source, backup, verification);
            var paths = new TreeSet<Path>();
            paths.add(files.target);
            if (source != null) {
                paths.add(files.source);
                paths.add(files.backup);
                require(paths.size() == 3, "元対象・復元先・バックアップには別のパスを指定してください");
            }
            for (Path path : paths) {
                for (String suffix : List.of(".lock", "-journal", "-shm", "-wal"))
                    require(!paths.contains(Path.of(path + suffix)), "DBと関連ファイルのパスが重複しています");
                require(Files.isDirectory(path.getParent()), "DBの親ディレクトリを確認できません: " + path);
            }
            for (Path path : paths) files.acquire(path);
            return files;
        } catch (Exception | Error failure) {
            try { if (files == null) life.close(); else files.close(); }
            catch (IOException close) { failure.addSuppressed(close); }
            throw failure;
        }
    }

    private RecoveryFiles(LifecycleProcessLock life, Path target, Path source, Path backup, Verification verification) throws Exception {
        this.life = life;
        this.target = normalized(target);
        require((source == null) == (backup == null), "復元元とバックアップの両方を指定してください");
        this.source = source == null ? null : normalized(source);
        this.backup = backup == null ? null : normalized(backup);
        this.resources = DatabaseResources.load();
        this.verifier = resources.verifier();
        this.verification = verification;
    }

    static Path normalized(Path path) throws IOException {
        require(path != null && path.isAbsolute(), "絶対パスが必要です");
        return DatabasePaths.database(path.toString());
    }
    private DatabaseProcessLock acquire(Path path) throws IOException {
        require(!locks.containsKey(path), "復旧で使用するDBパスが重複しています");
        var lock = DatabaseProcessLock.acquire(path);
        locks.put(path, lock);
        return lock;
    }
    LifecycleProcessLock life() { return life; }
    DatabaseProcessLock targetLock() { return locks.get(target); }
    Path source() { return source; }
    Path backup() { return backup; }
    void retainLocks(Throwable problem) {
        retained = true;
        DatabasePreparation.retain(this);
        if (problem != null) DatabasePreparation.retain(problem);
    }
    void retainOnUnconfirmed(Throwable problem) {
        if (ExistingDatabaseConnections.cleanupUnconfirmed(problem)) retainLocks(problem);
    }
    @Override public void close() throws IOException {
        if (retained) return;
        try {
            for (var lock : new ArrayList<>(locks.values()).reversed()) lock.close();
            life.close();
        } catch (IOException failure) {
            retainLocks(failure);
            throw failure;
        }
    }
    private DatabaseVerifier.Result result(DatabaseProcessLock lock) throws IOException {
        var result = verification.verify(verifier, life, lock);
        if (result.cause() == DatabaseVerifier.Cause.CONNECTION_CLEANUP_UNCONFIRMED) {
            retainLocks(result.failure());
            throw new IOException("DB接続終了を確認できません", result.failure());
        }
        return result;
    }
    private ValidatedDatabase verified(DatabaseProcessLock lock) throws IOException {
        var result = result(lock);
        if (result.verdict() != DatabaseVerifier.Verdict.VALID)
            throw new IOException("DBの検証に失敗しました: " + result.cause(), result.failure());
        return result.database();
    }
    void verifyTarget() throws Exception {
        observe(target);
        try (var proof = verified(targetLock())) { proof.check(); }
        catch (Exception | Error failure) { retainOnUnconfirmed(failure); throw failure; }
        checkVerifiedFiles();
    }
    void confirmSourceFailure() throws Exception {
        observe(source);
        var result = result(locks.get(source));
        if (result.database() != null) {
            try (var proof = result.database()) { proof.check(); }
            catch (Exception | Error failure) { retainOnUnconfirmed(failure); throw failure; }
        }
        require(result.verdict() == DatabaseVerifier.Verdict.INVALID && switch (result.cause()) {
            case MISSING, INVALID_FORMAT, CORRUPTION, FOREIGN_KEY_VIOLATION, LOGICAL_INCONSISTENCY,
                    VERSION_MISMATCH, SCHEMA_MISMATCH, MASTER_MISMATCH -> true;
            default -> false;
        }, "元DBに確定した未解決障害がありません");
    }
    record Restore(DatabaseUsageRecord.Backup backup, Instant restoredAt, List<String> evidence) {}
    Restore verifyRestore(Path evidence) throws Exception { return verifyRestore(evidence, null); }
    Restore verifyRestore(Path evidence, DatabaseUsageRecord.Backup completed) throws Exception {
        for (Path file : List.of(target, backup, Path.of(backup + ".info.json"), Path.of(backup + ".checks.txt"),
                evidence.resolve("restore.json"))) observe(file);
        for (String suffix : SIDECARS) {
            require(!exists(Path.of(backup + suffix)), "バックアップの副ファイルを保全してください");
            if (completed == null) require(!exists(Path.of(target + suffix)), "復元先に副ファイルが残っています");
        }
        try (var backupProof = verified(locks.get(backup)); var targetProof = verified(targetLock())) {
            var binding = BackupEvidence.verify(source, backupProof, targetProof, evidence, completed);
            targetProof.check();
            backupProof.check();
            checkVerifiedFiles();
            return binding;
        } catch (Exception | Error failure) { retainOnUnconfirmed(failure); throw failure; }
    }

    record Retry(Path temporary, Path archive, Map<String, String> hashes) {
        List<String> evidence() { return List.of(archive.toString()); }
    }
    Retry inspectRetry(DatabaseUsageRecord record, UUID recoveryId) throws Exception {
        var event = record.history().getLast();
        require(record.state() == DatabaseUsageRecord.State.FAILED || record.state() == DatabaseUsageRecord.State.INITIALIZING,
                "対象の初期化失敗を確認できません");
        require((event.action() == DatabaseUsageRecord.Action.INITIALIZE || event.action() == DatabaseUsageRecord.Action.RETRY_INITIALIZATION)
                && event.operationId().equals(record.operationId()) && target.equals(Path.of(event.targetDatabase()))
                && !record.usedDatabases().stream().map(Path::of).anyMatch(target::equals), "初期化の由来または過去利用の条件が一致しません");
        Path temp = target.resolveSibling("." + target.getFileName() + "." + event.operationId() + ".initializing.db");
        require(temp.toString().equals(event.temporaryDatabase()) && normalized(temp).equals(temp), "初期化一時ファイルが記録と一致しません");
        boolean unpublished = event.stage().contains(";publication=NOT_PUBLISHED;");
        require(!event.stage().contains("publication=PUBLISHED") && !event.stage().contains("publication=UNCONFIRMED")
                && !event.stage().contains("PUBLISHED_VALIDATION") && !event.stage().contains("SUCCESS_RECORD"), "正式DBの公開を否定できません");
        require(!exists(target), "正式DBが既に存在します");
        for (String suffix : SIDECARS) require(!exists(Path.of(target + suffix)), "正式DBの副ファイルが残っています");
        try (var siblings = Files.list(target.getParent())) {
            String prefix = "." + target.getFileName() + ".";
            for (Path file : siblings.toList()) {
                String name = file.getFileName().toString();
                if (name.startsWith(prefix) && name.contains(".initializing.db") && !name.endsWith(".lock")) {
                    require(temp.equals(file) || SIDECARS.stream().anyMatch(suffix -> Path.of(temp + suffix).equals(file)),
                            "照合できない初期化資料が残っています: " + file);
                }
            }
        }
        require(!event.stage().contains("connectionsClosed=false"), "前回処理の接続終了が確認されていません");
        Path archive = target.resolveSibling("recovery-" + recoveryId);
        var hashes = new LinkedHashMap<String, String>();
        if (exists(temp)) {
            var tempLock = acquire(temp);
            var inspected = stamp(temp);
            for (String suffix : SIDECARS) {
                Path part = Path.of(temp + suffix);
                if (exists(part)) {
                    require(normalized(part).equals(part) && Files.size(part) == 0, "未解決のjournal/WALの内容を否定できません");
                    hashes.put(suffix, digest(part));
                }
            }
            try { verifyEmptyPreparation(tempLock, event.stage()); }
            catch (Exception | Error failure) { retainOnUnconfirmed(failure); throw failure; }
            require(inspected.equals(stamp(temp)), "検証中に一時DBが変化しました");
            hashes.put("", inspected.digest());
        } else {
            require(unpublished, "一時DBがなく正式DB未公開を確認できません");
            for (String suffix : SIDECARS) require(!exists(Path.of(temp + suffix)), "一時DBの副ファイルだけが残っています");
        }
        Files.createDirectory(archive);
        for (var entry : hashes.entrySet()) {
            Path saved = Files.copy(Path.of(temp + entry.getKey()), archive.resolve("preserved" + entry.getKey()));
            require(digest(saved).equals(entry.getValue()), "退避コピーが一致しません");
        }
        return new Retry(temp, archive, Map.copyOf(hashes));
    }

    // Called only after the new operation start is committed. Both copies survive partial relocation.
    void archiveRetry(Retry retry) throws IOException {
        life.checkHeld(); targetLock().checkHeld();
        require(!exists(target), "正式DBが出現しました");
        for (String suffix : List.of("", "-journal", "-shm", "-wal")) {
            Path file = Path.of(retry.temporary() + suffix);
            String saved = retry.hashes().get(suffix);
            require(saved == null ? !exists(file) : normalized(file).equals(file) && digest(file).equals(saved)
                    && digest(retry.archive().resolve("preserved" + suffix)).equals(saved), "退避前に資料が変わりました");
        }
        for (String suffix : retry.hashes().keySet())
            Files.move(Path.of(retry.temporary() + suffix), retry.archive().resolve("original" + suffix));
    }

    private void verifyEmptyPreparation(DatabaseProcessLock lock, String stage) throws Exception {
        Path path = lock.database();
        boolean early = stage.startsWith("START_RECORD") || stage.startsWith("INITIALIZATION") || stage.startsWith("TEMPORARY_FILE");
        if (Files.size(path) == 0) { require(early, "空の一時DBは記録された工程と一致しません"); return; }
        var checked = result(lock);
        if (checked.verdict() == DatabaseVerifier.Verdict.VALID) {
            try (var proof = checked.database(); var connection = proof.open(false); var sql = connection.createStatement()) {
                for (String table : List.of("players", "games", "game_players", "rounds", "round_results", "captured_cards", "round_yaku_results"))
                    try (var rows = sql.executeQuery("SELECT 1 FROM " + table + " LIMIT 1")) {
                        require(!rows.next(), "一時DBに保存済みデータがあります");
                    }
            }
            return;
        }
        require(early && checked.cause() == DatabaseVerifier.Cause.VERSION_MISMATCH, "一時DBの構造・工程を確認できません");
        // Only the trusted bootstrap's empty or cards-only prefix can be inspected here.
        try (var connection = ExistingDatabaseConnections.open(path, false); var sql = connection.createStatement()) {
            try (var rows = sql.executeQuery("PRAGMA user_version")) { require(rows.next() && rows.getInt(1) == 0, "一時DBの版が不正です"); }
            try (var rows = sql.executeQuery("PRAGMA integrity_check")) { require(rows.next() && rows.getString(1).equals("ok") && !rows.next(), "一時DBが破損しています"); }
            try (var rows = sql.executeQuery("SELECT sql FROM sqlite_schema")) {
                if (!rows.next()) return;
                String ddl = resources.masterSql().substring(resources.masterSql().indexOf("CREATE TABLE cards"));
                String expected = ddl.substring(0, ddl.indexOf(';')).replace("\r\n","\n");
                require(expected.equals(rows.getString(1).replace("\r\n","\n")) && !rows.next(), "不明な初期化途中の構造です");
            }
            try (var rows = sql.executeQuery("SELECT * FROM cards ORDER BY card_id")) {
                for (var card : resources.master().cards()) {
                    if (!rows.next()) return;
                    require(rows.getString("card_id").equals(Integer.toString(card.id()))
                            && rows.getString("month").equals(Integer.toString(card.month()))
                            && rows.getString("name").equals(card.name()) && rows.getString("card_type").equals(card.type().label())
                            && rows.getString("points").equals(Integer.toString(card.points()))
                            && rows.getString("image_path").equals(card.imagePath()), "途中のマスタが初期化SQLと一致しません");
                }
                require(!rows.next(), "不明なマスタ行があります");
            }
        }
    }
    static boolean exists(Path path) throws IOException {
        try { Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS); return true; }
        catch (NoSuchFileException absent) { return false; }
    }
    static String digest(Path path) throws IOException {
        try (var in = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            var hash = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[64 * 1024];
            for (int n; (n = in.read(buffer)) >= 0;) hash.update(buffer, 0, n);
            return HexFormat.of().formatHex(hash.digest());
        } catch (NoSuchAlgorithmException failure) { throw new AssertionError(failure); }
    }
    private record FileStamp(String identity, String digest) {}
    private static FileStamp stamp(Path path) throws IOException {
        if (!exists(path)) return null;
        require(normalized(path).equals(path), "検証中にパスが変化しました: " + path);
        return new FileStamp(DatabasePaths.fileIdentity(path), digest(path));
    }
    private void observe(Path path) throws IOException { verifiedFiles.put(path, stamp(path)); }
    void checkVerifiedFiles() throws IOException {
        life.checkHeld();
        for (var lock : locks.values()) lock.checkHeld();
        for (var file : verifiedFiles.entrySet()) {
            require(Objects.equals(file.getValue(), stamp(file.getKey())), "検証済みファイルが変化しました: " + file.getKey());
        }
    }
    static void require(boolean condition, String message) throws IOException {
        if (!condition) throw new IOException(message);
    }
}
