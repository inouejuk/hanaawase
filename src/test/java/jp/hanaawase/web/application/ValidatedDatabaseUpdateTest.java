package jp.hanaawase.web.application;

import java.nio.file.*;
import java.time.Clock;
import java.util.concurrent.atomic.AtomicInteger;
import jp.hanaawase.persistence.*;
import jp.hanaawase.lifecycle.*;
import jp.hanaawase.io.CsvCardMasterReader;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import static jp.hanaawase.web.application.InputModels.*;
import static jp.hanaawase.web.application.OperationStore.State.*;
import static org.assertj.core.api.Assertions.*;

class ValidatedDatabaseUpdateTest {
    @Test void validatedFixedDatabaseCommitReplayAndExpiredLockConnectToExistingCoordinator() throws Exception {
        Path parent=Path.of("build/phase2-verification/step05-3-B/update").toAbsolutePath();
        Files.createDirectories(parent);
        Path root=Files.createTempDirectory(parent,"run-");
        Path home=Files.createDirectory(root.resolve("home")), path=root.resolve("validated.db");
        SqliteDatabase.initialize(path,Path.of("."));
        new GameService(path).registerPlayer("before");
        var verifier=new DatabaseVerifier(Files.readString(Path.of("hanafuda_cards.sql")),
                Files.readString(Path.of("db/migrations/001_add_game_tables.sql")),CsvCardMasterReader.read(Path.of("hanafuda_cards.csv")));
        var service=new RoundDraftService(Clock.systemUTC());
        var owner=UpdateCoordinator.caller(new MockHttpSession());
        service.coordinator().start(owner);
        AtomicInteger calls=new AtomicInteger();
        ValidatedDatabase evidence;
        try(var life=LifecycleProcessLock.acquire(home);var lock=DatabaseProcessLock.acquire(path)) {
            var validation=verifier.verify(life,lock);
            assertThat(validation.verdict()).isEqualTo(DatabaseVerifier.Verdict.VALID);
            evidence=validation.database();
            var form=service.prepareAction(owner,Action.RENAME_PLAYER,Target.player(1));
            var token=service.issue(owner,form,Action.RENAME_PLAYER);
            var plan=plan(service,evidence,calls);
            var first=service.updateDatabase(owner,form,Action.RENAME_PLAYER,token.value(),new byte[]{1},plan);
            assertThat(first.state()).isEqualTo(COMMITTED);
            assertThat(service.updateDatabase(owner,form,Action.RENAME_PLAYER,token.value(),new byte[]{1},plan)).isEqualTo(first);
            assertThat(calls).hasValue(1);
            assertThat(new GameService(evidence).players(true).getFirst().name()).isEqualTo("after");
        }
        var form=service.prepareAction(owner,Action.RENAME_PLAYER,Target.player(1));
        var token=service.issue(owner,form,Action.RENAME_PLAYER);
        var rejected=service.updateDatabase(owner,form,Action.RENAME_PLAYER,token.value(),new byte[]{2},plan(service,evidence,calls));
        assertThat(rejected.state()).isEqualTo(REJECTED_BEFORE_EXECUTION);
        assertThat(calls).hasValue(1);
        assertThat(service.view(owner).operation().recoveryRequired()).isFalse();
    }
    private DatabaseUpdate<String> plan(RoundDraftService service, ValidatedDatabase evidence, AtomicInteger calls) {
        return new DatabaseUpdate<>(()->{},()->true,new JdbcUpdateTransaction(service.coordinator(),evidence),connection->{
            calls.incrementAndGet();
            try(var statement=connection.createStatement()) { statement.executeUpdate("UPDATE players SET player_name='after' WHERE player_id=1"); }
            return "1";
        },id->new OperationStore.Result(id,new ReturnContext(Screen.S01,null,null,null,0)),(update,value)->{});
    }
}
