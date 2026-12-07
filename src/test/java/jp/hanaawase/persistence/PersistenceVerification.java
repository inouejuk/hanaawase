package jp.hanaawase.persistence;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import jp.hanaawase.Main;
import jp.hanaawase.rules.DealerRotation;
import jp.hanaawase.io.RoundJsonReader;
import jp.hanaawase.persistence.GameModels.*;
import jp.hanaawase.scoring.RoundCalculator;
import jp.hanaawase.scoring.ScoreModels.*;

/** Real JDBC/SQLite and strict JSON integration; writes only a new DB under build. */
public final class PersistenceVerification {
    private final Path root;
    private final Path workspace;
    private final Path database;
    private final SqliteDatabase raw;
    private final GameService service;
    private final long a;
    private final long b;
    private final long c;
    private int count;

    private PersistenceVerification(Path root, Path workspace) throws Exception {
        this.root = root;
        this.workspace = Files.createTempDirectory(workspace, "step5-");
        database = this.workspace.resolve("verification.db");
        raw = SqliteDatabase.initialize(database, root);
        service = new GameService(database);
        a = service.registerPlayer(" テスト太郎 ").playerId();
        b = service.registerPlayer("同名").playerId();
        c = service.registerPlayer("同名").playerId();
    }

    public static void main(String[] args) throws Exception {
        var test = new PersistenceVerification(Path.of(args[0]), Path.of(args[1]));
        test.section("schema and player management", test::schemaAndPlayers);
        test.section("all 4 normal / 12 invalid JSON fixtures", test::jsonFixtures);
        test.section("strict JSON types and syntax", test::jsonBoundaries);
        test.section("round persistence, names, substitutes, personal statistics", test::roundAndStatistics);
        test.section("player changes protected by all in-progress memberships", test::playerChangeProtection);
        test.section("ties and range summaries", test::tiesAndRanges);
        test.section("isolated personal averages and applied/established role history", test::isolatedStatistics);
        test.section("3/6/9/12 rounds, reopen, edit, delete, refill", test::lifecycle);
        test.section("fixed dealer rotation and actual round assignments", test::dealerRotation);
        test.section("transaction rollback and concurrent duplicate registration", test::rollbackAndConcurrency);
        test.section("saved corruption detection", test::corruption);
        test.section("console entry point across separate processes", test::console);
        test.check("integrity and foreign keys", () -> {
            equal(test.scalarText("PRAGMA integrity_check"), "ok", "SQLite integrity");
            equal(test.scalar("SELECT COUNT(*) FROM pragma_foreign_key_check"), 0L, "foreign keys");
        });
        System.out.printf("STEP 5 PASS: %d integration cases; database=%s%n", test.count, test.database);
    }

    private List<Long> players() { return List.of(a, b, c); }

    private void schemaAndPlayers() throws Exception {
        check("8 tables, version, foreign keys", () -> {
            equal(scalar("PRAGMA user_version"), 1L, "schema version");
            equal(scalar("SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'"), 8L, "table count");
            equal(scalar("PRAGMA foreign_keys"), 1L, "FK enabled on connections");
            equal(scalar("SELECT COUNT(*) FROM cards"), 48L, "master preserved");
            equal(scalar("SELECT SUM(points) FROM cards"), 264L, "master points");
        });
        check("initialization never overwrites", () -> {
            byte[] before = Files.readAllBytes(database);
            rejects(IOException.class, () -> SqliteDatabase.initialize(database, root));
            if (!java.util.Arrays.equals(before, Files.readAllBytes(database))) throw new AssertionError("Existing DB changed");
        });
        check("unknown DB path does not create a file", () -> {
            Path missing = workspace.resolve("unknown.db");
            rejects(IllegalArgumentException.class, () -> new GameService(missing));
            equal(Files.exists(missing), false, "no accidental DB creation");
        });
        check("same names allowed, whitespace stripped", () -> {
            equal(service.players(false).getFirst().name(), "テスト太郎", "trimmed name");
            equal(service.players(false).stream().filter(p -> p.name().equals("同名")).count(), 2L, "same names distinct IDs");
        });
        for (String invalid : List.of("", "   ", "a".repeat(256))) {
            check("invalid name length=" + invalid.length(), () -> rejects(IllegalArgumentException.class, () -> service.registerPlayer(invalid)));
        }
        check("invalid creation leaves no games/memberships", () -> {
            rejects(IllegalArgumentException.class, () -> service.startGame(List.of(a, a, c)));
            rejects(IllegalArgumentException.class, () -> service.startGame(4, players()));
            rejects(IllegalArgumentException.class, () -> service.startGame(List.of(a, b, 999999L)));
            equal(scalar("SELECT COUNT(*) FROM games"), 0L, "no games");
            equal(scalar("SELECT COUNT(*) FROM game_players"), 0L, "no memberships");
        });
        check("inactive players are excluded and history retained", () -> {
            Player inactive = service.registerPlayer("無効");
            service.deactivatePlayer(inactive.playerId());
            rejects(IllegalArgumentException.class, () -> service.startGame(List.of(a, b, inactive.playerId())));
            equal(service.players(true).stream().anyMatch(p -> p.playerId() == inactive.playerId()), false, "candidate excluded");
            equal(service.personalStats(inactive.playerId()).player().active(), false, "still exists");
        });
    }

    private void jsonFixtures() throws Exception {
        var mapper = new ObjectMapper();
        JsonNode manifest = mapper.readTree(root.resolve("samples/manifest.json").toFile());
        for (JsonNode fixture : manifest.get("validRounds")) {
            check("normal JSON " + fixture.get("id").asText(), () -> {
                Game game = service.startGame(players());
                RoundInput input = mapped(RoundJsonReader.read(root.resolve("samples").resolve(fixture.get("input").asText())), game.gameId(), 1);
                Summary saved = service.saveRound(input, false);
                JsonNode expected = mapper.readTree(root.resolve("samples").resolve(fixture.get("expected").asText()).toFile());
                RoundView view = saved.rounds().getFirst();
                for (int seat = 0; seat < 3; seat++) {
                    var row = view.results().get(seat);
                    JsonNode wanted = expected.get("results").get(seat);
                    equal(row.score().cardPoints(), wanted.get("cardPoints").asInt(), "stored card points");
                    equal(row.score().yakuPoints(), wanted.get("yakuPoints").asInt(), "stored role points");
                    equal(row.score().roundScore(), wanted.get("roundScore").asInt(), "stored score");
                    var roles = new ArrayList<String>();
                    wanted.get("establishedYaku").forEach(role -> roles.add(role.asText()));
                    equal(row.roles().stream().map(RoleDetail::code).sorted().toList(), roles.stream().sorted().toList(), "all established roles saved");
                }
                equal(new GameService(database).summary(game.gameId(), null), saved, "new service reads identical records");
            });
        }
        Game game = service.startGame(players());
        Summary before = service.summary(game.gameId(), null);
        for (JsonNode fixture : manifest.get("invalidRounds")) {
            check("invalid JSON " + fixture.get("id").asText(), () -> {
                rejectsInput(() -> {
                    var input = RoundJsonReader.read(root.resolve("samples").resolve(fixture.get("input").asText()));
                    service.saveRound(mapped(input, game.gameId(), input.roundNo()), false);
                });
                equal(service.summary(game.gameId(), null), before, "invalid input makes no changes");
            });
        }
    }

    private void jsonBoundaries() throws Exception {
        String valid = Files.readString(root.resolve("samples/rounds/baseline.json"));
        List<String> invalid = List.of(
                valid.replace("\"gameId\": 100", "\"gameId\": \"100\""),
                valid.replace("\"gameId\": 100", "\"gameId\": 1.0"),
                valid.replace("\"gameId\": 100", "\"gameId\": 9223372036854775808"),
                valid.replace("\"roundNo\": 1", "\"roundNo\": true"),
                valid.replace("\"roundNo\": 1", "\"roundNo\": null"),
                valid.replace("\"roundNo\": 1", "\"roundNo\": 2147483648"),
                valid.replace("\"playerId\": 17", "\"playerId\": \"17\""),
                valid.replace("\"playerId\": 17", "\"playerId\": 0"),
                valid.replaceFirst("\"playerId\": 17,", "\"playerId\": 17,\"playerId\":17,"),
                valid.replaceFirst("\"cardIds\": \\[", "\"cardIds\": null,\"ignored\": ["),
                valid.replaceFirst("\\[\\s*1,", "[1.0,"),
                valid.replaceFirst("\\[\\s*1,", "[null,"),
                valid + " {}", "[]", "null", "");
        int index = 0;
        for (String body : invalid) {
            Path file = workspace.resolve("invalid-json-" + index++ + ".json");
            Files.writeString(file, body);
            check("strict JSON " + file.getFileName(), () -> rejectsInput(() -> RoundJsonReader.read(file)));
        }
    }

    private void roundAndStatistics() throws Exception {
        Game game = service.startGame(players());
        long id = game.gameId();
        check("default 12 rounds, empty totals and unconfirmed ranks", () -> {
            equal(game.totalRounds(), 12, "default rounds");
            equal(game.nextRoundNo(), 1, "first input");
            equal(service.summary(id, null).standings(), List.of(new Standing(1, 0, null), new Standing(2, 0, null), new Standing(3, 0, null)), "empty ranks");
        });
        service.saveRound(baseline(id, 1), false);
        check("3 results and 48 cards saved, duplicate/skip rejected", () -> {
            equal(scalar("SELECT COUNT(*) FROM round_results WHERE game_id=" + id), 3L, "3 results");
            equal(scalar("SELECT COUNT(*) FROM captured_cards WHERE game_id=" + id), 48L, "48 cards");
            Summary before = service.summary(id, null);
            rejects(IllegalArgumentException.class, () -> service.saveRound(baseline(id, 1), false));
            rejects(IllegalArgumentException.class, () -> service.saveRound(baseline(id, 3), false));
            equal(service.summary(id, null), before, "no duplicate or skipped registration");
        });
        check("fixed names survive rename and new game gets new name", () -> {
            List<Long> dedicated = newPlayers("固定名");
            long completed = service.startGame(3, dedicated).gameId();
            complete(completed, dedicated);
            service.renamePlayer(dedicated.getFirst(), "改名");
            equal(service.round(completed, 1).results().getFirst().nameAtGame(), "固定名A", "old fixed name");
            equal(service.startGame(dedicated).participants().getFirst().nameAtGame(), "改名", "new fixed name");
        });
        Player sub = service.registerPlayer("代打");
        Player reserve = service.registerPlayer("未出場");
        check("substitution, return, registration-only participation", () -> {
            service.registerSubstitute(id, 2, sub.playerId());
            service.registerSubstitute(id, 2, sub.playerId());
            service.registerSubstitute(id, 2, b);
            service.registerSubstitute(id, 3, reserve.playerId());
            rejects(IllegalArgumentException.class, () -> service.registerSubstitute(id, 1, sub.playerId()));
            equal(service.game(id).participants().size(), 5, "duplicate registration does not multiply rows");
            var stats = service.personalStats(reserve.playerId());
            equal(stats.confirmedRoundCount(), 0L, "not a confirmed appearance");
            equal(stats.averageScore(), null, "average not calculated");
            equal(stats.participatedGames(), List.of(id), "registration retained in participation history");
        });
        var moved = new ArrayList<>(baseline(id, 2).capturedCards());
        var first = new ArrayList<>(moved.get(0).cardIds());
        first.remove(Integer.valueOf(3));
        var second = new ArrayList<>(moved.get(1).cardIds());
        second.add(3);
        moved.set(0, new PlayerCards(a, first));
        moved.set(1, new PlayerCards(sub.playerId(), second));
        var beforeA = service.personalStats(a);
        service.saveRound(new RoundInput(id, 2, moved), false);
        check("personal fractional average and no JOIN multiplication", () -> {
            var stats = service.personalStats(a);
            equal(stats.confirmedRoundCount(), beforeA.confirmedRoundCount() + 1, "one appearance despite several roles/cards");
            equal(stats.totalScore(), beforeA.totalScore() + 139, "new score");
            equal(stats.averageScore(), (double) stats.totalScore() / stats.confirmedRoundCount(), "fractional average preserved");
            equal(service.personalStats(sub.playerId()).averageScore(), -134.0, "only substitute's actual round");
            equal(service.summary(id, null).standings().getFirst().totalScore(), 279L, "same seat cumulative total");
            equal(service.summary(id, null).changes(), List.of(new SeatChange(2, 2, b, sub.playerId(), "代打")), "confirmed substitution history");
        });
        check("active-game participant cannot be deactivated and history remains", () -> {
            rejects(GameService.PlayerChangeBlockedException.class, () -> service.deactivatePlayer(sub.playerId()));
            equal(service.personalStats(sub.playerId()).confirmedRoundCount(), 1L, "history retained");
            equal(service.personalStats(sub.playerId()).player().active(), true, "rejected deactivation keeps active state");
        });
        check("range excludes later rounds and invalid ranges fail", () -> {
            equal(service.summary(id, 1).standings().stream().map(Standing::totalScore).toList(), List.of(140L, -135L, -5L), "through round 1");
            rejects(IllegalArgumentException.class, () -> service.summary(id, 0));
            rejects(IllegalArgumentException.class, () -> service.summary(id, 13));
            rejects(IllegalArgumentException.class, () -> service.summary(999999, null));
        });
    }

    private List<Long> newPlayers(String prefix) throws Exception {
        var ids = new ArrayList<Long>();
        for (String suffix : List.of("A", "B", "C")) ids.add(service.registerPlayer(prefix + suffix).playerId());
        return List.copyOf(ids);
    }

    private RoundInput assigned(long gameId, int number, List<Long> ids) throws IOException {
        var original = baseline(gameId, number).capturedCards();
        var cards = new ArrayList<PlayerCards>();
        for (int seat = 0; seat < 3; seat++) cards.add(new PlayerCards(ids.get(seat), original.get(seat).cardIds()));
        return new RoundInput(gameId, number, cards);
    }

    private void complete(long gameId, List<Long> ids) throws Exception {
        Integer next;
        while ((next = service.game(gameId).nextRoundNo()) != null) service.saveRound(assigned(gameId, next, ids), false);
    }

    private void blocked(GameService caller, long playerId, List<Long> gameIds) throws Exception {
        byte[] before = Files.readAllBytes(database);
        for (boolean rename : List.of(true, false)) {
            try {
                if (rename) caller.renamePlayer(playerId, "拒否される名前");
                else caller.deactivatePlayer(playerId);
                throw new AssertionError("Blocked player was changed");
            } catch (GameService.PlayerChangeBlockedException expected) {
                equal(expected.playerId(), playerId, "blocked player ID");
                equal(expected.gameIds(), gameIds, "all blocking game IDs");
                if (!expected.getMessage().contains(rename ? "名前を変更できません" : "削除できません")) {
                    throw new AssertionError("Missing actionable Japanese reason");
                }
            }
            equal(java.util.Arrays.equals(before, Files.readAllBytes(database)), true, "rejection leaves entire DB unchanged");
        }
    }

    private void playerChangeProtection() throws Exception {
        check("unassigned player can change; name and unknown-ID validation remain", () -> {
            long free = service.registerPlayer("自由").playerId();
            equal(service.inProgressGameIds(free), List.of(), "no memberships");
            equal(service.renamePlayer(free, " 新しい名 ").name(), "新しい名", "valid rename");
            for (String invalid : List.of("", " ", "x".repeat(256), "bad\0name")) {
                rejects(IllegalArgumentException.class, () -> service.renamePlayer(free, invalid));
            }
            equal(service.deactivatePlayer(free).active(), false, "free player deactivated");
            rejects(IllegalArgumentException.class, () -> service.renamePlayer(999999, "不明"));
            rejects(IllegalArgumentException.class, () -> service.deactivatePlayer(999999));
            rejects(IllegalArgumentException.class, () -> service.inProgressGameIds(999999));
        });
        List<Long> ids = newPlayers("所属保護");
        long first = service.startGame(3, ids).gameId();
        check("zero confirmed rounds already blocks rename and disable", () -> {
            equal(service.game(first).confirmedRoundCount(), 0, "before first round");
            blocked(service, ids.getFirst(), List.of(first));
        });
        check("recreated service sees persisted unfinished memberships", () ->
                blocked(new GameService(database), ids.getFirst(), List.of(first)));
        check("same name with another ID is independent", () -> {
            long sameName = service.registerPlayer("所属保護A").playerId();
            equal(service.renamePlayer(sameName, "別人").name(), "別人", "ID-based rename");
            equal(service.deactivatePlayer(sameName).active(), false, "ID-based disable");
            blocked(service, ids.getFirst(), List.of(first));
        });
        service.saveRound(assigned(first, 1, ids), false);
        check("current participant with saved results remains protected", () -> blocked(service, ids.getFirst(), List.of(first)));
        long substitute = service.registerPlayer("所属保護代打").playerId();
        service.registerSubstitute(first, 1, substitute);
        check("substitute with no appearances and replaced original are protected", () -> {
            equal(service.personalStats(substitute).confirmedRoundCount(), 0L, "membership without appearance");
            blocked(service, substitute, List.of(first));
            blocked(service, ids.getFirst(), List.of(first));
        });
        List<Long> substituted = List.of(substitute, ids.get(1), ids.get(2));
        check("protected players still support scores, reads, substitutes, return and new games", () -> {
            service.saveRound(assigned(first, 2, substituted), false);
            service.saveRound(assigned(first, 2, substituted), true);
            equal(service.round(first, 2).results().getFirst().playerId(), substitute, "substitute saved");
            service.registerSubstitute(first, 1, ids.getFirst());
            equal(service.summary(first, null).rounds().size(), 2, "history and totals readable");
            equal(service.personalStats(substitute).confirmedRoundCount(), 1L, "personal statistics readable");
        });
        long second = service.startGame(3, ids).gameId();
        check("all unfinished game IDs returned without current-screen filtering", () ->
                blocked(service, ids.getFirst(), List.of(first, second)));
        complete(first, ids);
        check("one completed game cannot release another unfinished membership", () -> {
            blocked(service, ids.getFirst(), List.of(second));
            equal(service.inProgressGameIds(substitute), List.of(), "completed-only substitute released");
            equal(service.renamePlayer(substitute, "終了後代打").name(), "終了後代打", "completed-only rename");
            equal(service.deactivatePlayer(substitute).active(), false, "completed-only disable");
            equal(service.round(first, 2).results().getFirst().nameAtGame(), "所属保護代打", "substitute snapshot retained");
            equal(service.personalStats(substitute).confirmedRoundCount(), 1L, "inactive history retained");
        });
        complete(second, ids);
        check("all memberships completed permits rename and disable", () -> {
            equal(service.inProgressGameIds(ids.getFirst()), List.of(), "latest completed statuses");
            equal(service.renamePlayer(ids.getFirst(), "全試合終了後").name(), "全試合終了後", "rename unlocked");
            equal(service.deactivatePlayer(ids.getFirst()).active(), false, "disable unlocked");
            equal(service.round(first, 1).results().getFirst().nameAtGame(), "所属保護A", "original snapshot intact");
        });
        Summary beforeReopen = service.summary(first, null);
        service.deleteRound(first, 1, true);
        check("deleting completed round reapplies restrictions, even to inactive members", () -> {
            equal(service.game(first).status(), "IN_PROGRESS", "reopened");
            equal(service.game(first).nextRoundNo(), 1, "missing first round");
            blocked(service, ids.getFirst(), List.of(first));
            blocked(service, substitute, List.of(first));
        });
        check("inactive existing members can refill and edit without reactivation", () -> {
            rejects(IllegalArgumentException.class, () -> service.registerSubstitute(first, 1, ids.getFirst()));
            rejects(IllegalArgumentException.class, () -> service.registerSubstitute(first, 1, substitute));
            rejects(IllegalArgumentException.class, () -> service.startGame(3, ids));
            service.saveRound(assigned(first, 1, ids), false);
            service.saveRound(assigned(first, 1, ids), true);
            equal(service.summary(first, null), beforeReopen, "refilled data and fixed names unchanged");
            equal(service.personalStats(ids.getFirst()).player().active(), false, "no automatic reactivation");
        });
        List<Long> legacy = newPlayers("旧版");
        long legacyGame = service.startGame(3, legacy).gameId();
        // Fixture for pre-existing legacy data only; application operations never bypass the guard.
        sql("UPDATE players SET is_active=0 WHERE player_id=" + legacy.getFirst());
        check("legacy inactive member with zero appearances can save and retain membership", () -> {
            blocked(new GameService(database), legacy.getFirst(), List.of(legacyGame));
            rejects(IllegalArgumentException.class, () -> service.registerSubstitute(legacyGame, 1, legacy.getFirst()));
            service.saveRound(assigned(legacyGame, 1, legacy), false);
            equal(service.game(legacyGame).participants().size(), 3, "no automatic membership addition");
            equal(service.personalStats(legacy.getFirst()).player().active(), false, "legacy remains inactive");
        });
        check("new inactive player cannot join as substitute", () -> {
            long inactive = service.registerPlayer("無効な新代打").playerId();
            service.deactivatePlayer(inactive);
            rejects(IllegalArgumentException.class, () -> service.registerSubstitute(legacyGame, 1, inactive));
            equal(service.inProgressGameIds(inactive), List.of(), "no membership added");
        });
        check("concurrent game start and disable serialize against the same DB", () -> {
            List<Long> race = newPlayers("並行所属");
            var gate = new CountDownLatch(1);
            try (var pool = Executors.newFixedThreadPool(2)) {
                var start = pool.submit(() -> {
                    gate.await();
                    try { new GameService(database).startGame(3, race); return true; }
                    catch (IllegalArgumentException expected) { return false; }
                });
                var disable = pool.submit(() -> {
                    gate.await();
                    try { new GameService(database).deactivatePlayer(race.getFirst()); return true; }
                    catch (GameService.PlayerChangeBlockedException expected) { return false; }
                });
                gate.countDown();
                equal(start.get() != disable.get(), true, "exactly one succeeds");
                boolean hasGame = !service.inProgressGameIds(race.getFirst()).isEmpty();
                equal(service.personalStats(race.getFirst()).player().active(), hasGame, "no inactive newly joined player");
            }
        });
    }

    private void tiesAndRanges() throws Exception {
        Game game = service.startGame(3, players());
        RoundInput tie = mapped(RoundJsonReader.read(root.resolve("samples/rounds/three-way-tie.json")), game.gameId(), 1);
        service.saveRound(tie, false);
        check("three-way tie", () -> {
            equal(service.summary(game.gameId(), null).standings().stream().map(Standing::rank).toList(), List.of(1, 1, 1), "all first");
            equal(service.game(game.gameId()).nextDealer(), new NextDealer(2, 2), "three-way tie does not change dealer seat");
        });
        var groups = tie.capturedCards().stream().map(p -> new ArrayList<>(p.cardIds())).toList();
        groups.get(2).remove(Integer.valueOf(4)); groups.get(0).add(4);
        groups.get(2).remove(Integer.valueOf(7)); groups.get(1).add(7);
        service.saveRound(new RoundInput(game.gameId(), 1, List.of(new PlayerCards(a, groups.get(0)),
                new PlayerCards(b, groups.get(1)), new PlayerCards(c, groups.get(2)))), true);
        check("competition ranking 1,1,3", () -> {
            var summary = service.summary(game.gameId(), null);
            equal(summary.standings().stream().map(Standing::totalScore).toList(), List.of(1L, 1L, -2L), "two-way tie scores");
            equal(summary.standings().stream().map(Standing::rank).toList(), List.of(1, 1, 3), "competition ranks");
            equal(summary.game().nextDealer(), new NextDealer(2, 2), "two-way tie does not change dealer seat");
            service.saveRound(new RoundInput(game.gameId(), 2, tie.capturedCards()), false);
            service.saveRound(new RoundInput(game.gameId(), 3, tie.capturedCards()), false);
            equal(service.summary(game.gameId(), null).winningSeats(), List.of(1, 2), "both tied winners are returned");
        });
    }

    private void lifecycle() throws Exception {
        for (int total : List.of(3, 6, 9, 12)) {
            Game game = service.startGame(total, players());
            long id = game.gameId();
            for (int round = 1; round <= total; round++) service.saveRound(baseline(id, round), false);
            check("completion and reopen " + total, () -> {
                var summary = new GameService(database).summary(id, null);
                equal(summary.game().status(), "COMPLETED", "completed");
                equal(summary.game().confirmedRoundCount(), total, "all rounds");
                equal(summary.game().nextRoundNo(), null, "no next round");
                equal(summary.standings().stream().map(Standing::totalScore).toList(), List.of(140L * total, -135L * total, -5L * total), "cumulative scores");
                equal(summary.standings().stream().map(Standing::rank).toList(), List.of(1, 3, 2), "rank order");
                equal(summary.winningSeats(), List.of(1), "all winning seats");
                equal(summary.game().nextDealer(), null, "no parent after completion");
                rejects(IllegalArgumentException.class, () -> service.saveRound(baseline(id, total + 1), false));
                rejects(IllegalArgumentException.class, () -> service.registerSubstitute(id, 1, a));
            });
            Summary completed = service.summary(id, null);
            check("delete cancel " + total, () -> equal(service.deleteRound(id, 2, false), completed, "cancel is unchanged"));
            service.deleteRound(id, 2, true);
            check("delete cascades, preserves numbers and reopens " + total, () -> {
                var summary = service.summary(id, null);
                equal(summary.game().status(), "IN_PROGRESS", "reopened");
                equal(summary.game().nextRoundNo(), 2, "smallest missing number");
                equal(new GameService(database).game(id).nextDealer(), new NextDealer(2, 2), "reopened missing round dealer");
                equal(summary.rounds().getLast().roundNo(), total, "last number unchanged");
                equal(summary.rounds().size(), total - 1, "one fewer round");
                equal(scalar("SELECT COUNT(*) FROM round_results WHERE game_id=" + id + " AND round_no=2"), 0L, "results cascaded");
                equal(scalar("SELECT COUNT(*) FROM captured_cards WHERE game_id=" + id + " AND round_no=2"), 0L, "cards cascaded");
                equal(scalar("SELECT COUNT(*) FROM round_yaku_results WHERE game_id=" + id + " AND round_no=2"), 0L, "roles cascaded");
                rejects(IllegalArgumentException.class, () -> service.saveRound(baseline(id, total), false));
            });
            service.saveRound(baseline(id, 2), false);
            check("refill recompletes " + total, () -> equal(service.summary(id, null), completed, "restored results and state"));
            var all = mapped(RoundJsonReader.read(root.resolve("samples/rounds/all-cards-one-player.json")), id, 1);
            service.saveRound(all, true);
            check("edit completed round recalculates all three " + total, () -> {
                var summary = service.summary(id, null);
                equal(summary.game().status(), "COMPLETED", "still completed");
                equal(summary.rounds().size(), total, "count preserved");
                equal(summary.standings().stream().map(Standing::totalScore).toList(),
                        List.of(140L * (total - 1) + 1116, -135L * (total - 1) - 558, -5L * (total - 1) - 558), "all totals recalculated");
                equal(summary.rounds().getFirst().results().getFirst().roles().size(), 16, "excluded roles stored too");
                equal(summary.rounds().getFirst().results().getFirst().roles().stream().filter(RoleDetail::applied).count(), 11L, "only applied roles score");
                equal(summary.rounds().getFirst().results().get(1).cardIds().size(), 0, "zero-card appearance retained");
                equal(summary.rounds().get(1).results().getFirst().score().roundScore(), 140, "other rounds unchanged");
            });
            check("invalid edit preserves previous round " + total, () -> {
                var before = service.summary(id, null);
                rejects(IllegalArgumentException.class, () -> service.saveRound(new RoundInput(id, 1,
                        List.of(new PlayerCards(a, List.of(1)), new PlayerCards(b, List.of()), new PlayerCards(c, List.of()))), true));
                equal(service.summary(id, null), before, "old confirmed state unchanged");
            });
        }
    }

    private void dealerRotation() throws Exception {
        List<Integer> expected = List.of(1, 2, 3, 1, 2, 3, 1, 2, 3, 1, 2, 3);
        for (int index = 0; index < expected.size(); index++) {
            int number = index + 1;
            int seat = expected.get(index);
            check("rotation round " + number, () -> equal(DealerRotation.seatNo(number), seat, "fixed seat"));
        }
        check("invalid rotation numbers", () -> {
            rejects(IllegalArgumentException.class, () -> DealerRotation.seatNo(0));
            rejects(IllegalArgumentException.class, () -> DealerRotation.seatNo(-1));
        });
        for (int total : List.of(3, 6, 9, 12)) {
            Game game = service.startGame(total, players());
            long id = game.gameId();
            for (int number = 1; number <= total; number++) {
                int roundNo = number;
                int seat = expected.get(number - 1);
                check("saved and resumed dealer " + total + "/" + number, () -> {
                    equal(new GameService(database).game(id).nextDealer(), new NextDealer(roundNo, seat), "before save");
                    service.saveRound(baseline(id, roundNo), false);
                    var view = new GameService(database).round(id, roundNo);
                    var actual = view.results().get(seat - 1);
                    equal(view.dealer(), new Dealer(seat, players().get(seat - 1), actual.nameAtGame()), "saved actual dealer");
                });
            }
            check("completed JSON omits future information " + total, () -> {
                var result = process(database, "resume", Long.toString(id));
                equal(result.get("game").has("nextRoundNo"), false, "no next round property");
                equal(result.get("game").has("nextDealer"), false, "no next dealer property");
                equal(result.get("rounds").get(0).has("dealer"), true, "historical dealer remains");
                equal(result.get("rounds").get(0).has("nextDealerCandidates"), false, "old contract removed");
                equal(service.summary(id, 1).game().nextDealer(), null, "range does not invent future rounds");
            });
        }
        var deck = java.util.stream.IntStream.rangeClosed(1, 48).boxed().toList();
        for (int winner = 0; winner < 3; winner++) {
            int winningSeat = winner;
            check("highest scorer in seat " + (winner + 1), () -> {
                long id = service.startGame(3, players()).gameId();
                var input = new RoundInput(id, 1, java.util.stream.IntStream.range(0, 3)
                        .mapToObj(i -> new PlayerCards(players().get(i), i == winningSeat ? deck : List.of())).toList());
                var saved = service.saveRound(input, false);
                equal(saved.rounds().getFirst().results().get(winningSeat).score().roundScore(), 1116, "winner fixture");
                equal(saved.game().nextDealer(), new NextDealer(2, 2), "winner does not determine next dealer");
                service.saveRound(mapped(RoundJsonReader.read(root.resolve("samples/rounds/three-way-tie.json")), id, 1), true);
                equal(service.game(id).nextDealer(), new NextDealer(2, 2), "score edit to tie preserves next dealer");
                equal(service.round(id, 1).dealer().seatNo(), 1, "score edit preserves saved dealer seat");
            });
        }
        long id = service.startGame(6, players()).gameId();
        long sub = service.registerPlayer("dealer substitute").playerId();
        service.registerSubstitute(id, 2, sub);
        check("unconfirmed next person absent from CLI JSON", () -> {
            var start = process(database, "game", Long.toString(id));
            equal(start.get("nextDealer").size(), 2, "only round and seat");
            equal(start.get("nextDealer").get("seatNo").asInt(), 1, "first dealer A");
            service.saveRound(baseline(id, 1), false);
            var next = process(database, "resume", Long.toString(id)).get("game").get("nextDealer");
            equal(next.size(), 2, "no confirmed player/name or inferred candidate");
            equal(next.get("seatNo").asInt(), 2, "next seat B despite multiple members");
        });
        RoundInput second = baseline(id, 2);
        service.saveRound(new RoundInput(id, 2, second.capturedCards().stream()
                .map(p -> new PlayerCards(p.playerId() == b ? sub : p.playerId(), p.cardIds())).toList()), false);
        check("substitute is actual saved dealer", () -> {
            equal(service.round(id, 2).dealer(), new Dealer(2, sub, "dealer substitute"), "actual substitute");
            equal(process(database, "round", Long.toString(id), "2").get("dealer").get("playerId").asLong(), sub, "CLI actual person");
        });
        service.registerSubstitute(id, 2, b);
        for (int number = 3; number <= 5; number++) service.saveRound(baseline(id, number), false);
        check("return preserves rotation and historical substitute", () -> {
            equal(service.round(id, 2).dealer().playerId(), sub, "return does not rewrite history");
            equal(service.round(id, 5).dealer().playerId(), b, "returning actual person");
            equal(service.round(id, 5).dealer().seatNo(), 2, "B remains dealer");
            equal(service.game(id).nextDealer(), new NextDealer(6, 3), "next remains C");
        });
        check("correct past assignment updates only actual dealer person", () -> {
            var future = service.game(id).nextDealer();
            service.saveRound(second, true);
            equal(service.round(id, 2).dealer().playerId(), b, "corrected actual person");
            equal(service.round(id, 2).dealer().nameAtGame(), service.round(id, 2).results().get(1).nameAtGame(), "corrected fixed name");
            equal(service.game(id).nextDealer(), future, "future seat unchanged");
        });
        check("multiple gaps use smallest missing number across CLI restart", () -> {
            service.deleteRound(id, 4, true);
            service.deleteRound(id, 2, true);
            equal(new GameService(database).game(id).nextDealer(), new NextDealer(2, 2), "earliest gap B");
            equal(process(database, "resume", Long.toString(id)).get("game").get("nextDealer").get("seatNo").asInt(), 2, "restart gap");
            service.saveRound(second, false);
            equal(service.game(id).nextDealer(), new NextDealer(4, 1), "next gap A, not saved count");
            equal(service.round(id, 5).dealer().seatNo(), 2, "later saved round retains B");
        });
    }

    private void isolatedStatistics() throws Exception {
        long first = service.registerPlayer("平均検証1").playerId();
        long second = service.registerPlayer("平均検証2").playerId();
        long third = service.registerPlayer("平均検証3").playerId();
        Game game = service.startGame(List.of(first, second, third));
        var inputs = new ArrayList<RoundInput>();
        for (int number = 1; number <= 3; number++) {
            var original = baseline(game.gameId(), number);
            var group = original.capturedCards().stream().map(p -> new ArrayList<>(p.cardIds())).toList();
            if (number == 2) { group.get(0).remove(Integer.valueOf(3)); group.get(1).add(3); }
            inputs.add(new RoundInput(game.gameId(), number, List.of(new PlayerCards(first, group.get(0)),
                    new PlayerCards(second, group.get(1)), new PlayerCards(third, group.get(2)))));
        }
        service.saveRound(inputs.get(0), false); service.saveRound(inputs.get(1), false);
        check("fractional average from two known scores", () -> {
            var stats = service.personalStats(first);
            equal(stats.totalScore(), 279L, "140 + 139");
            equal(stats.confirmedRoundCount(), 2L, "two appearances");
            equal(stats.averageScore(), 139.5, "not truncated");
        });
        service.saveRound(inputs.get(2), false);
        check("repeated scores and role counts are not DISTINCT", () -> {
            var stats = service.personalStats(first);
            equal(stats.totalScore(), 419L, "140 + 139 + 140");
            equal(stats.confirmedRoundCount(), 3L, "same scores still count twice");
            equal(stats.roles().stream().filter(r -> r.code().equals("AKATAN")).findFirst().orElseThrow(),
                    new RoleCount("AKATAN", 3, 3), "three role occurrences");
        });
        var all = inputs.get(0).capturedCards().stream().map(p -> new PlayerCards(p.playerId(),
                p.playerId() == first ? java.util.stream.IntStream.rangeClosed(1, 48).boxed().toList() : List.<Integer>of())).toList();
        service.saveRound(new RoundInput(game.gameId(), 1, all), true);
        check("excluded role history is retained and counted separately", () -> {
            var stats = service.personalStats(first);
            equal(stats.totalScore(), 1395L, "1116 + 139 + 140");
            equal(stats.roles().stream().filter(r -> r.code().equals("SHIKO")).findFirst().orElseThrow(),
                    new RoleCount("SHIKO", 1, 0), "established, not applied");
            equal(stats.roles().stream().filter(r -> r.code().equals("OMOTE_SUGAWARA")).findFirst().orElseThrow(),
                    new RoleCount("OMOTE_SUGAWARA", 3, 2), "one occurrence suppressed");
            equal(stats.history().size(), 22, "16 + 3 + 3 history details");
        });
        check("zero-card appearance remains in personal denominator", () -> {
            var stats = service.personalStats(second);
            equal(stats.confirmedRoundCount(), 3L, "zero-card round still counts");
            equal(stats.totalScore(), -827L, "-558 - 134 - 135");
            equal(stats.averageScore(), -827.0 / 3, "zero-card round remains in average");
        });
        service.deleteRound(game.gameId(), 2, true);
        check("deletion removes personal scores and role history", () -> {
            var stats = service.personalStats(first);
            equal(stats.confirmedRoundCount(), 2L, "two appearances left");
            equal(stats.totalScore(), 1256L, "1116 + 140");
            equal(stats.history().size(), 19, "16 + 3 history details");
        });
    }

    private void rollbackAndConcurrency() throws Exception {
        Game game = service.startGame(3, players());
        long id = game.gameId();
        Summary empty = service.summary(id, null);
        String failCards = "CREATE TRIGGER fail_cards BEFORE INSERT ON captured_cards WHEN NEW.card_id=20 BEGIN SELECT RAISE(ABORT,'injected failure'); END";
        check("new round failure rolls back partial results/cards", () -> {
            sql(failCards);
            try { rejects(SQLException.class, () -> service.saveRound(baseline(id, 1), false)); }
            finally { sql("DROP TRIGGER fail_cards"); }
            equal(service.summary(id, null), empty, "all changes rolled back");
            equal(scalar("SELECT COUNT(*) FROM captured_cards WHERE game_id=" + id), 0L, "no orphan cards");
        });
        service.saveRound(baseline(id, 1), false);
        Summary one = service.summary(id, null);
        check("replace failure restores old cards and roles", () -> {
            sql(failCards);
            try { rejects(SQLException.class, () -> service.saveRound(mapped(RoundJsonReader.read(root.resolve("samples/rounds/all-cards-one-player.json")), id, 1), true)); }
            finally { sql("DROP TRIGGER fail_cards"); }
            equal(service.summary(id, null), one, "deleted old results restored on failure");
        });
        service.saveRound(baseline(id, 2), false);
        Summary two = service.summary(id, null);
        check("completion state failure rolls back last round", () -> {
            sql("CREATE TRIGGER fail_status BEFORE UPDATE OF status ON games BEGIN SELECT RAISE(ABORT,'injected state failure'); END");
            try { rejects(SQLException.class, () -> service.saveRound(baseline(id, 3), false)); }
            finally { sql("DROP TRIGGER fail_status"); }
            equal(service.summary(id, null), two, "state and last round rolled back together");
        });
        service.saveRound(baseline(id, 3), false);
        Summary completed = service.summary(id, null);
        check("delete state failure restores cascaded rows", () -> {
            sql("CREATE TRIGGER fail_status BEFORE UPDATE OF status ON games BEGIN SELECT RAISE(ABORT,'injected state failure'); END");
            try { rejects(SQLException.class, () -> service.deleteRound(id, 2, true)); }
            finally { sql("DROP TRIGGER fail_status"); }
            equal(service.summary(id, null), completed, "cascaded rows restored");
        });
        check("game creation failure leaves neither game nor members", () -> {
            long before = scalar("SELECT COUNT(*) FROM games");
            sql("CREATE TRIGGER fail_member BEFORE INSERT ON game_players WHEN NEW.seat_no=2 BEGIN SELECT RAISE(ABORT,'injected membership failure'); END");
            try { rejects(SQLException.class, () -> service.startGame(players())); }
            finally { sql("DROP TRIGGER fail_member"); }
            equal(scalar("SELECT COUNT(*) FROM games"), before, "game creation rolled back");
            equal(scalar("SELECT COUNT(*) FROM game_players WHERE game_id NOT IN(SELECT game_id FROM games)"), 0L, "no memberships leaked");
        });
        check("two clients registering the same round", () -> {
            Game concurrent = service.startGame(players());
            var gate = new CountDownLatch(1);
            try (var pool = Executors.newFixedThreadPool(2)) {
                var work = (java.util.concurrent.Callable<Boolean>) () -> {
                    gate.await();
                    try { new GameService(database).saveRound(baseline(concurrent.gameId(), 1), false); return true; }
                    catch (IllegalArgumentException duplicate) { return false; }
                };
                var first = pool.submit(work); var second = pool.submit(work); gate.countDown();
                equal(List.of(first.get(), second.get()).stream().filter(Boolean::booleanValue).count(), 1L, "exactly one successful writer");
            }
            equal(service.game(concurrent.gameId()).confirmedRoundCount(), 1, "one committed round");
            equal(scalar("SELECT COUNT(*) FROM captured_cards WHERE game_id=" + concurrent.gameId()), 48L, "one set of 48 cards");
        });
    }

    private void corruption() throws Exception {
        Game game = service.startGame(players()); long id = game.gameId();
        service.saveRound(baseline(id, 1), false);
        check("sum-zero individual score corruption is detected", () -> {
            sql("UPDATE round_results SET round_score=round_score+CASE seat_no WHEN 1 THEN 1 WHEN 2 THEN -1 ELSE 0 END WHERE game_id=" + id);
            equal(scalar("SELECT SUM(round_score) FROM round_results WHERE game_id=" + id), 0L, "still zero sum");
            rejects(IllegalStateException.class, () -> service.summary(id, null));
            service.saveRound(baseline(id, 1), true);
        });
        check("missing result is detected", () -> {
            sql("DELETE FROM round_results WHERE game_id=" + id + " AND seat_no=2");
            rejects(IllegalStateException.class, () -> service.summary(id, null));
            service.saveRound(baseline(id, 1), true);
        });
        check("role flag corruption is detected", () -> {
            sql("UPDATE round_yaku_results SET is_applied=0 WHERE game_id=" + id + " AND yaku_code='AKATAN'");
            rejects(IllegalStateException.class, () -> service.summary(id, null));
            service.saveRound(baseline(id, 1), true);
        });
    }

    private void console() throws Exception {
        Path cli = workspace.resolve("console.db");
        check("console init, registration and game creation", () -> {
            process(cli, "init", root.toString());
            process(cli, "player-add", "人物1"); process(cli, "player-add", "人物2"); process(cli, "player-add", "人物3");
            equal(process(cli, "game-start", "1", "2", "3").get("totalRounds").asInt(), 12, "console default");
        });
        check("console rejects player changes with exit 1 and reason before the first round", () -> {
            byte[] before = Files.readAllBytes(cli);
            for (List<String> command : List.of(List.of("player-rename", "1", "拒否名"), List.of("player-disable", "1"))) {
                var args = consoleArguments(cli);
                args.addAll(command);
                Path stderr = workspace.resolve(command.getFirst() + "-blocked.log");
                var rejected = new ProcessBuilder(args).redirectError(stderr.toFile()).start();
                equal(new String(rejected.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8), "", "no success JSON");
                equal(rejected.waitFor(), 1, "existing error exit contract");
                String error = Files.readString(stderr);
                if (!error.contains("ERROR: 進行中の試合に参加しているため") || !error.contains("[1]")) {
                    throw new AssertionError("Missing CLI reason or game ID: " + error);
                }
                equal(java.util.Arrays.equals(before, Files.readAllBytes(cli)), true, "CLI rejection leaves DB unchanged");
            }
        });
        check("console still permits unassigned player rename and disable", () -> {
            long free = process(cli, "player-add", "自由人物").get("playerId").asLong();
            equal(process(cli, "player-rename", Long.toString(free), "自由改名").get("name").asText(), "自由改名", "CLI rename");
            equal(process(cli, "player-disable", Long.toString(free)).get("active").asBoolean(), false, "CLI disable");
        });
        var input = new ObjectMapper().readTree(root.resolve("samples/rounds/baseline.json").toFile());
        ((com.fasterxml.jackson.databind.node.ObjectNode) input).put("gameId", 1);
        for (int i = 0; i < 3; i++) ((com.fasterxml.jackson.databind.node.ObjectNode) input.get("capturedCards").get(i)).put("playerId", i + 1);
        Path json = workspace.resolve("console-round.json"); new ObjectMapper().writeValue(json.toFile(), input);
        check("console JSON save then resume in a new process", () -> {
            equal(process(cli, "round-save", json.toString()).get("game").get("nextRoundNo").asInt(), 2, "next after commit");
            var result = process(cli, "resume", "1");
            equal(result.get("standings").get(0).get("totalScore").asInt(), 140, "persistent total across processes");
        });
        check("console bad command and missing deletion confirmation", () -> {
            rejects(IllegalArgumentException.class, () -> Main.execute(new String[]{cli.toString(), "round-delete", "1", "1", "maybe"}));
            rejects(IllegalArgumentException.class, () -> Main.execute(new String[]{cli.toString(), "unknown"}));
            equal(new GameService(cli).game(1).confirmedRoundCount(), 1, "no accidental deletion");
        });
    }

    private JsonNode process(Path db, String... command) throws Exception {
        var args = consoleArguments(db);
        args.addAll(List.of(command));
        var process = new ProcessBuilder(args).redirectError(ProcessBuilder.Redirect.appendTo(workspace.resolve("console-stderr.log").toFile())).start();
        String stdout = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        equal(process.waitFor(), 0, "console exit status");
        return new ObjectMapper().readTree(stdout);
    }

    /** Child CLI JVMs keep the verification process's isolated runtime directories. */
    private static ArrayList<String> consoleArguments(Path db) {
        var args = new ArrayList<String>();
        args.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        for (String name : List.of("java.io.tmpdir", "org.sqlite.tmpdir", "user.home")) {
            String value = System.getProperty(name);
            if (value != null) args.add("-D" + name + "=" + value);
        }
        args.add("-cp"); args.add(System.getProperty("java.class.path"));
        args.add("jp.hanaawase.Main"); args.add(db.toString());
        return args;
    }

    private RoundInput baseline(long gameId, int number) throws IOException {
        return mapped(RoundJsonReader.read(root.resolve("samples/rounds/baseline.json")), gameId, number);
    }
    private RoundInput mapped(RoundInput source, long gameId, int number) {
        Map<Long, Long> ids = Map.of(17L, a, 18L, b, 19L, c);
        return new RoundInput(gameId, number, source.capturedCards().stream()
                .map(p -> new PlayerCards(ids.getOrDefault(p.playerId(), p.playerId()), p.cardIds())).toList());
    }
    private void sql(String sql) throws Exception {
        raw.transaction(true, connection -> { try (var statement = connection.createStatement()) { statement.execute(sql); } return null; });
    }
    private long scalar(String sql) throws Exception { return Long.parseLong(scalarText(sql)); }
    private String scalarText(String sql) throws Exception {
        return raw.transaction(false, connection -> { try (var statement = connection.createStatement(); var row = statement.executeQuery(sql)) { row.next(); return row.getString(1); } });
    }
    private void check(String name, Action action) throws Exception {
        try { action.run(); count++; }
        catch (Exception | AssertionError failure) { throw new AssertionError("Case failed: " + name, failure); }
    }
    private void section(String name, Action action) throws Exception {
        int before = count; action.run(); System.out.printf("PASS %s: %d cases%n", name, count - before);
    }
    private static void equal(Object actual, Object expected, String message) {
        if (!Objects.equals(actual, expected)) throw new AssertionError(message + ": expected " + expected + ", got " + actual);
    }
    private static void rejects(Class<? extends Exception> type, Action action) throws Exception {
        try { action.run(); } catch (Exception failure) { if (type.isInstance(failure)) return; throw failure; }
        throw new AssertionError("Expected " + type.getSimpleName());
    }
    private static void rejectsInput(Action action) throws Exception {
        try { action.run(); } catch (IllegalArgumentException | IOException expected) { return; }
        throw new AssertionError("Invalid input accepted");
    }
    @FunctionalInterface private interface Action { void run() throws Exception; }
}
