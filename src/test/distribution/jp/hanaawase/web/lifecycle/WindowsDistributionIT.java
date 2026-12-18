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
import jp.hanaawase.io.RoundJsonReader;
import jp.hanaawase.scoring.ScoreModels.PlayerCards;
import jp.hanaawase.scoring.ScoreModels.RoundInput;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import static jp.hanaawase.web.lifecycle.DatabaseUsageRecord.*;
import static jp.hanaawase.web.lifecycle.PackagedApplication.*;
import static org.assertj.core.api.Assertions.assertThat;

@EnabledOnOs(OS.WINDOWS)
class WindowsDistributionIT {
    @Test void previousSixRoundGameKeepsBackupHistoryScoresAndNextDealer() throws Exception {
        var oldWork = work("old-six");
        var newWork = work("update-six");
        var home = home(oldWork, "home");
        var db = database(home);
        var old = stage(oldWork, Path.of(System.getProperty("hanaawase.previousJar")).toAbsolutePath());
        try (var web = new PackagedApplication("old-six-first", oldWork, home, old, 0)) {
            web.await("READY");
        }
        for (String name : List.of("A", "B", "C")) {
            assertThat(cli("old-six-" + name, oldWork, home, old, db, "player-add", name).exit()).isZero();
        }
        assertThat(cli("old-six-game", oldWork, home, old, db, "game-start", "1", "2", "3", "6").exit()).isZero();
        assertThat(cli("old-six-round", oldWork, home, old, db, "round-save",
                ROOT.resolve("examples/round-1.json").toString()).exit()).isZero();
        var previous = read(home);
        var saved = Files.readAllBytes(db);
        var timestamp = Files.getLastModifiedTime(db);
        var backup = Files.copy(db, oldWork.resolve("old-six.db"));
        var latest = stage(newWork, JAR);
        try (var web = new PackagedApplication("new-six", newWork, home, latest, 0)) {
            web.await("READY");
            assertThat(web.get("/games").body()).contains("1／6回戦確定", "第2回戦", "親 B");
            assertThat(web.get("/games/1/history").body()).contains("+140点", "-135点", "-5点");
            assertThat(web.get("/players/1/stats").body()).contains("140.0点／回戦", "赤短", "藤島", "表菅原");
        }
        var resume = cli("new-six-resume", newWork, home, latest, db, "resume", "1");
        assertThat(resume.exit()).isZero();
        var game = new ObjectMapper().readTree(resume.output()).path("game");
        assertThat(game.path("totalRounds").asInt()).isEqualTo(6);
        assertThat(game.path("nextRoundNo").asInt()).isEqualTo(2);
        assertThat(game.path("nextDealer").path("seatNo").asInt()).isEqualTo(2);
        assertThat(read(home).history()).startsWith(previous.history().toArray(Event[]::new));
        assertThat(read(home).currentDatabase()).isEqualTo(previous.currentDatabase());
        assertThat(Files.getLastModifiedTime(db)).isEqualTo(timestamp);
        assertThat(Files.readAllBytes(db)).isEqualTo(saved);
        assertThat(Files.readAllBytes(backup)).isEqualTo(saved);
    }

    @Test void identicalNamesAndIdsStayIndependentAcrossTwoHomes() throws Exception {
        var work = work("independent");
        var jar = stage(work, JAR);
        var first = home(work, "one");
        var second = home(work, "two");
        for (var home : List.of(first, second)) {
            try (var web = new PackagedApplication("independent-" + home.getFileName(), work, home, jar, 0)) {
                web.await("READY");
            }
            assertThat(read(home).currentDatabase()).isEqualTo(database(home).toString());
            var service = new GameService(database(home));
            for (String name : List.of("A", "B", "C")) service.registerPlayer(name);
            service.startGame(3, List.of(1L, 2L, 3L));
        }
        var a = new GameService(database(first));
        var b = new GameService(database(second));
        var q = RoundJsonReader.read(ROOT.resolve("examples/round-1.json"));
        for (int n = 1; n <= 3; n++) a.saveRound(new RoundInput(1, n, q.capturedCards()), false);
        var all = List.of(new PlayerCards(1, java.util.stream.IntStream.rangeClosed(1, 48).boxed().toList()),
                new PlayerCards(2, List.of()), new PlayerCards(3, List.of()));
        var independent = b.saveRound(new RoundInput(1, 1, all), false);
        var people = b.players(false);
        var stats = b.personalStats(1);
        assertThat(stats.averageScore()).isEqualTo(1116.0);
        var bytes = Files.readAllBytes(database(second));
        var state = Files.readAllBytes(registry(second));
        for (int phase = 0; phase < 4; phase++) {
            if (phase == 1) {
                assertThat(a.inProgressGameIds(1)).isEmpty();
                a.renamePlayer(1, "改名後");
            }
            if (phase == 2) a.saveRound(new RoundInput(1, 2, all), true);
            if (phase == 3) a.deleteRound(1, 2, true);
            assertThat(a.personalStats(1).totalScore()).isEqualTo(List.of(420L, 420L, 1396L, 280L).get(phase));
            assertThat(a.personalStats(1).player().name()).isEqualTo(phase == 0 ? "A" : "改名後");
            assertThat(a.round(1, 1).dealer().nameAtGame()).isEqualTo("A");
            assertThat(b.summary(1, null)).isEqualTo(independent);
            assertThat(b.players(false)).isEqualTo(people);
            assertThat(b.personalStats(1)).isEqualTo(stats);
            assertThat(Files.readAllBytes(database(second))).isEqualTo(bytes);
            assertThat(Files.readAllBytes(registry(second))).isEqualTo(state);
        }
        assertThat(a.inProgressGameIds(1)).containsExactly(1L);
        assertThat(a.game(1).nextRoundNo()).isEqualTo(2);
    }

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
