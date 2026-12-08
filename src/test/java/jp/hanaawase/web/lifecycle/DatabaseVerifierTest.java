package jp.hanaawase.web.lifecycle;

import jp.hanaawase.lifecycle.*;
import jp.hanaawase.persistence.*;
import jp.hanaawase.io.*;
import jp.hanaawase.scoring.ScoreModels.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.sql.*;
import java.util.*;
import java.util.function.UnaryOperator;
import static jp.hanaawase.persistence.DatabaseVerifier.*;
import static org.assertj.core.api.Assertions.*;

class DatabaseVerifierTest {
    Path root, home, empty, saved;
    DatabaseVerifier verifier;
    @BeforeEach void setup() throws Exception {
        Path parent = Path.of("build/phase2-verification/step05-3-B/validation").toAbsolutePath();
        Files.createDirectories(parent); root = Files.createTempDirectory(parent, "run-");
        home = Files.createDirectory(root.resolve("home"));
        verifier = new DatabaseVerifier(Files.readString(Path.of("hanafuda_cards.sql")),
                Files.readString(Path.of("db/migrations/001_add_game_tables.sql")), CsvCardMasterReader.read(Path.of("hanafuda_cards.csv")));
        empty = root.resolve("empty.db"); SqliteDatabase.initialize(empty, Path.of("."));
        saved = Files.copy(empty, root.resolve("saved.db"));
        GameService service = new GameService(saved);
        for (String name : List.of("A", "B", "C", "D")) service.registerPlayer(name);
        service.startGame(3, List.of(1L, 2L, 3L));
        service.saveRound(input(1, 2), false);
        service.startGame(3, List.of(1L, 2L, 3L)); // An independent in-progress game with no rounds.
    }
    RoundInput input(int round, long middle) throws Exception {
        var original = RoundJsonReader.read(Path.of("examples/round-1.json"));
        return new RoundInput(1, round, original.capturedCards().stream()
                .map(cards -> new PlayerCards(cards.playerId() == 2 ? middle : cards.playerId(), cards.cardIds())).toList());
    }
    Result verify(Path path) throws Exception {
        try (var life = LifecycleProcessLock.acquire(home); var lock = DatabaseProcessLock.acquire(path)) {
            return verifier.verify(life, lock);
        }
    }
    void accepted(Path path) throws Exception {
        Map<String, String> before = state(path);
        String logicalBefore = dump(path);
        assertThat(verify(path).verdict()).isEqualTo(Verdict.VALID);
        assertThat(dump(path)).isEqualTo(logicalBefore);
        assertThat(state(path)).isEqualTo(before);
    }
    String dump(Path path) throws Exception {
        var output = new StringBuilder();
        try (var connection = ExistingDatabaseConnections.open(path, false); var statement = connection.createStatement()) {
            var tables = new ArrayList<String>();
            try (var rows = statement.executeQuery("SELECT name FROM sqlite_schema WHERE type='table' AND name NOT LIKE 'sqlite_%' ORDER BY name")) {
                while (rows.next()) tables.add(rows.getString(1));
            }
            for (String table : tables) {
                output.append(table).append('\n');
                try (var rows = statement.executeQuery("SELECT * FROM \"" + table + "\" ORDER BY rowid")) {
                    while (rows.next()) {
                        for (int col=1;col<=rows.getMetaData().getColumnCount();col++) output.append(rows.getString(col)).append('\t');
                        output.append('\n');
                    }
                }
            }
        }
        return output.toString();
    }
    void rejected(Path path, Cause cause) throws Exception {
        Map<String, String> before = state(path);
        Result result = verify(path);
        assertThat(result.verdict()).isNotEqualTo(Verdict.VALID);
        assertThat(result.cause()).isEqualTo(cause);
        assertThat(result.database()).isNull();
        assertThat(state(path)).isEqualTo(before);
    }
    Map<String, String> state(Path path) throws Exception {
        var state = new TreeMap<String, String>();
        for (String suffix : List.of("", "-journal", "-wal", "-shm")) {
            Path file = path.resolveSibling(path.getFileName() + suffix);
            if (Files.exists(file)) {
                var attrs = Files.readAttributes(file, BasicFileAttributes.class);
                state.put(suffix, attrs.size() + ":" + attrs.lastModifiedTime() + ":" +
                        HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file))));
            } else state.put(suffix, "absent");
        }
        return state;
    }
    static void sql(Path path, String... statements) throws Exception {
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + path); var statement = connection.createStatement()) {
            for (String command : statements) statement.execute(command);
        }
    }
    static void definition(Path path, String table, UnaryOperator<String> edit) throws Exception {
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + path); var statement = connection.createStatement()) {
            String original;
            try (var rows = statement.executeQuery("SELECT sql FROM sqlite_schema WHERE name='" + table + "'")) {
                assertThat(rows.next()).isTrue(); original = rows.getString(1).replace("\r\n", "\n");
            }
            String changed = edit.apply(original); assertThat(changed).isNotEqualTo(original);
            statement.execute("PRAGMA writable_schema=ON");
            try (var update = connection.prepareStatement("UPDATE sqlite_schema SET sql=? WHERE name=?")) {
                update.setString(1, changed); update.setString(2, table); assertThat(update.executeUpdate()).isEqualTo(1);
            }
            int version;
            try (var rows = statement.executeQuery("PRAGMA schema_version")) { rows.next(); version = rows.getInt(1); }
            statement.execute("PRAGMA schema_version=" + (version + 1));
        }
    }

    @Test void emptyPlayersProgressCompleteEditedDeletedSubstitutedReturnedAndOddMonthlyAreValid() throws Exception {
        accepted(empty); accepted(saved);
        GameService service = new GameService(saved);
        service.registerSubstitute(1, 2, 4);
        service.saveRound(input(2, 4), false);
        service.registerSubstitute(1, 2, 2);
        service.saveRound(input(3, 2), false);
        service.saveRound(input(1, 2), true);
        accepted(saved);
        service.deleteRound(1, 2, true); accepted(saved);
        service.saveRound(input(2, 4), false); accepted(saved);
        // Move one card between players: a legitimate Phase1 odd-month partition.
        var a = new ArrayList<>(input(1, 2).capturedCards().get(0).cardIds());
        var b = new ArrayList<>(input(1, 2).capturedCards().get(1).cardIds());
        b.add(a.removeFirst());
        service.saveRound(new RoundInput(1, 1, List.of(new PlayerCards(1,a),new PlayerCards(2,b),
                input(1,2).capturedCards().get(2))), true);
        accepted(saved);
    }

    @ParameterizedTest @ValueSource(strings={"missing","zero","text","damaged","v0","v2"})
    void fileAndVersionFailuresNeverRepairOrCreate(String mutation) throws Exception {
        Path path = Files.copy(empty, root.resolve("bad.db"));
        Cause expected = Cause.INVALID_FORMAT;
        switch (mutation) {
            case "missing" -> { Files.delete(path); expected = Cause.MISSING; }
            case "zero" -> Files.write(path, new byte[0]);
            case "text" -> Files.writeString(path, "not sqlite");
            case "damaged" -> { byte[] bytes=Files.readAllBytes(path); bytes[100]=0; Files.write(path,bytes); expected=Cause.CORRUPTION; }
            case "v0" -> { sql(path,"PRAGMA user_version=0"); expected=Cause.VERSION_MISMATCH; }
            case "v2" -> { sql(path,"PRAGMA user_version=2"); expected=Cause.VERSION_MISMATCH; }
        }
        rejected(path,expected);
    }

    @ParameterizedTest @ValueSource(strings={"table","column","type","null","pk","fk","unique","check","default","index","trigger"})
    void eachSchemaMutationIsIndependentlyRejected(String mutation) throws Exception {
        Path path=Files.copy(empty,root.resolve("schema.db"));
        switch(mutation) {
            case "table" -> sql(path,"DROP TABLE captured_cards");
            case "column" -> sql(path,"ALTER TABLE players RENAME COLUMN created_at TO wrong_column");
            case "type" -> definition(path,"players",s->s.replace("player_name TEXT","player_name BLOB"));
            case "null" -> definition(path,"players",s->s.replace("player_name TEXT NOT NULL","player_name TEXT"));
            case "pk" -> definition(path,"players",s->s.replace("player_id INTEGER PRIMARY KEY","player_id INTEGER"));
            case "fk" -> definition(path,"rounds",s->s.replace(",\n    FOREIGN KEY (game_id) REFERENCES games (game_id) ON UPDATE RESTRICT ON DELETE RESTRICT",""));
            case "unique" -> {
                Path scripts=Files.createDirectories(root.resolve("schema-inputs/db/migrations"));
                Files.copy(Path.of("hanafuda_cards.sql"),root.resolve("schema-inputs/hanafuda_cards.sql"));
                Files.writeString(scripts.resolve("001_add_game_tables.sql"),
                        Files.readString(Path.of("db/migrations/001_add_game_tables.sql")).replace("\r\n","\n")
                                .replace("    UNIQUE (game_id, player_id, seat_no),\n",""));
                path=root.resolve("unique-missing.db");
                SqliteDatabase.initialize(path,root.resolve("schema-inputs"));
            }
            case "check" -> definition(path,"players",s->s.replace("is_active IN (0, 1)","is_active IN (0, 1, 2)"));
            case "default" -> definition(path,"games",s->s.replace("DEFAULT 12","DEFAULT 9"));
            case "index" -> sql(path,"DROP INDEX idx_games_started");
            case "trigger" -> sql(path,"CREATE TRIGGER unrelated AFTER INSERT ON players BEGIN SELECT 1; END");
        }
        rejected(path,Cause.SCHEMA_MISMATCH);
    }

    @Test void harmlessDdlSpellingAllowedUnprovedEquivalentCheckStops() throws Exception {
        Path path=Files.copy(empty,root.resolve("format.db"));
        definition(path,"players",s->s.replace("CREATE TABLE players","create /* formatting */ table \"players\"")
                .replace("NOT NULL","not\n null"));
        accepted(path);
        definition(path,"players",s->s.replace("is_active IN (0, 1)","is_active IN (1, 0)"));
        assertThat(verify(path).verdict()).isEqualTo(Verdict.UNVERIFIABLE);
        rejected(path,Cause.SCHEMA_MISMATCH);
    }

    @ParameterizedTest @ValueSource(strings={"quotedNumber","stringNumber","operator","literalCase","literalSpace","defaultString","defaultQuoted","identifierLiteral","quotedFunction","parentheses","foreignKey"})
    void s53r02TokenMeaningMustBePreserved(String mutation) throws Exception {
        Path path=Files.copy(empty,root.resolve("token-meaning.db"));
        switch (mutation) {
            case "quotedNumber" -> definition(path,"players",s->s.replace("BETWEEN 1 AND 255","BETWEEN \"1\" AND 255"));
            case "stringNumber" -> definition(path,"players",s->s.replace("BETWEEN 1 AND 255","BETWEEN '1' AND 255"));
            case "operator" -> definition(path,"players",s->s.replace("BETWEEN 1 AND 255","BETWEEN 2 AND 255"));
            case "literalCase" -> definition(path,"games",s->s.replace("'IN_PROGRESS'","'in_progress'"));
            case "literalSpace" -> definition(path,"games",s->s.replace("'IN_PROGRESS'","'IN_PROGRESS '"));
            case "defaultString" -> definition(path,"games",s->s.replace("DEFAULT 12","DEFAULT '12'"));
            case "defaultQuoted" -> definition(path,"games",s->s.replace("DEFAULT 12","DEFAULT \"12\""));
            case "identifierLiteral" -> definition(path,"players",s->s.replace("trim(player_name)","trim('player_name')"));
            case "quotedFunction" -> definition(path,"players",s->s.replace("trim(player_name)","\"trim\"(player_name)"));
            case "parentheses" -> definition(path,"players",s->s.replace("length(trim(player_name))","length('trim(player_name)')"));
            case "foreignKey" -> definition(path,"rounds",s->s.replace("ON DELETE RESTRICT","ON DELETE CASCADE"));
        }
        rejected(path,Cause.SCHEMA_MISMATCH);
    }

    @ParameterizedTest @ValueSource(strings={"\"players\"","`players`","[players]"})
    void s53r02ProvenObjectIdentifiersCanBeQuoted(String identifier) throws Exception {
        Path path=Files.copy(empty,root.resolve("quoted-identifiers.db"));
        definition(path,"players",s->s.replace("CREATE TABLE players","create /* safe */ table "+identifier));
        definition(path,"rounds",s->s.replace("REFERENCES games","REFERENCES \"games\""));
        accepted(path);
    }

    @Test void s53r02ReviewDatabasesAndActualPlayerAddAgree() throws Exception {
        // Retain the actual review artifacts, and perform writes only against new copies.
        Path review=Path.of("build/phase2-verification/step05-3-final-review/probe-run2");
        Path bad=root.resolve("review-bad.db"), good=root.resolve("review-good.db");
        if (Files.exists(review.resolve("quoted-constraint.db"))) {
            Files.copy(review.resolve("quoted-constraint.db"),bad);
            Files.copy(review.resolve("normal-control.db"),good);
        } else {
            Files.copy(empty,bad); Files.copy(empty,good);
            definition(bad,"players",s->s.replace("BETWEEN 1 AND 255","BETWEEN \"1\" AND 255"));
        }
        accepted(good);
        // Check SQL behavior even when the subsequent regression assertion fails before the fix.
        Path writeBad=Files.copy(bad,root.resolve("write-bad.db"));
        Path writeGood=Files.copy(good,root.resolve("write-good.db"));
        assertThatThrownBy(()->jp.hanaawase.Main.execute(new String[]{writeBad.toString(),"player-add","R control"}))
                .isInstanceOf(SQLException.class).hasMessageContaining("CHECK");
        jp.hanaawase.Main.execute(new String[]{writeGood.toString(),"player-add","R control"});
        rejected(bad,Cause.SCHEMA_MISMATCH);
    }

    @ParameterizedTest @ValueSource(strings={"47","49","id","month","fractionMonth","tinyFractionMonth","type","points","overflowPoints","name","image"})
    void everyMasterAttributeAndSameTotalContentMismatchIsRejected(String mutation) throws Exception {
        Path path=Files.copy(empty,root.resolve("master.db"));
        switch(mutation) {
            case "47" -> sql(path,"DELETE FROM cards WHERE card_id=48");
            case "49" -> sql(path,"PRAGMA ignore_check_constraints=ON","INSERT INTO cards VALUES(49,12,'extra','カス札',1,'cards/49.png')");
            case "id" -> sql(path,"UPDATE cards SET name=CASE card_id WHEN 3 THEN '松のカス（2）' WHEN 4 THEN '松のカス（1）' ELSE name END");
            case "month" -> sql(path,"UPDATE cards SET month=2 WHERE card_id=1");
            case "fractionMonth" -> sql(path,"UPDATE cards SET month=1.5 WHERE card_id=1");
            case "tinyFractionMonth" -> sql(path,"UPDATE cards SET month=1.0000000000000002 WHERE card_id=1");
            case "type" -> sql(path,"PRAGMA ignore_check_constraints=ON","UPDATE cards SET card_type='カス札' WHERE card_id=1");
            case "points" -> sql(path,"PRAGMA ignore_check_constraints=ON","UPDATE cards SET points=19 WHERE card_id=1");
            case "overflowPoints" -> sql(path,"PRAGMA ignore_check_constraints=ON","UPDATE cards SET points=points+4294967296 WHERE card_id=1");
            case "name" -> sql(path,"UPDATE cards SET name='different' WHERE card_id=1");
            case "image" -> sql(path,"UPDATE cards SET image_path='wrong.png' WHERE card_id=1");
        }
        rejected(path,Cause.MASTER_MISMATCH);
    }

    @ParameterizedTest @ValueSource(strings={"score","overflowScore","zeroSum","cardPoints","yakuPoints","overflowYaku","roleName","roleApplied","missingRole","missingCard","reallocated","missingResult","status","roundRange","seat","checkData","nullData"})
    void eachLogicalMutationIsIndependentlyRejected(String mutation) throws Exception {
        Path path=Files.copy(saved,root.resolve("logical.db"));
        switch(mutation) {
            case "score" -> sql(path,"UPDATE round_results SET round_score=round_score+1 WHERE game_id=1 AND player_id=1");
            case "overflowScore" -> sql(path,"UPDATE round_results SET round_score=round_score+4294967296 WHERE game_id=1 AND player_id=1");
            case "zeroSum" -> sql(path,"UPDATE round_results SET round_score=round_score+CASE player_id WHEN 1 THEN 1 WHEN 2 THEN -1 ELSE 0 END WHERE game_id=1");
            case "cardPoints" -> sql(path,"UPDATE round_results SET card_points=card_points+1 WHERE game_id=1 AND player_id=1");
            case "yakuPoints" -> sql(path,"UPDATE round_results SET yaku_points=yaku_points+20 WHERE game_id=1 AND player_id=1");
            case "overflowYaku" -> sql(path,"UPDATE round_results SET yaku_points=yaku_points+4294967296 WHERE game_id=1 AND player_id=1");
            case "roleName" -> sql(path,"UPDATE round_yaku_results SET yaku_name='wrong' WHERE rowid=(SELECT MIN(rowid) FROM round_yaku_results)");
            case "roleApplied" -> sql(path,"UPDATE round_yaku_results SET is_applied=1-is_applied WHERE rowid=(SELECT MIN(rowid) FROM round_yaku_results)");
            case "missingRole" -> sql(path,"DELETE FROM round_yaku_results WHERE rowid=(SELECT MIN(rowid) FROM round_yaku_results)");
            case "missingCard" -> sql(path,"DELETE FROM captured_cards WHERE card_id=1");
            case "reallocated" -> sql(path,"UPDATE captured_cards SET player_id=2 WHERE card_id=1");
            case "missingResult" -> sql(path,"PRAGMA foreign_keys=ON","DELETE FROM round_results WHERE game_id=1 AND player_id=1");
            case "status" -> sql(path,"UPDATE games SET status='COMPLETED' WHERE game_id=1");
            case "roundRange" -> sql(path,"INSERT INTO rounds VALUES(1,4)");
            case "seat" -> sql(path,"DELETE FROM game_players WHERE game_id=2 AND seat_no=3");
            case "checkData" -> sql(path,"PRAGMA ignore_check_constraints=ON","UPDATE players SET is_active=2 WHERE player_id=1");
            case "nullData" -> {
                definition(path,"players",s->s.replace("created_at TEXT NOT NULL","created_at TEXT"));
                sql(path,"UPDATE players SET created_at=NULL WHERE player_id=1");
                definition(path,"players",s->s.replace("created_at TEXT DEFAULT","created_at TEXT NOT NULL DEFAULT"));
            }
        }
        rejected(path,Cause.LOGICAL_INCONSISTENCY);
    }

    @Test void fkEnforcementDiffersFromPersistedFkViolations() throws Exception {
        Path path=Files.copy(saved,root.resolve("fk.db"));
        sql(path,"UPDATE captured_cards SET card_id=99 WHERE card_id=1");
        rejected(path,Cause.FOREIGN_KEY_VIOLATION);
    }

    @Test void walAndJournalStopBeforeOpeningAndPreserveSidecars() throws Exception {
        Path residual=Files.copy(empty,root.resolve("empty-sidecars.db"));
        for (String suffix : List.of("-wal","-shm","-journal")) Files.createFile(root.resolve("empty-sidecars.db"+suffix));
        accepted(residual);
        Path path=Files.copy(empty,root.resolve("wal.db"));
        sql(path,"PRAGMA journal_mode=WAL");
        rejected(path,Cause.JOURNAL_STATE); // WAL header alone must not create -wal/-shm.
        try(var writer=DriverManager.getConnection("jdbc:sqlite:"+path);var statement=writer.createStatement()) {
            statement.executeUpdate("INSERT INTO players(player_name) VALUES('wal fixture')");
            assertThat(Files.exists(root.resolve("wal.db-wal"))).isTrue();
            rejected(path,Cause.JOURNAL_STATE);
        }
        Path journal=Files.copy(empty,root.resolve("journal.db"));
        Files.writeString(root.resolve("journal.db-journal"),"recovery may be required");
        rejected(journal,Cause.JOURNAL_STATE);
    }

    @Test void transientSqliteLockIsNotCorruptionAndReleasesReadResources() throws Exception {
        try(var life=LifecycleProcessLock.acquire(home);var lock=DatabaseProcessLock.acquire(empty);
            var blocker=DriverManager.getConnection("jdbc:sqlite:"+empty);var statement=blocker.createStatement()) {
            statement.execute("BEGIN EXCLUSIVE");
            assertThat(verifier.verify(life,lock).cause()).isEqualTo(Cause.TEMPORARY_ACCESS);
            statement.execute("ROLLBACK");
            assertThat(verifier.verify(life,lock).verdict()).isEqualTo(Verdict.VALID);
        }
        accepted(empty);
    }

    @Test void evidenceBoundToOriginalLockAndFileNotReadyOrAnotherPath() throws Exception {
        ValidatedDatabase evidence;
        try(var life=LifecycleProcessLock.acquire(home);var lock=DatabaseProcessLock.acquire(saved)) {
            Result result=verifier.verify(life,lock);
            assertThat(result.verdict()).isEqualTo(Verdict.VALID); evidence=result.database();
            assertThat(evidence.path()).isEqualTo(saved.toRealPath());
            assertThat(new GameService(evidence).games()).hasSize(2);
            try(var connection=evidence.open(false);var statement=connection.createStatement()) {
                assertThatThrownBy(()->statement.execute("DELETE FROM players")).isInstanceOf(SQLException.class);
            }
        }
        assertThatThrownBy(()->evidence.open(true)).isInstanceOf(java.io.IOException.class);
        try(var life=LifecycleProcessLock.acquire(home);var lock=DatabaseProcessLock.acquire(saved)) {
            assertThatThrownBy(evidence::check).isInstanceOf(java.io.IOException.class);
            var next=verifier.verify(life,lock).database();
            Path replacement=Files.copy(empty,root.resolve("replacement.db"));
            Files.move(replacement,saved,StandardCopyOption.REPLACE_EXISTING);
            assertThatThrownBy(next::check).isInstanceOf(java.io.IOException.class);
        }
        assertThat(verifier.verify(null,null).cause()).isEqualTo(Cause.LOCK_REQUIRED);
    }
}
