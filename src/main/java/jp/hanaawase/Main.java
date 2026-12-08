package jp.hanaawase;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.lifecycle.DatabasePaths;
import jp.hanaawase.lifecycle.DatabaseProcessLock;

/** Phase 1 console entry point. Always requires an explicit database path. */
public final class Main {
    private Main() { }
    private static final java.util.Set<Object> RETAINED = java.util.concurrent.ConcurrentHashMap.newKeySet();
    public static void main(String[] args) {
        var out = new PrintWriter(System.out, true, StandardCharsets.UTF_8);
        var err = new PrintWriter(System.err, true, StandardCharsets.UTF_8);
        if (args.length == 1 && args[0].equals("--help")) {
            out.println(usage());
            return;
        }
        try {
            out.println(new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(execute(args)));
        } catch (Exception failure) {
            err.println("ERROR: " + failure.getMessage());
            System.exit(1);
        }
    }

    public static Object execute(String[] args) throws Exception {
        if (args.length < 2) throw new IllegalArgumentException(usage());
        Path database = DatabasePaths.database(args[0]);
        if (List.of("init", "player-add", "player-rename", "player-disable", "game-start",
                "round-save", "round-replace", "round-delete", "substitute").contains(args[1])) {
            var lock = DatabaseProcessLock.acquire(database);
            boolean release = true;
            Throwable primary = null;
            try {
                return executeLocked(args, lock.database());
            } catch (Exception | Error failure) {
                primary = failure;
                if (jp.hanaawase.persistence.ExistingDatabaseConnections.cleanupUnconfirmed(failure)) {
                    release = false; RETAINED.add(lock); RETAINED.add(failure);
                }
                throw failure;
            } finally {
                if (release) try { lock.close(); }
                catch (java.io.IOException close) { if (primary != null) primary.addSuppressed(close); else throw close; }
            }
        }
        return executeLocked(args, database);
    }

    private static Object executeLocked(String[] args, Path database) throws Exception {
        String command = args[1];
        if (command.equals("init")) {
            arity(args, 2, 3);
            SqliteDatabase.initialize(database, args.length == 3 ? Path.of(args[2]) : Path.of("."));
            return java.util.Map.of("initialized", database.toAbsolutePath().normalize().toString());
        }
        GameService service = new GameService(database);
        return switch (command) {
            case "player-add" -> { arity(args, 3); yield service.registerPlayer(args[2]); }
            case "player-rename" -> { arity(args, 4); yield service.renamePlayer(id(args[2]), args[3]); }
            case "player-disable" -> { arity(args, 3); yield service.deactivatePlayer(id(args[2])); }
            case "players" -> {
                arity(args, 2, 3);
                if (args.length == 3 && !args[2].equals("all")) throw new IllegalArgumentException("Use players [all]");
                yield service.players(args.length == 2);
            }
            case "game-start" -> {
                arity(args, 5, 6);
                yield service.startGame(args.length == 6 ? Integer.parseInt(args[5]) : 12,
                        List.of(id(args[2]), id(args[3]), id(args[4])));
            }
            case "games" -> { arity(args, 2); yield service.games(); }
            case "game" -> { arity(args, 3); yield service.game(id(args[2])); }
            case "resume" -> { arity(args, 3); yield service.summary(id(args[2]), null); }
            case "substitute" -> { arity(args, 5); yield service.registerSubstitute(id(args[2]), Integer.parseInt(args[3]), id(args[4])); }
            case "round-save", "round-replace" -> {
                arity(args, 3); yield service.saveJson(Path.of(args[2]), command.equals("round-replace"));
            }
            case "round-delete" -> {
                arity(args, 5);
                if (!List.of("yes", "no").contains(args[4])) throw new IllegalArgumentException("Deletion requires explicit yes/no");
                yield service.deleteRound(id(args[2]), Integer.parseInt(args[3]), args[4].equals("yes"));
            }
            case "round" -> { arity(args, 4); yield service.round(id(args[2]), Integer.parseInt(args[3])); }
            case "summary" -> {
                arity(args, 3, 4);
                yield service.summary(id(args[2]), args.length == 4 ? Integer.valueOf(args[3]) : null);
            }
            case "stats" -> { arity(args, 3); yield service.personalStats(id(args[2])); }
            default -> throw new IllegalArgumentException("Unknown command: " + command + "\n" + usage());
        };
    }

    private static long id(String text) {
        long id = Long.parseLong(text);
        if (id <= 0) throw new IllegalArgumentException("ID must be positive");
        return id;
    }
    private static void arity(String[] args, int... counts) {
        for (int count : counts) if (args.length == count) return;
        throw new IllegalArgumentException("Wrong argument count\n" + usage());
    }
    private static String usage() {
        return """
                Usage: java ... jp.hanaawase.Main <database> <command> [arguments]
                  init [project-root]                  create a NEW database; never overwrite
                  player-add <name> | players [all]
                  player-rename <playerId> <name> | player-disable <playerId>
                  game-start <player1> <player2> <player3> [3|6|9|12] (default 12)
                  games | game <gameId> | resume <gameId>
                  substitute <gameId> <seatNo> <playerId>
                  round-save <json> | round-replace <json>
                  round-delete <gameId> <roundNo> <yes|no>
                  round <gameId> <roundNo> | summary <gameId> [throughRound]
                  stats <playerId>
                """;
    }
}
