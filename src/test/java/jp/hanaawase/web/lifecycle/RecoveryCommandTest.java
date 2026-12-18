package jp.hanaawase.web.lifecycle;

import java.io.*;
import java.nio.file.*;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import jp.hanaawase.lifecycle.*;
import jp.hanaawase.persistence.*;
import jp.hanaawase.web.application.UpdateCoordinator;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static jp.hanaawase.web.lifecycle.DatabaseUsageRecord.*;
import static jp.hanaawase.web.lifecycle.DatabaseVerifierTest.definition;
import static jp.hanaawase.web.lifecycle.DatabaseVerifierTest.sql;
import static org.assertj.core.api.Assertions.*;

@EnabledOnOs(OS.WINDOWS)
class RecoveryCommandTest {
    private Path root, home, target, registry;
    private final UUID failureId = UUID.randomUUID();

    @BeforeEach void setup() throws Exception {
        var parent = Files.createDirectories(Path.of("build/phase2-verification/step05-5/command").toAbsolutePath());
        root = Files.createTempDirectory(parent, "run-");
        home = Files.createDirectory(root.resolve("home"));
        target = root.resolve("saved.db");
        registry = home.resolve(".hanaawase/config/database-state.json");
    }

    private void failed(Action action, Path temporary, String stage) throws Exception {
        try (var life = LifecycleProcessLock.acquire(home); var db = DatabaseProcessLock.acquire(target)) {
            var store = DatabaseUsageRegistry.open(life);
            var event = new Event(failureId, action, target.toString(), temporary == null ? null : temporary.toString(),
                    stage, "failed during startup", Instant.now(), null);
            var state = new DatabaseUsageRecord(1, 0, State.FAILED, null, List.of(), failureId, List.of(event));
            assertThat(store.save(store.read(), db, state).outcome()).isEqualTo(DatabaseUsageRegistry.Outcome.SAVED);
        }
    }

    private RecoveryHistory request(Action action) {
        return new RecoveryHistory(action, target, null, failureId, null, null);
    }

    private DatabaseUsageRecord record() throws IOException { return RegistryCodec.decode(Files.readAllBytes(registry)); }

    private Path temporary() { return root.resolve(".saved.db." + failureId + ".initializing.db"); }

    @Test void explicitRetryPreservesVerifiedEmptyUnpublishedFilesAndCanBeReplayed() throws Exception {
        var temp = temporary();
        Files.createFile(temp);
        Files.createFile(Path.of(temp + "-journal"));
        failed(Action.INITIALIZE, temp, "INITIALIZATION;publication=NOT_PUBLISHED;connectionsClosed=true");
        var failure = record();
        try (var lifecycle = new ApplicationLifecycle(home, target.toString())) {
            lifecycle.prepareInternalUsage();
            assertThat(lifecycle.internalUsageStatus().state()).isEqualTo(DatabaseUsagePreparation.State.FAILED);
        }
        var command = request(Action.RETRY_INITIALIZATION);
        var done = RecoveryCommand.execute(home, command);
        assertThat(record().history()).startsWith(failure.history().getFirst()).hasSize(3);
        assertThat(done.operationId()).isNotEqualTo(failureId);
        var archive = Path.of(done.recovery().evidence().getFirst());
        assertThat(archive.resolve("original")).isEmptyFile();
        assertThat(archive.resolve("original-journal")).isEmptyFile();
        assertThat(temp).doesNotExist();
        try (var lifecycle = new ApplicationLifecycle(home, target.toString())) {
            lifecycle.prepareInternalUsage();
            assertThat(lifecycle.internalUsageStatus().state()).isEqualTo(DatabaseUsagePreparation.State.READY);
        }
        var bytes = Files.readAllBytes(registry);
        assertThat(RecoveryCommand.execute(home, command)).isEqualTo(done);
        assertThat(Files.readAllBytes(registry)).isEqualTo(bytes);
    }

    @Test void retryRefusesPublishedDbAndTemporaryDbWithAnyBusinessData() throws Exception {
        var temp = temporary();
        SqliteDatabase.initialize(temp, Path.of("."));
        new GameService(temp).registerPlayer("preserved");
        failed(Action.INITIALIZE, temp, "VALIDATION;publication=NOT_PUBLISHED;connectionsClosed=true");
        byte[] old = Files.readAllBytes(registry), business = Files.readAllBytes(temp);
        assertThatThrownBy(() -> RecoveryCommand.execute(home, request(Action.RETRY_INITIALIZATION))).isInstanceOf(IOException.class);
        Files.copy(temp, target);
        assertThatThrownBy(() -> RecoveryCommand.execute(home, request(Action.RETRY_INITIALIZATION))).isInstanceOf(IOException.class);
        assertThat(Files.readAllBytes(target)).isEqualTo(business);
        assertThat(Files.readAllBytes(temp)).isEqualTo(business);
        assertThat(Files.readAllBytes(registry)).isEqualTo(old);
    }

    @Test void normalRepairChangesOnlyRegistryAndRefusesLocksAndOldId() throws Exception {
        SqliteDatabase.initialize(target, Path.of("."));
        var game = new GameService(target);
        var person = game.registerPlayer("保存済み");
        failed(Action.INITIALIZE, temporary(), "SUCCESS_RECORD;publication=PUBLISHED;connectionsClosed=true");
        var history = record().history();
        var db = Files.readAllBytes(target);
        var mtime = Files.getLastModifiedTime(target);
        var command = request(Action.REPAIR_REGISTRY);
        try (var held = LifecycleProcessLock.acquire(home)) {
            assertThatThrownBy(() -> RecoveryCommand.execute(home, command)).isInstanceOf(ProcessLockConflictException.class);
        }
        try (var held = DatabaseProcessLock.acquire(target)) {
            assertThatThrownBy(() -> RecoveryCommand.execute(home, command)).isInstanceOf(ProcessLockConflictException.class);
        }
        assertThatThrownBy(() -> RecoveryCommand.execute(home, new RecoveryHistory(Action.REPAIR_REGISTRY, target,
                null, UUID.randomUUID(), null, null))).isInstanceOf(IOException.class);
        var result = RecoveryCommand.execute(home, command);
        assertThat(record().history()).startsWith(history.getFirst()).hasSize(2);
        assertThat(result.recovery().sourceOperationId()).isEqualTo(failureId);
        assertThat(RecoveryCommand.execute(home, command)).isEqualTo(result);
        assertThat(game.players(false)).containsExactly(person);
        assertThat(Files.readAllBytes(target)).isEqualTo(db);
        assertThat(Files.getLastModifiedTime(target)).isEqualTo(mtime);
    }

    @Test void malformedAndUnimplementedRecoveryArgumentsNeverFallThroughToWebStartup() throws Exception {
        String db = "--hanaawase.database-path=" + target;
        String retry = "--hanaawase.recovery-action=retry-initialization";
        String id = "--hanaawase.recovery-operation-id=" + failureId;
        for (var args : List.of(new String[]{id, db}, new String[]{retry, db}, new String[]{retry, db, id, db},
                new String[]{retry, db, id, "--hanaawase.create-database=true"},
                new String[]{"--hanaawase.recovery-action=retry-migration", db, id})) {
            assertThat(RecoveryCommand.requested(args)).isTrue();
            var message = new ByteArrayOutputStream();
            assertThat(RecoveryCommand.run(args, new PrintStream(message), new PrintStream(message))).isEqualTo(2);
            assertThat(message.toString()).contains("復旧引数");
        }
        assertThat(RecoveryCommand.requested(new String[]{db})).isFalse();
        assertThat(registry).doesNotExist();
    }

    @Test void repairOfCorruptRegistryCanBeReplayedWithTheOriginalCorruptEvidence() throws Exception {
        SqliteDatabase.initialize(target, Path.of("."));
        try (var lifecycle = new ApplicationLifecycle(home, target.toString())) {
            lifecycle.prepareInternalUsage();
            assertThat(lifecycle.internalUsageStatus().state()).isEqualTo(DatabaseUsagePreparation.State.READY);
        }
        var original = record();
        Path evidence = Files.createDirectory(root.resolve("evidence"));
        Files.writeString(registry, "{");
        Files.copy(registry, evidence.resolve("database-state.json"));
        var command = new RecoveryHistory(Action.REPAIR_REGISTRY, target, null, null, null, evidence);
        var result = RecoveryCommand.execute(home, command);
        byte[] repaired = Files.readAllBytes(registry);
        assertThat(record().history()).startsWith(original.history().getFirst()).hasSize(2);
        assertThat(RecoveryCommand.execute(home, command)).isEqualTo(result);
        assertThat(Files.readAllBytes(registry)).isEqualTo(repaired);
        assertThat(Files.readString(evidence.resolve("database-state.json"))).isEqualTo("{");
    }

    @ParameterizedTest
    @ValueSource(strings = {"restored", "headers", "damaged", "version", "logical", "copymismatch", "report", "missing", "aliases"})
    void restoredRegistrationChecksOriginalEvidenceAndAllDatabaseContents(String condition) throws Exception {
        checkRegistration(condition, null);
    }

    // P2-C46. The acquisition is valid. Only its disposable restore copy is changed.
    @ParameterizedTest
    @ValueSource(strings = {"v0", "v2", "unknown", "missingTable", "extraTable", "column", "pk", "fk",
            "constraint", "missingCard", "duplicateCard", "points", "month", "image", "orphan",
            "membership", "score", "role", "duplicateContent"})
    void invalidVersionSchemaMasterOrHistoryCannotStartOrReplaceTheRecordedDatabase(String mutation) throws Exception {
        checkRegistration("invalidCopy", mutation);
    }

    private void checkRegistration(String condition, String mutation) throws Exception {
        Path backup = root.resolve("backup.db");
        SqliteDatabase.initialize(backup, Path.of("."));
        var game = new GameService(backup);
        for (String person : List.of("A", "B", "C")) game.registerPlayer(person);
        game.startGame(3, List.of(1L, 2L, 3L));
        // No saved hand may refer to the missing master entry in this fixture.
        if (!"missingCard".equals(mutation)) game.saveJson(Path.of("examples/round-1.json"), false);
        if (condition.equals("version") || condition.equals("logical")) {
            try (var connection = ExistingDatabaseConnections.open(backup, true); var sql = connection.createStatement()) {
                sql.execute(condition.equals("version") ? "PRAGMA user_version=2"
                        : "UPDATE round_results SET card_points=card_points+1 WHERE seat_no=1");
            }
        }
        if (condition.equals("damaged")) Files.writeString(backup, "not a database");
        Path restored = Files.copy(backup, root.resolve("copy.db"));
        if (mutation != null) {
            invalidateCopy(restored, mutation);
            assertThat(Files.mismatch(backup, restored)).isNotEqualTo(-1);
            assertStartupRefused(restored, false);
            assertStartupRefused(restored, true);
        }
        if (condition.equals("copymismatch")) new GameService(restored).registerPlayer("unrelated");
        Path evidence = Files.createDirectory(root.resolve("evidence"));
        Files.writeString(target, "corrupt original");
        byte[] original = Files.readAllBytes(target), saved = Files.readAllBytes(backup), copy = Files.readAllBytes(restored);
        failed(Action.REGISTER_EXISTING, null, "FAILED");
        byte[] before = Files.readAllBytes(registry);
        Files.copy(registry, evidence.resolve("database-state.json"));
        var json = new ObjectMapper();
        String hash = RecoveryFiles.digest(backup);
        String timestamp = OffsetDateTime.now().minusMinutes(1).toString();
        Files.write(Path.of(backup + ".info.json"), json.writeValueAsBytes(Map.of("sourceDb", target.toString(),
                "backupDb", backup.toString(), "userVersion", 1, "createdAt", timestamp, "method", ".backup",
                "validation", "SQLとアプリの読取り確認に合格", "sha256", hash)));
        Files.write(evidence.resolve("restore.json"), json.writeValueAsBytes(Map.of("sourceDb", target.toString(),
                "backupDb", backup.toString(), "restoredDb", restored.toString(), "restoredAt", timestamp, "sha256", hash)));
        if (!condition.equals("missing")) {
            List<String> report = List.of("invalid");
            if (!condition.equals("damaged") && !condition.equals("report")) {
                try (var connection = ExistingDatabaseConnections.open(backup, false)) {
                    report = BackupEvidence.checkReport(connection).stream()
                            .filter(section -> condition.equals("headers") || section.size() > 1)
                            .flatMap(List::stream).toList();
                }
            }
            Files.write(Path.of(backup + ".checks.txt"), report);
        }
        var command = new RecoveryHistory(Action.REGISTER_RESTORED,
                condition.equals("aliases") ? backup : restored, target, failureId, backup, evidence);
        if (condition.equals("restored") || condition.equals("headers")) {
            var result = RecoveryCommand.execute(home, command);
            assertThat(result.recovery().backup().sha256()).isEqualTo(hash);
            assertThat(record().currentDatabase()).isEqualTo(restored.toString());
            var ready = Files.readAllBytes(registry);
            assertThat(RecoveryCommand.execute(home, command)).isEqualTo(result);
            assertThat(Files.readAllBytes(registry)).isEqualTo(ready);
        } else if (mutation != null) {
            var verified = new LinkedHashMap<Path, DatabaseVerifier.Cause>();
            var hooks = new RecoveryCommand.Hooks() {
                @Override public RecoveryFiles.Verification verification() {
                    return (verifier, life, lock) -> {
                        var result = verifier.verify(life, lock);
                        verified.put(lock.database(), result.cause());
                        return result;
                    };
                }
            };
            assertThatThrownBy(() -> RecoveryCommand.execute(home, command, hooks))
                    .isInstanceOf(IOException.class).hasMessageStartingWith("DBの検証に失敗しました");
            var expectedCause = switch (mutation) {
                case "v0", "v2", "unknown" -> DatabaseVerifier.Cause.VERSION_MISMATCH;
                case "missingCard", "duplicateContent", "points", "month", "image" -> DatabaseVerifier.Cause.MASTER_MISMATCH;
                case "orphan", "membership" -> DatabaseVerifier.Cause.FOREIGN_KEY_VIOLATION;
                case "score", "role" -> DatabaseVerifier.Cause.LOGICAL_INCONSISTENCY;
                default -> DatabaseVerifier.Cause.SCHEMA_MISMATCH;
            };
            assertThat(verified).containsExactly(entry(backup, DatabaseVerifier.Cause.NONE), entry(restored, expectedCause));
            assertThat(Files.readAllBytes(registry)).isEqualTo(before);
            assertThat(Files.readAllBytes(evidence.resolve("database-state.json"))).isEqualTo(before);
        } else {
            assertThatThrownBy(() -> RecoveryCommand.execute(home, command)).isInstanceOf(IOException.class);
            assertThat(Files.readAllBytes(registry)).isEqualTo(before);
        }
        assertThat(Files.readAllBytes(target)).isEqualTo(original);
        assertThat(Files.readAllBytes(backup)).isEqualTo(saved);
        assertThat(Files.readAllBytes(restored)).isEqualTo(copy);
    }

    private void assertStartupRefused(Path file, boolean create) throws Exception {
        byte[] initial = Files.readAllBytes(file);
        var stamp = Files.getLastModifiedTime(file);
        var separateHome = Files.createDirectory(root.resolve("start-" + create));
        try (var life = new ApplicationLifecycle(separateHome, file.toString(), create, null)) {
            life.prepareInternalUsage();
            var guard = new ReadinessGuard(life, new UpdateCoordinator(java.time.Clock.systemUTC()));
            var view = StartupView.of(life, guard);
            assertThat(view.state()).isEqualTo("FAILED");
            assertThat(view.ready()).isFalse();
            assertThat(StartupView.of(life, guard)).isEqualTo(view);
            assertThatThrownBy(() -> guard.withUpdateDatabase(db -> fail("unexpected admission")))
                    .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        }
        assertThat(Files.readAllBytes(file)).isEqualTo(initial);
        assertThat(Files.getLastModifiedTime(file)).isEqualTo(stamp);
        assertThat(separateHome.resolve(".hanaawase/config/database-state.json")).doesNotExist();
        for (String suffix : List.of("-journal", "-wal", "-shm")) assertThat(Path.of(file + suffix)).doesNotExist();
    }

    private static void invalidateCopy(Path file, String mutation) throws Exception {
        switch (mutation) {
            case "v0" -> sql(file, "PRAGMA user_version=0");
            case "v2" -> sql(file, "PRAGMA user_version=2");
            case "unknown" -> sql(file, "PRAGMA user_version=99");
            case "missingTable" -> sql(file, "DROP TABLE captured_cards");
            case "extraTable" -> sql(file, "CREATE TABLE extra(value TEXT)");
            case "column" -> sql(file, "ALTER TABLE players RENAME COLUMN created_at TO unexpected");
            case "pk" -> definition(file, "players", ddl -> ddl.replace("player_id INTEGER PRIMARY KEY", "player_id INTEGER"));
            case "fk" -> definition(file, "rounds", ddl -> ddl.replace(
                    ",\n    FOREIGN KEY (game_id) REFERENCES games (game_id) ON UPDATE RESTRICT ON DELETE RESTRICT", ""));
            case "constraint" -> definition(file, "players", ddl -> ddl.replace("is_active IN (0, 1)", "is_active IN (0, 1, 2)"));
            case "missingCard" -> sql(file, "DELETE FROM cards WHERE card_id=48");
            // The real PK forbids duplicate IDs. Rebuild only the malformed fixture with 48 rows and ID 3 twice.
            case "duplicateCard" -> sql(file, "CREATE TABLE bad AS SELECT * FROM cards",
                    "UPDATE bad SET card_id=3 WHERE card_id=4", "DROP TABLE cards", "ALTER TABLE bad RENAME TO cards");
            case "duplicateContent" -> sql(file, "UPDATE cards SET name=(SELECT name FROM cards WHERE card_id=3),"
                    + "image_path=(SELECT image_path FROM cards WHERE card_id=3) WHERE card_id=4");
            case "points" -> sql(file, "PRAGMA ignore_check_constraints=ON", "UPDATE cards SET points=19 WHERE card_id=1");
            case "month" -> sql(file, "UPDATE cards SET month=2 WHERE card_id=1");
            case "image" -> sql(file, "UPDATE cards SET image_path='wrong.png' WHERE card_id=1");
            case "orphan" -> sql(file, "INSERT INTO rounds VALUES(99,1)");
            case "membership" -> sql(file, "UPDATE game_players SET seat_no=2 WHERE player_id=1");
            case "score" -> sql(file, "UPDATE round_results SET round_score=round_score+1 WHERE seat_no=1");
            case "role" -> sql(file, "UPDATE round_yaku_results SET yaku_name='wrong' WHERE yaku_code='AKATAN'");
            default -> throw new IllegalArgumentException(mutation);
        }
    }

    @ParameterizedTest @ValueSource(strings = {"before", "after", "close"})
    void recoveryChildRetainsLocksUntilTerminationAndDoesNotEnableNormalStartup(String location) throws Exception {
        SqliteDatabase.initialize(target, Path.of("."));
        failed(Action.REGISTER_EXISTING, null, "SUCCESS_RECORD");
        byte[] db = Files.readAllBytes(target), original = Files.readAllBytes(registry);
        Path temp = Files.createDirectory(root.resolve("child-tmp"));
        var command = List.of(Path.of(System.getProperty("java.home"), "bin/java.exe").toString(),
                "-Duser.home=" + home, "-Djava.io.tmpdir=" + temp, "-Dorg.sqlite.tmpdir=" + temp,
                "-cp", System.getProperty("java.class.path"), RecoveryWorker.class.getName(),
                target.toString(), failureId.toString(), location);
        try (var child = new DatabaseUsageInterruptionTest.Child(
                new ProcessBuilder(command).redirectError(root.resolve("child-errors.log").toFile()).start(), root.resolve("child.log"))) {
            assertThat(child.await("STOP|")).isEqualTo("STOP|" + location);
            assertThatThrownBy(() -> LifecycleProcessLock.acquire(home)).isInstanceOf(ProcessLockConflictException.class);
            assertThatThrownBy(() -> DatabaseProcessLock.acquire(target)).isInstanceOf(ProcessLockConflictException.class);
            child.kill();
        }
        if (!location.equals("after")) assertThat(Files.readAllBytes(registry)).isEqualTo(original);
        try (var restart = new ApplicationLifecycle(home, target.toString())) {
            restart.prepareInternalUsage();
            assertThat(restart.internalUsageStatus().state()).isEqualTo(DatabaseUsagePreparation.State.FAILED);
            assertThatThrownBy(() -> restart.withPreparedDatabase(p -> null)).isInstanceOf(IllegalStateException.class);
        }
        var repaired = RecoveryCommand.execute(home, request(Action.REPAIR_REGISTRY));
        assertThat(record().history()).hasSize(2);
        assertThat(record().operationId()).isEqualTo(repaired.operationId());
        assertThat(Files.readAllBytes(target)).isEqualTo(db);
    }

    public static final class RecoveryWorker {
        public static void main(String[] args) throws Exception {
            String boundary = args[2];
            var request = new RecoveryHistory(Action.REPAIR_REGISTRY, Path.of(args[0]), null, UUID.fromString(args[1]), null, null);
            try {
                RecoveryCommand.execute(Path.of(System.getProperty("user.home")), request, new RecoveryCommand.Hooks() {
                    @Override public DatabaseUsageRegistry registry(LifecycleProcessLock lock) throws IOException {
                        return new DatabaseUsageRegistry(lock, new DatabaseUsageRegistry.IO() {
                            @Override public void move(Path source, Path target) throws IOException {
                                boolean registry = target.getFileName().toString().equals("database-state.json");
                                if (registry && boundary.equals("before")) stop(boundary);
                                DatabaseUsageRegistry.IO.super.move(source, target);
                                if (registry && boundary.equals("after")) stop(boundary);
                            }
                        });
                    }
                    @Override public RecoveryFiles.Verification verification() {
                        if (!boundary.equals("close")) return RecoveryCommand.Hooks.super.verification();
                        return (verifier, life, lock) -> new DatabaseVerifier.Result(DatabaseVerifier.Verdict.UNVERIFIABLE,
                                DatabaseVerifier.Cause.CONNECTION_CLEANUP_UNCONFIRMED, null, new IOException("injected close observation"));
                    }
                });
                throw new AssertionError("Expected recovery interruption");
            } catch (IOException failure) {
                if (!boundary.equals("close")) throw failure;
                stop(boundary); // Close uncertainty must retain locks even though the call has returned.
            }
        }
        private static void stop(String boundary) throws IOException {
            System.out.println("STOP|" + boundary);
            System.out.flush();
            System.in.read();
        }
    }
}
