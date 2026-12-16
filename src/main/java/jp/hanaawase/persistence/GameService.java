package jp.hanaawase.persistence;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import jp.hanaawase.io.RoundJsonReader;
import jp.hanaawase.persistence.GameModels.*;
import jp.hanaawase.scoring.CardMaster;
import jp.hanaawase.scoring.RoundCalculator;
import jp.hanaawase.scoring.ScoreModels.*;

/** Application boundary: calculates all stored scores itself, in the write transaction. */
public final class GameService {
    private final SqliteDatabase database;

    public GameService(Path path) throws SQLException, IOException {
        database = new SqliteDatabase(path);
        database.transaction(false, SqliteDatabase::loadMaster);
    }

    public GameService(ValidatedDatabase validated) throws SQLException, IOException {
        database = new SqliteDatabase(validated);
        database.transaction(false, SqliteDatabase::loadMaster);
    }

    /** Whole-store traversal for startup validation, on the validator's read transaction. */
    public static void verifyStoredData(Connection connection) throws SQLException {
        for (long id : query(connection, "SELECT game_id FROM games ORDER BY game_id", row -> row.getLong(1))) {
            summary(connection, id, null);
        }
    }

    public Player registerPlayer(String name) throws SQLException, IOException {
        return database.transaction(true, c -> registerPlayer(c, name));
    }

    public static Player registerPlayer(Connection c, String name) throws SQLException {
        String normalized = validName(name);
        return player(c, insert(c, "INSERT INTO players(player_name) VALUES(?)", normalized));
    }

    public Player renamePlayer(long playerId, String name) throws SQLException, IOException {
        return database.transaction(true, c -> renamePlayer(c, playerId, name));
    }

    public static Player renamePlayer(Connection c, long playerId, String name) throws SQLException {
        String normalized = validName(name);
        player(c, playerId);
        requirePlayerChangeAllowed(c, playerId, "進行中の試合に参加しているため、このプレイヤーの名前を変更できません。");
        update(c, "UPDATE players SET player_name=? WHERE player_id=?", normalized, playerId);
        return player(c, playerId);
    }

    public Player deactivatePlayer(long playerId) throws SQLException, IOException {
        return database.transaction(true, c -> deactivatePlayer(c, playerId));
    }

    public static Player deactivatePlayer(Connection c, long playerId) throws SQLException {
        player(c, playerId);
        requirePlayerChangeAllowed(c, playerId, "進行中の試合に参加しているため、このプレイヤーを削除できません。");
        update(c, "UPDATE players SET is_active=0 WHERE player_id=?", playerId);
        return player(c, playerId);
    }

    public List<Player> players(boolean activeOnly) throws SQLException, IOException {
        return database.transaction(false, c -> players(c, activeOnly));
    }

    public static List<Player> players(Connection c, boolean activeOnly) throws SQLException {
        return query(c, "SELECT * FROM players "
                + (activeOnly ? "WHERE is_active=1 " : "") + "ORDER BY player_id", GameService::playerRow);
    }

    public record PlayerSummary(Player player, long count, long score, List<Long> games) {
        public String average() { return formatAverage(count, score); }

        /** S01 and S13 round only for display, directly from the integer total and count. */
        public static String formatAverage(long count, long score) {
            return count == 0 ? "未算出" : java.math.BigDecimal.valueOf(score)
                    .divide(java.math.BigDecimal.valueOf(count), 1, java.math.RoundingMode.HALF_UP)
                    .toPlainString() + "点／回戦";
        }
    }

    /** Both queries run within the caller's single read transaction. */
    public static List<PlayerSummary> playerSummaries(Connection c, boolean activeOnly) throws SQLException {
        var memberships = new HashMap<Long, List<Long>>();
        try (var statement = c.createStatement(); var rows = statement.executeQuery("""
                SELECT gp.player_id, gp.game_id FROM game_players gp JOIN games g USING(game_id)
                WHERE g.status='IN_PROGRESS' ORDER BY gp.player_id, gp.game_id
                """)) {
            while (rows.next()) memberships.computeIfAbsent(rows.getLong(1), key -> new ArrayList<>()).add(rows.getLong(2));
        }
        return query(c, """
                SELECT p.*, count(r.round_no) AS rounds, coalesce(sum(r.round_score),0) AS score
                FROM players p LEFT JOIN round_results r USING(player_id)
                WHERE (?=0 OR p.is_active=1) GROUP BY p.player_id ORDER BY p.player_id
                """, r -> new PlayerSummary(playerRow(r), r.getLong("rounds"), r.getLong("score"),
                        List.copyOf(memberships.getOrDefault(r.getLong("player_id"), List.of()))), activeOnly ? 1 : 0);
    }

    /** Current memberships, including substitutes who have never appeared in a saved round. */
    public List<Long> inProgressGameIds(long playerId) throws SQLException, IOException {
        return database.transaction(false, c -> {
            player(c, playerId);
            return inProgressGameIds(c, playerId);
        });
    }

    private static List<Long> inProgressGameIds(Connection c, long playerId) throws SQLException {
        return List.copyOf(query(c, """
                SELECT g.game_id FROM players p
                JOIN game_players gp ON gp.player_id=p.player_id
                JOIN games g ON g.game_id=gp.game_id
                WHERE p.player_id=? AND g.status='IN_PROGRESS'
                ORDER BY g.game_id
                """, row -> row.getLong(1), playerId));
    }

    private static void requirePlayerChangeAllowed(Connection c, long playerId, String message) throws SQLException {
        List<Long> gameIds = inProgressGameIds(c, playerId);
        if (!gameIds.isEmpty()) throw new PlayerChangeBlockedException(playerId, gameIds, message);
    }

    /** Shared by CLI and future Web callers; the IDs are derived, never a persisted change flag. */
    public static final class PlayerChangeBlockedException extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;
        private final long playerId;
        private final ArrayList<Long> gameIds;

        private PlayerChangeBlockedException(long playerId, List<Long> gameIds, String message) {
            super(message + " 進行中の試合ID: " + gameIds);
            this.playerId = playerId;
            this.gameIds = new ArrayList<>(gameIds);
        }

        public long playerId() { return playerId; }
        public List<Long> gameIds() { return List.copyOf(gameIds); }
    }

    public Game startGame(List<Long> playerIds) throws SQLException, IOException { return startGame(12, playerIds); }

    public Game startGame(int totalRounds, List<Long> playerIds) throws SQLException, IOException {
        return database.transaction(true, c -> startGame(c, totalRounds, playerIds, () -> { }));
    }

    public static Game startGame(Connection c, int totalRounds, List<Long> playerIds, Runnable beforeInsert) throws SQLException {
        List<Long> ids = List.copyOf(playerIds);
        if (!List.of(3, 6, 9, 12).contains(totalRounds) || ids.size() != 3 || new HashSet<>(ids).size() != 3) {
            throw new IllegalArgumentException("Choose 3 distinct registered players and 3/6/9/12 rounds");
        }
        var selected = new ArrayList<Player>();
        for (long id : ids) selected.add(activePlayer(c, id));
        beforeInsert.run();
        long gameId = insert(c, "INSERT INTO games(total_rounds) VALUES(?)", totalRounds);
        for (int seat = 1; seat <= 3; seat++) {
            Player p = selected.get(seat - 1);
            update(c, "INSERT INTO game_players VALUES(?,?,?,?)", gameId, p.playerId(), seat, p.name());
        }
        return game(c, gameId);
    }

    public Game registerSubstitute(long gameId, int seatNo, long playerId) throws SQLException, IOException {
        if (seatNo < 1 || seatNo > 3) throw new IllegalArgumentException("seatNo must be 1/2/3");
        return database.transaction(true, c -> registerSubstitute(c, game(c, gameId), seatNo, playerId));
    }

    private static Game registerSubstitute(Connection c, Game game, int seatNo, long playerId) throws SQLException {
        if (seatNo < 1 || seatNo > 3) throw new IllegalArgumentException("seatNo must be 1/2/3");
        if (!game.status().equals("IN_PROGRESS")) throw new IllegalArgumentException("Game is completed");
        Player player = activePlayer(c, playerId);
        Membership existing = game.participants().stream().filter(p -> p.playerId() == playerId).findFirst().orElse(null);
        if (existing != null) {
            if (existing.seatNo() != seatNo) throw new IllegalArgumentException("Cannot change seats within a game");
            return game;
        }
        if (update(c, "INSERT INTO game_players VALUES(?,?,?,?)", game.gameId(), playerId, seatNo, player.name()) != 1)
            throw new IllegalStateException("Membership was not inserted");
        Game updated = game(c, game.gameId());
        if (!updated.participants().contains(new Membership(playerId, seatNo, player.name())))
            throw new IllegalStateException("Incorrect substitute membership");
        return updated;
    }

    /** The caller owns the write transaction. Only the membership is persisted before round confirmation. */
    public static String registerSubstitute(Connection c, long gameId, int roundNo, int totalRounds,
            String baseFingerprint, List<Long> assigned, int seatNo, long playerId) throws SQLException {
        Game game = requireNewRoundTarget(c, gameId, roundNo, totalRounds, baseFingerprint);
        if (assigned.size() != 3 || game.participants().stream()
                .filter(p -> assigned.get(p.seatNo() - 1) == p.playerId()).count() != 3)
            throw new ConcurrentModificationException("Invalid current assignments");
        Game updated = registerSubstitute(c, game, seatNo, playerId);
        // Even a no-op must pass the current activity and seat checks above.
        if (assigned.get(seatNo - 1) == playerId) return baseFingerprint;
        checkMembers(c, updated);
        activePlayer(c, playerId);
        return GameSnapshot.fingerprint(c, gameId);
    }

    public Summary saveJson(Path json, boolean replace) throws SQLException, IOException {
        return saveRound(RoundJsonReader.read(json), replace);
    }

    public Summary saveRound(RoundInput input, boolean replace) throws SQLException, IOException {
        return database.transaction(true, c -> {
            Game game = game(c, input.gameId());
            if (replace) {
                if (!roundNumbers(c, game.gameId()).contains(input.roundNo()))
                    throw new IllegalArgumentException("Round to replace does not exist");
            } else if (!Objects.equals(game.nextRoundNo(), input.roundNo())) {
                throw new IllegalArgumentException("Register only the smallest unconfirmed round; use replace for existing rounds");
            }
            return saveRound(c, game, SqliteDatabase.loadMaster(c), input, replace);
        });
    }

    /** Caller owns BEGIN IMMEDIATE through commit. Convert the draft using this transaction's master. */
    public static Summary saveNewRound(Connection c, long gameId, int roundNo, int totalRounds,
            String baseFingerprint, BiFunction<Game, CardMaster, RoundInput> confirmedInput) throws SQLException {
        Game game = requireNewRoundTarget(c, gameId, roundNo, totalRounds, baseFingerprint);
        CardMaster master = SqliteDatabase.loadMaster(c);
        RoundInput input = confirmedTarget(game, roundNo, master, confirmedInput);
        return saveRound(c, game, master, input, false);
    }

    /** Replace a saved round, including in completed games, in the caller's write transaction. */
    public static Summary saveEditedRound(Connection c, long gameId, int roundNo, int totalRounds,
            String baseFingerprint, BiFunction<Game, CardMaster, RoundInput> confirmedInput) throws SQLException {
        Game game = requireEditTarget(c, gameId, roundNo, totalRounds, baseFingerprint);
        CardMaster master = SqliteDatabase.loadMaster(c);
        RoundInput input = confirmedTarget(game, roundNo, master, confirmedInput);
        return saveRound(c, game, master, input, true);
    }

    private static RoundInput confirmedTarget(Game game, int roundNo, CardMaster master,
            BiFunction<Game, CardMaster, RoundInput> confirmedInput) {
        RoundInput input = confirmedInput.apply(game, master);
        if (input.gameId() != game.gameId() || input.roundNo() != roundNo)
            throw new IllegalArgumentException("Unexpected round target");
        return input;
    }

    /** Also used before issuing a fresh form. The write transaction always checks again. */
    public static Game requireNewRoundTarget(Connection c, long gameId, int roundNo, int totalRounds,
            String baseFingerprint) throws SQLException {
        Game game = requireCurrentGame(c, gameId, totalRounds, baseFingerprint);
        if (!game.status().equals("IN_PROGRESS") || !Objects.equals(game.nextRoundNo(), roundNo))
            throw new ConcurrentModificationException("Game no longer accepts this round");
        return game;
    }

    public static Game requireEditTarget(Connection c, long gameId, int roundNo, int totalRounds,
            String baseFingerprint) throws SQLException {
        Game game = requireCurrentGame(c, gameId, totalRounds, baseFingerprint);
        if (!roundNumbers(c, gameId).contains(roundNo))
            throw new ConcurrentModificationException("Saved round does not exist");
        return game;
    }

    private static Game requireCurrentGame(Connection c, long gameId, int totalRounds, String baseFingerprint)
            throws SQLException {
        if (!GameSnapshot.fingerprint(c, gameId).equals(baseFingerprint))
            throw new ConcurrentModificationException("Game snapshot changed");
        Game game;
        try {
            game = game(c, gameId);
        } catch (IllegalArgumentException missing) {
            throw new ConcurrentModificationException(missing);
        }
        if (game.totalRounds() != totalRounds)
            throw new ConcurrentModificationException("Unexpected game length");
        checkMembers(c, game);
        return game;
    }

    public static void checkMembers(Connection c, Game game) throws SQLException {
        // The snapshot's inner join omits orphan memberships. Existing inactive members
        // still count: they can be confirmed in their own seat on resumption.
        int members = one(query(c, "SELECT count(*) FROM game_players JOIN players USING(player_id) WHERE game_id=?",
                row -> row.getInt(1), game.gameId()), "Missing membership count");
        if (members != game.participants().size())
            throw new ConcurrentModificationException("Missing game participant");
    }

    private static Summary saveRound(Connection c, Game game, CardMaster master, RoundInput input, boolean replace)
            throws SQLException {
        var calculated = new RoundCalculator(master).calculate(input, context(game));
        long id = game.gameId();
        int number = input.roundNo();
        if (replace) update(c, "DELETE FROM round_results WHERE game_id=? AND round_no=?", id, number);
        else update(c, "INSERT INTO rounds VALUES(?,?)", id, number);
        for (PlayerScore score : calculated.results()) {
            update(c, "INSERT INTO round_results VALUES(?,?,?,?,?,?,?)", id, number,
                    score.playerId(), score.seatNo(), score.cardPoints(), score.yakuPoints(), score.roundScore());
            for (int card : cardsOf(input, score.playerId())) {
                update(c, "INSERT INTO captured_cards VALUES(?,?,?,?)", id, number, score.playerId(), card);
            }
            for (var role : score.yakuResults()) {
                update(c, "INSERT INTO round_yaku_results VALUES(?,?,?,?,?,?,?)", id, number, score.playerId(),
                        role.yaku().name(), role.yaku().displayName(), role.yaku().points(), role.applied() ? 1 : 0);
            }
        }
        refreshStatus(c, id, game.totalRounds());
        // summary recalculates every saved score and checks all role details. Also compare
        // the exact allocation: exchanging equivalent IDs can leave every score unchanged.
        Summary saved = summary(c, id, null);
        var round = saved.rounds().stream().filter(r -> r.roundNo() == number).findFirst()
                .orElseThrow(() -> new IllegalStateException("Saved round missing"));
        if (!round.results().stream().map(RoundPlayer::score).toList().equals(calculated.results()))
            throw new IllegalStateException("Saved results differ from calculated scores");
        for (var player : round.results()) {
            if (!player.cardIds().equals(cardsOf(input, player.playerId()).stream().sorted().toList()))
                throw new IllegalStateException("Saved card IDs differ from input");
        }
        return saved;
    }

    private static List<Integer> cardsOf(RoundInput input, long playerId) {
        return input.capturedCards().stream().filter(p -> p.playerId() == playerId).findFirst().orElseThrow().cardIds();
    }

    public Summary deleteRound(long gameId, int roundNo, boolean confirmed) throws SQLException, IOException {
        return database.transaction(confirmed, c -> {
            Game game = game(c, gameId);
            if (!roundNumbers(c, gameId).contains(roundNo)) throw new IllegalArgumentException("Round does not exist");
            return confirmed ? deleteRound(c, game, roundNo) : summary(c, gameId, null);
        });
    }

    /** The caller checks consent and the bound NEW on this game's snapshot and owns the write transaction. */
    public static Summary deleteRound(Connection c, long gameId, int roundNo, int totalRounds,
            String baseFingerprint, Consumer<Game> beforeDelete) throws SQLException {
        Game game = requireEditTarget(c, gameId, roundNo, totalRounds, baseFingerprint);
        var remaining = summary(c, gameId, null).rounds().stream().filter(r -> r.roundNo() != roundNo).toList();
        beforeDelete.accept(game);
        Summary saved = deleteRound(c, game, roundNo);
        if (!saved.rounds().equals(remaining) || !saved.game().participants().equals(game.participants())
                || saved.game().totalRounds() != totalRounds || !saved.game().startedAt().equals(game.startedAt()))
            throw new ConcurrentModificationException("Unexpected game change during round deletion");
        return saved;
    }

    private static Summary deleteRound(Connection c, Game game, int roundNo) throws SQLException {
        // The existing foreign keys cascade the deletion to results, captured cards and roles.
        update(c, "DELETE FROM rounds WHERE game_id=? AND round_no=?", game.gameId(), roundNo);
        refreshStatus(c, game.gameId(), game.totalRounds());
        return summary(c, game.gameId(), null);
    }

    public Game game(long gameId) throws SQLException, IOException { return database.transaction(false, c -> game(c, gameId)); }

    public List<Game> games() throws SQLException, IOException {
        return database.transaction(false, c -> {
            var games = new ArrayList<Game>();
            for (long id : gameIds(c)) games.add(game(c, id));
            return List.copyOf(games);
        });
    }

    public static List<Long> gameIds(Connection c) throws SQLException {
        return query(c, "SELECT game_id FROM games ORDER BY started_at DESC,game_id DESC", r -> r.getLong(1));
    }

    public Summary summary(long gameId, Integer throughRound) throws SQLException, IOException {
        return database.transaction(false, c -> summary(c, gameId, throughRound));
    }

    public RoundView round(long gameId, int roundNo) throws SQLException, IOException {
        return database.transaction(false, c -> round(c, gameId, roundNo));
    }

    public static RoundView round(Connection c, long gameId, int roundNo) throws SQLException {
        return round(c, game(c, gameId), roundNo);
    }

    public PersonalStats personalStats(long playerId) throws SQLException, IOException {
        return database.transaction(false, c -> personalStats(c, playerId));
    }

    /** The caller can load verified appearances in the same read transaction. */
    public static PersonalStats personalStats(Connection c, long playerId) throws SQLException {
        Player player = player(c, playerId);
        Aggregate aggregate = one(query(c, "SELECT COUNT(*),COALESCE(SUM(round_score),0),AVG(round_score) "
                + "FROM round_results WHERE player_id=?", r -> new Aggregate(r.getLong(1), r.getLong(2),
                r.getObject(3) == null ? null : r.getDouble(3)), playerId), "aggregate");
        List<Long> participation = query(c, "SELECT game_id FROM game_players WHERE player_id=? ORDER BY game_id", r -> r.getLong(1), playerId);
        List<RoleCount> counts = query(c, "SELECT yaku_code,COUNT(*),SUM(is_applied) FROM round_yaku_results "
                + "WHERE player_id=? GROUP BY yaku_code ORDER BY yaku_code", r -> new RoleCount(r.getString(1), r.getLong(2), r.getLong(3)), playerId);
        List<RoleHistory> history = query(c, """
                SELECT y.game_id,y.round_no,gp.player_name_at_game,y.yaku_code,y.yaku_name,y.yaku_points,y.is_applied
                FROM round_yaku_results y JOIN round_results rr
                  ON rr.game_id=y.game_id AND rr.round_no=y.round_no AND rr.player_id=y.player_id
                JOIN game_players gp ON gp.game_id=rr.game_id AND gp.player_id=rr.player_id AND gp.seat_no=rr.seat_no
                WHERE y.player_id=? ORDER BY y.game_id,y.round_no,y.yaku_code
                """, r -> new RoleHistory(r.getLong(1), r.getInt(2), r.getString(3),
                new RoleDetail(r.getString(4), r.getString(5), r.getInt(6), r.getInt(7) == 1)), playerId);
        return new PersonalStats(player, aggregate.count(), aggregate.total(), aggregate.average(), participation, counts, history);
    }

    private record Aggregate(long count, long total, Double average) { }

    /** Cumulative standings in seat order, keyed by saved round number (gaps omitted). */
    public record History(Summary summary, Map<Integer, List<Standing>> standingsByRound) {
        public History { standingsByRound = Map.copyOf(standingsByRound); }
    }

    /** Read and verify each saved round once, within the caller's read transaction. */
    public static History history(Connection c, long gameId) throws SQLException {
        return history(c, gameId, null);
    }

    private static Summary summary(Connection c, long gameId, Integer throughRound) throws SQLException {
        return history(c, gameId, throughRound).summary();
    }

    private static History history(Connection c, long gameId, Integer throughRound) throws SQLException {
        Game game = game(c, gameId);
        int through = throughRound == null ? game.totalRounds() : throughRound;
        if (through < 1 || through > game.totalRounds()) throw new IllegalArgumentException("Invalid summary range");
        var rounds = new ArrayList<RoundView>();
        var changes = new ArrayList<SeatChange>();
        Map<Integer, Long> previousPlayers = new HashMap<>();
        var standingsByRound = new HashMap<Integer, List<Standing>>();
        long[] totals = new long[3];
        List<Standing> standings = standings(totals, false);
        for (int number : roundNumbers(c, gameId)) {
            if (number > through) continue;
            RoundView view = round(c, game, number);
            rounds.add(view);
            for (RoundPlayer player : view.results()) {
                totals[player.seatNo() - 1] += player.score().roundScore();
                Long previous = previousPlayers.put(player.seatNo(), player.playerId());
                if (previous != null && previous != player.playerId()) {
                    changes.add(new SeatChange(number, player.seatNo(), previous, player.playerId(), player.nameAtGame()));
                }
            }
            standings = standings(totals, true);
            standingsByRound.put(number, standings);
        }
        List<Integer> winners = game.status().equals("COMPLETED") && through == game.totalRounds()
                ? standings.stream().filter(s -> Objects.equals(s.rank(), 1)).map(Standing::seatNo).toList() : List.of();
        return new History(new Summary(game, through, rounds, standings, changes, winners), standingsByRound);
    }

    private static List<Standing> standings(long[] totals, boolean ranked) {
        if (totals[0] + totals[1] + totals[2] != 0) throw new IllegalStateException("Cumulative scores do not sum to zero");
        var standings = new ArrayList<Standing>();
        for (int seat = 0; seat < 3; seat++) {
            int rank = 1;
            for (long score : totals) if (score > totals[seat]) rank++;
            standings.add(new Standing(seat + 1, totals[seat], ranked ? rank : null));
        }
        return List.copyOf(standings);
    }

    private record StoredScore(long playerId, int seatNo, long cardPoints, long yakuPoints, long roundScore) { }

    /** Read with the Game loaded by game(c, gameId) in this same transaction. */
    public static RoundView round(Connection c, Game game, int roundNo) throws SQLException {
        if (!roundNumbers(c, game.gameId()).contains(roundNo)) throw new IllegalArgumentException("Round does not exist");
        List<StoredScore> saved = query(c, "SELECT * FROM round_results WHERE game_id=? AND round_no=? ORDER BY seat_no",
                r -> new StoredScore(r.getLong("player_id"), r.getInt("seat_no"), r.getLong("card_points"),
                        r.getLong("yaku_points"), r.getLong("round_score")), game.gameId(), roundNo);
        var input = new ArrayList<PlayerCards>();
        for (StoredScore row : saved) {
            input.add(new PlayerCards(row.playerId(), query(c, "SELECT card_id FROM captured_cards "
                    + "WHERE game_id=? AND round_no=? AND player_id=? ORDER BY card_id", r -> r.getInt(1), game.gameId(), roundNo, row.playerId())));
        }
        RoundResult verified;
        try {
            verified = new RoundCalculator(SqliteDatabase.loadMaster(c))
                    .calculate(new RoundInput(game.gameId(), roundNo, input), context(game));
        } catch (IllegalArgumentException failure) {
            throw new IllegalStateException("Corrupt saved round: " + roundNo, failure);
        }
        var players = new ArrayList<RoundPlayer>();
        for (PlayerScore score : verified.results()) {
            StoredScore row = saved.stream().filter(p -> p.playerId() == score.playerId()).findFirst().orElseThrow();
            List<RoleDetail> persistedRoles = query(c, "SELECT * FROM round_yaku_results "
                    + "WHERE game_id=? AND round_no=? AND player_id=? ORDER BY yaku_code",
                    r -> new RoleDetail(r.getString("yaku_code"), r.getString("yaku_name"), r.getInt("yaku_points"), r.getInt("is_applied") == 1),
                    game.gameId(), roundNo, score.playerId());
            List<RoleDetail> expectedRoles = score.yakuResults().stream().map(role -> new RoleDetail(role.yaku().name(),
                    role.yaku().displayName(), role.yaku().points(), role.applied())).sorted(java.util.Comparator.comparing(RoleDetail::code)).toList();
            if (row.seatNo() != score.seatNo() || row.cardPoints() != score.cardPoints() || row.yakuPoints() != score.yakuPoints()
                    || row.roundScore() != score.roundScore() || !persistedRoles.equals(expectedRoles)) {
                throw new IllegalStateException("Saved individual points/roles disagree with captured cards: round " + roundNo);
            }
            Membership member = game.participants().stream().filter(p -> p.playerId() == score.playerId()).findFirst().orElseThrow();
            List<Integer> ids = input.stream().filter(p -> p.playerId() == score.playerId()).findFirst().orElseThrow().cardIds();
            players.add(new RoundPlayer(score.playerId(), score.seatNo(), member.nameAtGame(), ids, score, persistedRoles));
        }
        return new RoundView(game.gameId(), roundNo, players);
    }

    public static Game game(Connection c, long gameId) throws SQLException {
        Game base = one(query(c, "SELECT * FROM games WHERE game_id=?", r -> new Game(r.getLong("game_id"), r.getInt("total_rounds"),
                r.getString("status"), r.getString("started_at"), 0, null, List.of()), gameId), "Unknown game ID");
        List<Integer> numbers = roundNumbers(c, gameId);
        Integer next = nextMissing(numbers, base.totalRounds());
        if (!base.status().equals(next == null ? "COMPLETED" : "IN_PROGRESS")) throw new IllegalStateException("Saved game state is inconsistent");
        List<Membership> members = query(c, "SELECT * FROM game_players WHERE game_id=? ORDER BY seat_no,player_id",
                r -> new Membership(r.getLong("player_id"), r.getInt("seat_no"), r.getString("player_name_at_game")), gameId);
        if (!members.stream().map(Membership::seatNo).collect(java.util.stream.Collectors.toSet()).equals(java.util.Set.of(1, 2, 3))) {
            throw new IllegalStateException("Game does not have all three seats");
        }
        return new Game(base.gameId(), base.totalRounds(), base.status(), base.startedAt(), numbers.size(), next, members);
    }

    private static Integer nextMissing(List<Integer> rounds, int total) {
        if (rounds.stream().anyMatch(n -> n < 1 || n > total)) throw new IllegalStateException("Saved round is out of range");
        for (int number = 1; number <= total; number++) if (!rounds.contains(number)) return number;
        return null;
    }

    private static void refreshStatus(Connection c, long gameId, int total) throws SQLException {
        update(c, "UPDATE games SET status=? WHERE game_id=?", nextMissing(roundNumbers(c, gameId), total) == null
                ? "COMPLETED" : "IN_PROGRESS", gameId);
    }

    private static List<Integer> roundNumbers(Connection c, long gameId) throws SQLException {
        return query(c, "SELECT round_no FROM rounds WHERE game_id=? ORDER BY round_no", r -> r.getInt(1), gameId);
    }

    private static RoundContext context(Game game) {
        Map<Long, Integer> seats = new HashMap<>();
        for (Membership member : game.participants()) seats.put(member.playerId(), member.seatNo());
        return new RoundContext(game.gameId(), game.totalRounds(), seats);
    }

    public static Player activePlayer(Connection c, long id) throws SQLException {
        Player player = player(c, id);
        if (!player.active()) throw new IllegalArgumentException("Player is inactive: " + id);
        return player;
    }
    private static Player player(Connection c, long id) throws SQLException {
        return one(query(c, "SELECT * FROM players WHERE player_id=?", GameService::playerRow, id), "Unknown player ID");
    }
    private static Player playerRow(ResultSet row) throws SQLException {
        return new Player(row.getLong("player_id"), row.getString("player_name"), row.getInt("is_active") == 1, row.getString("created_at"));
    }
    public static String validName(String name) {
        String normalized = Objects.requireNonNull(name, "name").strip();
        int length = normalized.codePointCount(0, normalized.length());
        if (length < 1 || length > 255 || normalized.indexOf('\0') >= 0) throw new IllegalArgumentException("Name must be 1 to 255 characters");
        return normalized;
    }
    private static <T> T one(List<T> rows, String error) {
        if (rows.size() != 1) throw new IllegalArgumentException(error);
        return rows.getFirst();
    }
    private static long insert(Connection c, String sql, Object... parameters) throws SQLException {
        update(c, sql, parameters);
        return one(query(c, "SELECT last_insert_rowid()", r -> r.getLong(1)), "No generated ID");
    }
    private static int update(Connection c, String sql, Object... parameters) throws SQLException {
        try (PreparedStatement statement = c.prepareStatement(sql)) {
            bind(statement, parameters);
            return statement.executeUpdate();
        }
    }
    private static <T> List<T> query(Connection c, String sql, Row<T> reader, Object... parameters) throws SQLException {
        try (PreparedStatement statement = c.prepareStatement(sql)) {
            bind(statement, parameters);
            try (ResultSet rows = statement.executeQuery()) {
                var result = new ArrayList<T>();
                while (rows.next()) result.add(reader.read(rows));
                return List.copyOf(result);
            }
        }
    }
    private static void bind(PreparedStatement statement, Object[] parameters) throws SQLException {
        for (int index = 0; index < parameters.length; index++) statement.setObject(index + 1, parameters[index]);
    }
    @FunctionalInterface private interface Row<T> { T read(ResultSet row) throws SQLException; }
}
