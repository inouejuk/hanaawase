package jp.hanaawase.persistence;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.sql.*;
import java.util.*;
import jp.hanaawase.lifecycle.*;
import jp.hanaawase.scoring.CardMaster;

/** Read-only whole-DB validation, independent of startup state, registry, and repair. */
public final class DatabaseVerifier {
    public enum Verdict { VALID, INVALID, UNVERIFIABLE }
    public enum Cause {
        NONE, LOCK_REQUIRED, INVALID_PATH, MISSING, INVALID_FORMAT, ACCESS_UNAVAILABLE,
        VERSION_MISMATCH, SCHEMA_MISMATCH, CORRUPTION, FOREIGN_KEY_VIOLATION,
        MASTER_MISMATCH, LOGICAL_INCONSISTENCY, TEMPORARY_ACCESS, JOURNAL_STATE, CONNECTION_CLEANUP_UNCONFIRMED, UNVERIFIABLE
    }
    public record Result(Verdict verdict, Cause cause, ValidatedDatabase database, Throwable failure) {
        public Result(Verdict verdict, Cause cause, ValidatedDatabase database) { this(verdict, cause, database, null); }
    }
    private final DatabaseSchema schema;
    private final CardMaster master;

    /** Trusted reference data only; never populated from an HTTP request or the target DB. */
    public DatabaseVerifier(String masterSql, String gameSql, CardMaster master) throws SQLException {
        this.schema = new DatabaseSchema(masterSql, gameSql); this.master = Objects.requireNonNull(master);
    }

    public Result verify(LifecycleProcessLock lifecycle, DatabaseProcessLock database) {
        Cause stage = Cause.LOCK_REQUIRED;
        ValidatedDatabase evidence = null;
        try {
            Objects.requireNonNull(lifecycle).checkHeld(); Objects.requireNonNull(database).checkHeld();
            stage = Cause.INVALID_PATH;
            Path path = DatabasePaths.database(database.database().toString());
            if (!path.equals(database.database())) return bad(Verdict.UNVERIFIABLE, stage);
            stage = Cause.MISSING;
            BasicFileAttributes identity = Files.readAttributes(path, BasicFileAttributes.class);
            stage = Cause.INVALID_FORMAT;
            if (!identity.isRegularFile() || identity.size() < 100) return bad(Verdict.INVALID, stage);
            byte[] header;
            stage = Cause.ACCESS_UNAVAILABLE;
            try (var input = Files.newInputStream(path)) { header = input.readNBytes(100); }
            stage = Cause.INVALID_FORMAT;
            if (header.length != 100 || !Arrays.equals(Arrays.copyOf(header, 16),
                    "SQLite format 3\0".getBytes(StandardCharsets.US_ASCII))) return bad(Verdict.INVALID, stage);
            // A ro connection may create/update WAL/SHM or require journal recovery. Preserve first.
            if (header[18] == 2 || header[19] == 2) return bad(Verdict.UNVERIFIABLE, Cause.JOURNAL_STATE);
            stage = Cause.JOURNAL_STATE;
            for (String suffix : List.of("-wal", "-shm", "-journal")) {
                try {
                    var related = Files.readAttributes(path.resolveSibling(path.getFileName() + suffix), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                    if (!related.isRegularFile() || related.size() != 0) return bad(Verdict.UNVERIFIABLE, Cause.JOURNAL_STATE);
                } catch (NoSuchFileException absent) { /* Absence differs from inaccessible state. */ }
            }
            stage = Cause.ACCESS_UNAVAILABLE;
            evidence = new ValidatedDatabase(lifecycle, database, DatabasePaths.fileIdentity(path));
            // Connection is closed before evidence is returned; all checks share one read snapshot.
            try (var connection = evidence.open(false)) {
                execute(connection, "BEGIN");
                boolean ended = false;
                Throwable primary = null;
                try {
                    stage = Cause.VERSION_MISMATCH;
                    if (!rows(connection, "PRAGMA user_version").equals(List.of(List.of("1")))) return bad(Verdict.INVALID, stage);
                    stage = Cause.SCHEMA_MISMATCH;
                    schema.check(connection);
                    stage = Cause.FOREIGN_KEY_VIOLATION;
                    if (!rows(connection, "PRAGMA foreign_key_check").isEmpty()) return bad(Verdict.INVALID, stage);
                    stage = Cause.MASTER_MISMATCH;
                    if (!SqliteDatabase.loadMaster(connection).cards().equals(master.cards())) return bad(Verdict.INVALID, stage);
                    stage = Cause.CORRUPTION;
                    var integrity = rows(connection, "PRAGMA integrity_check");
                    if (!integrity.equals(List.of(List.of("ok")))) {
                        boolean invalidData = !integrity.isEmpty() && integrity.stream().allMatch(row ->
                                row.getFirst().startsWith("CHECK constraint failed") || row.getFirst().startsWith("NULL value in"));
                        return bad(Verdict.INVALID, invalidData ? Cause.LOGICAL_INCONSISTENCY : stage);
                    }
                    stage = Cause.LOGICAL_INCONSISTENCY;
                    schema.checkData(connection);
                    GameService.verifyStoredData(connection);
                    evidence.check();
                    execute(connection, "COMMIT");
                    ended = true;
                } catch (Exception | Error failure) { primary = failure; throw failure; }
                finally {
                    if (!ended) {
                        try { execute(connection, "ROLLBACK"); }
                        catch (SQLException | RuntimeException | Error rollback) {
                            if (primary != null) primary.addSuppressed(rollback); else throw rollback;
                        }
                    }
                }
                stage = Cause.ACCESS_UNAVAILABLE;
            }
            evidence.check();
            return new Result(Verdict.VALID, Cause.NONE, evidence);
        } catch (Exception | Error failure) {
            if ((evidence != null && evidence.hasOpenConnections()) || ExistingDatabaseConnections.cleanupUnconfirmed(failure)) {
                if (evidence != null) RETAINED.add(evidence);
                RETAINED_FAILURES.add(failure);
                return new Result(Verdict.UNVERIFIABLE, Cause.CONNECTION_CLEANUP_UNCONFIRMED, null, failure);
            }
            if (failure instanceof NoSuchFileException) return new Result(Verdict.INVALID, Cause.MISSING, null, failure);
            if (failure instanceof AccessDeniedException) return new Result(Verdict.UNVERIFIABLE, Cause.ACCESS_UNAVAILABLE, null, failure);
            if (failure instanceof SQLException sql) {
                if ("SCHEMA_UNVERIFIABLE".equals(sql.getSQLState())) return new Result(Verdict.UNVERIFIABLE, Cause.SCHEMA_MISMATCH, null, failure);
                int code = sql.getErrorCode() & 255;
                return new Result(code == 11 || code == 26 ? Verdict.INVALID : Verdict.UNVERIFIABLE,
                    code == 5 || code == 6 ? Cause.TEMPORARY_ACCESS : code == 11 ? Cause.CORRUPTION
                    : code == 26 ? Cause.INVALID_FORMAT : stage, null, failure);
            }
            return new Result(failure instanceof IllegalArgumentException || failure instanceof IllegalStateException ? Verdict.INVALID : Verdict.UNVERIFIABLE, stage, null, failure);
        }
    }

    private static final java.util.Set<ValidatedDatabase> RETAINED = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final java.util.Set<Throwable> RETAINED_FAILURES = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static Result bad(Verdict verdict, Cause cause) { return new Result(verdict, cause, null); }
    static void execute(Connection connection, String sql) throws SQLException {
        try (var statement = connection.createStatement()) { statement.execute(sql); }
    }
    static List<List<String>> rows(Connection connection, String sql) throws SQLException {
        try (var statement = connection.createStatement(); var result = statement.executeQuery(sql)) {
            var rows = new ArrayList<List<String>>();
            while (result.next()) {
                var row = new ArrayList<String>();
                for (int col = 1; col <= result.getMetaData().getColumnCount(); col++) row.add(result.getString(col));
                rows.add(Collections.unmodifiableList(row));
            }
            return List.copyOf(rows);
        }
    }
}
