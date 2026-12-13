package jp.hanaawase.web.lifecycle;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import jp.hanaawase.lifecycle.DatabaseProcessLock;
import jp.hanaawase.lifecycle.LifecycleProcessLock;
import jp.hanaawase.persistence.DatabaseVerifier;
import jp.hanaawase.persistence.ExistingDatabaseConnections;
import jp.hanaawase.persistence.GameService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import static jp.hanaawase.web.lifecycle.DatabaseUsageRecord.*;
import static jp.hanaawase.web.lifecycle.PackagedApplication.*;
import static org.assertj.core.api.Assertions.assertThat;

@EnabledOnOs(OS.WINDOWS)
class WindowsDistributionIT {
    @Test void previousJarDataSurvivesUpdateAndBothOsLocksAreReleased() throws Exception {
        String previousJar = System.getProperty("hanaawase.previousJar");
        assertThat(previousJar).as("absolute path of the separately built STEP05-5 JAR").isNotBlank();
        var previousWork = work("previous");
        var latestWork = work("update");
        var home = home(previousWork, "home");
        var old = stage(previousWork, Path.of(previousJar).toAbsolutePath());
        var latest = stage(latestWork, JAR);
        var db = database(home);
        try (var previous = new PackagedApplication("previous-first-start", previousWork, home, old, 0)) {
            previous.await("READY");
        }
        assertThat(db).isRegularFile();
        assertThat(registry(home)).isRegularFile();
        for (String person : List.of("A", "B", "C")) {
            assertThat(cli("old-player-" + person, previousWork, home, old, db, "player-add", person).exit()).isZero();
        }
        assertThat(cli("old-game", previousWork, home, old, db, "game-start", "1", "2", "3", "3").exit()).isZero();
        assertThat(cli("old-round", previousWork, home, old, db, "round-save",
                ROOT.resolve("examples/round-1.json").toString()).exit()).isZero();
        assertThat(cli("old-substitute", previousWork, home, old, db, "player-add", "D").exit()).isZero();
        assertThat(cli("old-history", previousWork, home, old, db, "substitute", "1", "1", "4").exit()).isZero();
        var before = read(home);
        var saved = Files.readAllBytes(db);
        var modified = Files.getLastModifiedTime(db);
        var backup = Files.copy(db, previousWork.resolve("backup.db"));

        try (var web = new PackagedApplication("updated-start", latestWork, home, latest, 0)) {
            web.await("READY");
            try (var duplicate = new PackagedApplication("updated-duplicate", latestWork, home, latest, 0)) {
                assertThat(duplicate.await("FAILED")).contains("管理記録用ロックを取得できません");
            }
            var blocked = cli("updated-cli-blocked", latestWork, home, latest, db, "player-add", "blocked");
            assertThat(blocked.exit()).isEqualTo(1);
            assertThat(cli("updated-cli-read", latestWork, home, latest, db, "round", "1", "1").exit()).isZero();
            var result = web.get("/games/1/rounds/1");
            assertThat(result.statusCode()).isEqualTo(200);
            assertThat(result.body()).contains("保存済み", "第2回戦", "担当者未確認")
                    .containsSubsequence("data-seat=\"A\"", ">A<", "登録番号 1", ">+140点<", "1・2・3・4",
                            "data-seat=\"B\"", ">B<", "登録番号 2", ">-135点<", "17・18・19・20",
                            "data-seat=\"C\"", ">C<", "登録番号 3", ">-5点<", "45・46・47・48");
            var refused = recovery("repair-conflict", latestWork, home, latest, db, "repair-registry");
            assertThat(refused.exit()).isEqualTo(3);
        }
        try (var life = LifecycleProcessLock.acquire(home); var lock = DatabaseProcessLock.acquire(db)) {
            var result = DatabaseResources.load().verifier().verify(life, lock);
            assertThat(result.verdict()).isEqualTo(DatabaseVerifier.Verdict.VALID);
            try (var proof = result.database()) { proof.check(); }
        }
        assertThat(Files.getLastModifiedTime(db)).isEqualTo(modified);
        assertThat(Files.readAllBytes(db)).isEqualTo(saved);
        assertThat(Files.readAllBytes(backup)).isEqualTo(saved);
        assertThat(read(home).history()).startsWith(before.history().toArray(Event[]::new));
        assertThat(read(home).currentDatabase()).isEqualTo(before.currentDatabase());
        var resume = cli("updated-resume", latestWork, home, latest, db, "resume", "1");
        assertThat(resume.exit()).isZero();
        var game = new ObjectMapper().readTree(resume.output()).path("game");
        assertThat(game.path("confirmedRoundCount").asInt()).isEqualTo(1);
        assertThat(game.path("nextRoundNo").asInt()).isEqualTo(2);

        var otherHome = home(latestWork, "other-home");
        try (var independent = new PackagedApplication("separate-first-start", latestWork, otherHome, latest, 0)) {
            independent.await("READY");
            assertThat(cli("separate-players", latestWork, otherHome, latest, database(otherHome), "players")
                    .output()).contains("[ ]");
        }
        Files.move(db, db.resolveSibling("preserved.db"));
        try (var missing = new PackagedApplication("previously-used-missing", latestWork, home, latest, 0)) {
            assertThat(missing.await("FAILED")).contains("以前使用した保存データが見つかりません");
            assertThat(db).doesNotExist();
        }
        assertThat(Files.readAllBytes(db.resolveSibling("preserved.db"))).isEqualTo(saved);
    }

    @Test void shippedRetryAndRepairRunWithoutWebAndPreserveHistory() throws Exception {
        var work = work("recovery");
        var jar = stage(work, JAR);
        var home = home(work, "retry-home");
        var db = work.resolve("retry.db");
        UUID id = UUID.randomUUID();
        var temporary = Files.createFile(work.resolve(".retry.db." + id + ".initializing.db"));
        var event = failure(home, db, id, temporary, Action.INITIALIZE, "INITIALIZATION;publication=NOT_PUBLISHED;connectionsClosed=true");
        String failedId = "--hanaawase.recovery-operation-id=" + id;
        try (var lock = DatabaseProcessLock.acquire(db)) {
            assertThat(lock.database()).isEqualTo(db);
            assertThat(recovery("retry-db-lock", work, home, jar, db, "retry-initialization", failedId).exit()).isEqualTo(3);
        }
        assertThat(recovery("retry-wrong-id", work, home, jar, db, "retry-initialization",
                "--hanaawase.recovery-operation-id=" + UUID.randomUUID()).exit()).isEqualTo(1);
        assertThat(db).doesNotExist();
        assertThat(recovery("retry-success", work, home, jar, db, "retry-initialization", failedId).exit()).isZero();
        assertThat(read(home).history()).startsWith(event).hasSize(3);
        var archive = Path.of(read(home).history().getLast().recovery().evidence().getFirst());
        assertThat(archive.resolve("original")).isEmptyFile();
        assertThat(temporary).doesNotExist();
        var bytes = Files.readAllBytes(registry(home));
        assertThat(recovery("retry-replay", work, home, jar, db, "retry-initialization", failedId).exit()).isZero();
        assertThat(Files.readAllBytes(registry(home))).isEqualTo(bytes);
        try (var web = new PackagedApplication("retry-ready", work, home, jar, 0, "--hanaawase.database-path=" + db)) {
            web.await("READY");
        }

        var repairHome = home(work, "registry-home");
        UUID repairId = UUID.randomUUID();
        var failed = failure(repairHome, db, repairId, null, Action.REGISTER_EXISTING, "FAILED");
        var original = Files.readAllBytes(db);
        assertThat(recovery("repair-success", work, repairHome, jar, db, "repair-registry",
                "--hanaawase.recovery-operation-id=" + repairId).exit()).isZero();
        assertThat(read(repairHome).history()).startsWith(failed).hasSize(2);
        assertThat(Files.readAllBytes(db)).isEqualTo(original);
        try (var web = new PackagedApplication("repair-ready", work, repairHome, jar, 0, "--hanaawase.database-path=" + db)) {
            web.await("READY");
        }
    }

    @Test void shippedRepairRegistersAValidatedBackupCopyWithoutOverwritingSources() throws Exception {
        var work = work("restore");
        var home = home(work, "home");
        var jar = stage(work, JAR);
        var source = Files.writeString(work.resolve("original.db"), "damaged original");
        var backup = work.resolve("backup.db");
        assertThat(cli("restore-fixture", work, home, jar, backup, "init", ROOT.toString()).exit()).isZero();
        assertThat(cli("restore-player", work, home, jar, backup, "player-add", "restore fixture").exit()).isZero();
        var fixture = new GameService(backup);
        fixture.registerPlayer("B");
        fixture.registerPlayer("C");
        fixture.startGame(6, List.of(1L, 2L, 3L));
        fixture.saveJson(ROOT.resolve("examples/round-1.json"), false);
        var restored = Files.copy(backup, work.resolve("restored.db"));
        var evidence = Files.createDirectory(work.resolve("evidence"));
        UUID id = UUID.randomUUID();
        var original = failure(home, source, id, null, Action.REGISTER_EXISTING, "FAILED");
        Files.copy(registry(home), evidence.resolve("database-state.json"));
        String hash = RecoveryFiles.digest(backup);
        String time = OffsetDateTime.now().minusMinutes(1).toString();
        var json = new ObjectMapper();
        json.writeValue(Path.of(backup + ".info.json").toFile(), Map.of("sourceDb", source.toString(), "backupDb", backup.toString(),
                "userVersion", 1, "createdAt", time, "method", ".backup",
                "validation", "SQLとアプリの読取り確認に合格", "sha256", hash));
        json.writeValue(evidence.resolve("restore.json").toFile(), Map.of("sourceDb", source.toString(), "backupDb", backup.toString(),
                "restoredDb", restored.toString(), "restoredAt", time, "sha256", hash));
        try (var connection = ExistingDatabaseConnections.open(backup, false)) {
            Files.write(Path.of(backup + ".checks.txt"), BackupEvidence.checkReport(connection).stream().flatMap(List::stream).toList());
        }
        assertThat(recovery("restore-success", work, home, jar, restored, "repair-registry",
                "--hanaawase.recovery-operation-id=" + id, "--hanaawase.recovery-source-path=" + source,
                "--hanaawase.recovery-backup-path=" + backup, "--hanaawase.recovery-evidence-path=" + evidence).exit()).isZero();
        assertThat(read(home).history()).startsWith(original).hasSize(2);
        assertThat(Files.readString(source)).isEqualTo("damaged original");
        assertThat(RecoveryFiles.digest(backup)).isEqualTo(hash);
        assertThat(RecoveryFiles.digest(restored)).isEqualTo(hash);
        try (var web = new PackagedApplication("restore-ready", work, home, jar, 0, "--hanaawase.database-path=" + restored)) {
            web.await("READY");
            var round = web.get("/games/1/rounds/1");
            assertThat(round.statusCode()).isEqualTo(200);
            assertThat(round.body()).contains("restore fixture", "第1回戦／6", "+140点", "-135点", "-5点", "第2回戦");
        }
        assertThat(RecoveryFiles.digest(backup)).isEqualTo(hash);
        assertThat(RecoveryFiles.digest(restored)).isEqualTo(hash);
        assertThat(cli("restore-preserved-player", work, home, jar, restored, "players").output()).contains("restore fixture");
    }

    private static Result recovery(String name, Path work, Path home, Path jar, Path db, String action, String... args) throws Exception {
        var options = new java.util.ArrayList<>(List.of("--hanaawase.recovery-action=" + action, "--hanaawase.database-path=" + db));
        options.addAll(List.of(args));
        var result = jar(name, work, home, jar, options.toArray(String[]::new));
        assertThat(result.output()).doesNotContain("Tomcat", "Spring Boot");
        return result;
    }

    private static Event failure(Path home, Path db, UUID id, Path temporary, Action action, String phase) throws Exception {
        var event = new Event(id, action, db.toString(), temporary == null ? null : temporary.toString(),
                phase, "test fixture failure", Instant.now(), null);
        Files.createDirectories(registry(home).getParent());
        Files.write(registry(home), RegistryCodec.encode(new DatabaseUsageRecord(1, 1, State.FAILED, null, List.of(), id, List.of(event))));
        return event;
    }

    private static DatabaseUsageRecord read(Path home) throws Exception { return RegistryCodec.decode(Files.readAllBytes(registry(home))); }
}
