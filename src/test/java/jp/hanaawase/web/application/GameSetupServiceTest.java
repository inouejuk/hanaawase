package jp.hanaawase.web.application;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import jp.hanaawase.persistence.DatabaseVerifier;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.GameSnapshot;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.web.lifecycle.ApplicationLifecycle;
import jp.hanaawase.web.lifecycle.ReadinessGuard;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpSession;

import static jp.hanaawase.web.application.InputModels.*;
import static jp.hanaawase.web.application.OperationStore.State.*;
import static org.assertj.core.api.Assertions.*;

class GameSetupServiceTest {
    @TempDir Path root;
    final RoundDraftService service = new RoundDraftService(Clock.systemUTC());
    final UpdateCoordinator.Caller owner = UpdateCoordinator.caller(new MockHttpSession());
    final List<Long> seats = List.of(3L, 1L, 2L);
    ApplicationLifecycle life;
    GameSetupService setup;
    SqliteDatabase fixture;
    Path path;

    @BeforeEach void prepare() throws Exception {
        path = root.resolve("fixture.db");
        fixture = SqliteDatabase.initialize(path, Path.of("."));
        var cli = new GameService(path);
        for (String name : List.of("同名", "同名", "三", "四")) cli.registerPlayer(name);
        life = new ApplicationLifecycle(Files.createDirectory(root.resolve("home")), path.toString());
        life.prepareInternalUsage();
        setup = new GameSetupService(new ReadinessGuard(life, service.coordinator()), service);
        service.coordinator().start(owner);
    }
    @AfterEach void close() throws Exception { life.close(); }

    GameSetupService.Request command(Action action, List<Long> ids, int rounds, Long person, String name) {
        var form = service.prepareSetup(owner);
        var input = GameSetupService.selection(ids, rounds);
        var token = service.prepareSetupCommand(owner, form, input, action, person == null ? form.target() : Target.player(person));
        var fresh = service.view(owner).inputs().fresh();
        var previous = fresh == null ? null : new DraftRef(fresh.id(), fresh.revision());
        return new GameSetupService.Request(form.id(), token.form(), action, token.value(), input, name, previous, previous != null);
    }

    @ParameterizedTest @ValueSource(ints={3,6,9,12})
    void startBindsSeatsSnapshotAndReplay(int rounds) throws Exception {
        var request = command(Action.START_GAME, seats, rounds, null, "");
        var first = setup.execute(owner, request);
        assertThat(first.operation().state()).isEqualTo(COMMITTED);
        var fresh = service.view(owner).inputs().fresh();
        assertThat(fresh.data().roundNo()).isOne();
        assertThat(fresh.data().input().playersBySeat()).isEqualTo(seats);
        assertThat(fresh.data().input().participantsConfirmed()).isTrue();
        String expected = fixture.transaction(false, c -> GameSnapshot.fingerprint(c, 1));
        assertThat(fresh.data().baseSnapshot().fingerprint()).isEqualTo(expected);
        assertThat(setup.execute(owner, request).operation()).isEqualTo(first.operation());
        assertThat(service.view(owner).inputs().fresh()).isEqualTo(fresh);
        life.close();
        var game = new GameService(path).game(1);
        assertThat(game.totalRounds()).isEqualTo(rounds);
        assertThat(game.nextDealer().seatNo()).isOne();
        assertThat(game.participants()).extracting("playerId").containsExactly(3L,1L,2L);
        assertThat(new GameService(path).games()).hasSize(1);
    }

    @Test void failureDuringThirdMembershipRollsBackWholeReplacement() throws Exception {
        setup.execute(owner, command(Action.START_GAME, seats, 3, null, ""));
        var original = service.view(owner).inputs().fresh();
        fixture.transaction(true, c -> {
            try (var s = c.createStatement()) {
                s.execute("CREATE TRIGGER fail_last BEFORE INSERT ON game_players WHEN NEW.seat_no=3 BEGIN SELECT RAISE(ABORT,'fixture'); END");
            }
            return null;
        });
        var request = command(Action.START_GAME, seats.reversed(), 9, null, "");
        assertThat(setup.execute(owner, request).operation().state()).isEqualTo(ROLLED_BACK);
        assertThat(service.view(owner).inputs().fresh()).isEqualTo(original);
        assertThat(service.view(owner).inputs().setup().input()).isEqualTo(request.input());
        assertThatThrownBy(() -> setup.execute(owner, request)).isInstanceOf(UpdateRejectedException.class);
        assertThat(new GameService(path).games()).hasSize(1);
    }

    @Test void multipleMembershipsProtectZeroAppearancePlayersAndPreserveSelections() throws Exception {
        setup.execute(owner, command(Action.START_GAME, seats, 3, null, ""));
        setup.execute(owner, command(Action.START_GAME, seats.reversed(), 6, null, ""));
        for (var action : List.of(Action.RENAME_PLAYER, Action.DEACTIVATE_PLAYER)) {
            var request = command(action, seats, 9, 1L, "新");
            var reply = setup.execute(owner, request);
            assertThat(reply.operation().state()).isEqualTo(ROLLED_BACK);
            assertThat(reply.http().value()).isEqualTo(409);
            assertThat(reply.message()).contains("[1, 2]");
            assertThat(service.view(owner).inputs().setup().input()).isEqualTo(request.input());
        }
        assertThat(setup.players(true).getFirst().games()).containsExactly(1L, 2L);
        var selected = List.of(3L,4L,1L);
        setup.execute(owner, command(Action.DEACTIVATE_PLAYER, selected, 9, 4L, ""));
        assertThat(service.view(owner).inputs().setup().input()).isEqualTo(new GameSetupInput(List.of(3L,1L),9));
        assertThat(setup.players(false)).hasSize(3);
        assertThat(setup.players(true)).hasSize(4);
        for (var action : List.of(Action.RENAME_PLAYER, Action.DEACTIVATE_PLAYER))
            assertThat(setup.execute(owner, command(action, seats, 9, 4L, "失敗")).operation().state()).isEqualTo(ROLLED_BACK);
        assertThat(setup.execute(owner, command(Action.START_GAME, selected, 9, null, "")).operation().state()).isEqualTo(ROLLED_BACK);
    }

    @ParameterizedTest @ValueSource(booleans={true,false})
    void unknownAndCommittedReflectionFailureFreezeOriginalNew(boolean unknown) throws Exception {
        setup.execute(owner, command(Action.START_GAME, seats, 3, null, ""));
        var original = service.view(owner).inputs().fresh();
        if (unknown) {
            // SQLite rolls back internally. The coordinator cannot independently confirm ROLLBACK.
            fixture.transaction(true, c -> {
                try (var statement = c.createStatement()) {
                    statement.execute("CREATE TRIGGER uncertain BEFORE INSERT ON game_players BEGIN SELECT RAISE(ROLLBACK,'fixture'); END");
                }
                return null;
            });
        } else {
            setup = new GameSetupService(new ReadinessGuard(life, service.coordinator()), service) {
                @Override void reflect(UpdateCoordinator.AcceptedUpdate update, Request request, Changed change) {
                    throw new IllegalStateException("post-commit fixture");
                }
            };
        }
        var request = command(Action.START_GAME, seats, 6, null, "");
        var inquiry = service.view(owner).inputs().unaccepted().getFirst().inquiryId();
        assertThatThrownBy(() -> setup.execute(owner, request)).isInstanceOf(RuntimeException.class);
        var record = service.status(owner, inquiry);
        assertThat(record.state()).isEqualTo(unknown ? UNKNOWN : COMMITTED);
        assertThat(record.recoveryRequired()).isTrue();
        assertThat(service.view(owner).inputs().fresh()).isEqualTo(original);
        assertThatThrownBy(() -> setup.execute(owner, request)).isInstanceOf(UpdateRejectedException.class);
        assertThatThrownBy(() -> service.prepareSetup(owner)).isInstanceOf(UpdateRejectedException.class);
        assertThat(new GameService(path).games()).hasSize(unknown ? 1 : 2);
        life.close();
        if (unknown) {
            // The injection itself is an extra schema object. Prove that startup rejects
            // it without modifying the file, then retire only our test trigger.
            byte[] injected = Files.readAllBytes(path);
            try (var blocked = new ApplicationLifecycle(root.resolve("home"), path.toString())) {
                blocked.start();
                assertThat(blocked.cause()).isEqualTo(DatabaseVerifier.Cause.SCHEMA_MISMATCH);
                assertThat(blocked.internalUsageReady()).isFalse();
            }
            assertThat(Files.readAllBytes(path)).isEqualTo(injected);
            String originalGame = fixture.transaction(true, c -> {
                try (var statement = c.createStatement()) {
                    statement.execute("DROP TRIGGER uncertain");
                }
                return GameSnapshot.fingerprint(c, 1);
            });
            assertThat(originalGame).isEqualTo(original.data().baseSnapshot().fingerprint());
        }
        byte[] saved = Files.readAllBytes(path);
        try (var restarted = new ApplicationLifecycle(root.resolve("home"), path.toString())) {
            restarted.prepareInternalUsage();
            var session = new RoundDraftService(Clock.systemUTC());
            var ready = new ReadinessGuard(restarted, session.coordinator());
            assertThat(ready.isReady()).isTrue();
            var list = ready.withDatabase(db -> new GameService(db).games());
            assertThat(list).hasSize(unknown ? 1 : 2);
            if (!unknown) {
                var added = ready.withDatabase(db -> new GameService(db).game(2));
                assertThat(added.totalRounds()).isEqualTo(6);
                assertThat(added.nextRoundNo()).isOne();
                assertThat(added.participants()).extracting("playerId").containsExactly(3L, 1L, 2L);
            }
        }
        assertThat(Files.readAllBytes(path)).isEqualTo(saved);
    }

    @Test void replacementRequiresMatchingNewAndApprovalAndRejectsEdit() throws Exception {
        setup.execute(owner, command(Action.START_GAME, seats, 3, null, ""));
        var req = command(Action.START_GAME, seats.reversed(), 9, null, "");
        for (var rejected : List.of(
                new GameSetupService.Request(req.setupId(), req.form(), req.action(), req.token(), req.input(), "", req.previous(), false),
                new GameSetupService.Request(req.setupId(), req.form(), req.action(), req.token(), req.input(), "",
                        new DraftRef(UUID.randomUUID(),0), true))) {
            assertThatThrownBy(() -> setup.execute(owner, rejected)).isInstanceOf(UpdateRejectedException.class);
        }
        var original = service.view(owner).inputs().fresh();
        var edit = service.prepareAction(owner, Action.START_EDIT, Target.game(1));
        service.submit(owner, edit, Action.START_EDIT, null, new byte[0], cmd -> new UpdateCoordinator.Completion<>(
                UpdateCoordinator.CompletionKind.SUCCESS, service.drafts().createEdit(cmd.update(), req.previous(), original::data)));
        assertThatThrownBy(() -> setup.execute(owner, req)).isInstanceOf(UpdateRejectedException.class);
        assertThatThrownBy(() -> service.prepareSetup(owner)).isInstanceOf(UpdateRejectedException.class);
        assertThat(new GameService(path).games()).hasSize(1);
    }

    @Test void selectedPlayerSurvivesRenameRejectionAndDatabaseFailure() throws Exception {
        for (String name : List.of("改", "同名")) {
            var registration = command(Action.REGISTER_PLAYER, seats, 9, null, name);
            assertThat(setup.execute(owner, registration).operation().state()).isEqualTo(COMMITTED);
            assertThat(setup.players(false).getLast().player().name()).isEqualTo(name);
            assertThat(service.view(owner).inputs().setup().input()).isEqualTo(registration.input());
        }
        var rename = command(Action.RENAME_PLAYER, seats, 9, 1L, "新");
        assertThat(setup.execute(owner, rename).operation().state()).isEqualTo(COMMITTED);
        assertThat(setup.players(false).getFirst().player().name()).isEqualTo("新");
        assertThat(service.view(owner).inputs().setup().input()).isEqualTo(rename.input());
        assertThat(setup.execute(owner, command(Action.RENAME_PLAYER, seats, 9, 1L, " ")).http().value()).isEqualTo(400);
        assertThat(service.view(owner).inputs().setup().input()).isEqualTo(rename.input());
        assertThat(setup.execute(owner, command(Action.RENAME_PLAYER, seats, 9, 99L, "別")).http().value()).isEqualTo(404);
        assertThat(service.view(owner).inputs().setup().input()).isEqualTo(rename.input());
        fixture.transaction(true, c -> {
            try (var s = c.createStatement()) {
                s.execute("CREATE TRIGGER stop_rename AFTER UPDATE ON players BEGIN SELECT RAISE(ABORT,'fixture'); END");
            }
            return null;
        });
        var before = Files.readAllBytes(path);
        var fail = command(Action.RENAME_PLAYER, seats, 9, 1L, "失敗");
        assertThat(setup.execute(owner, fail).operation().state()).isEqualTo(ROLLED_BACK);
        assertThat(service.view(owner).inputs().setup().input()).isEqualTo(rename.input());
        assertThat(Files.readAllBytes(path)).isEqualTo(before);
        assertThat(setup.players(false).getFirst().player().name()).isEqualTo("新");
    }

    @Test void failedReadCannotProduceEmptyDirectory() throws Exception {
        fixture.transaction(true, connection -> {
            try (var statement = connection.createStatement()) {
                statement.execute("ALTER TABLE round_results RENAME TO inaccessible_results");
            }
            return null;
        });
        assertThatThrownBy(() -> setup.players(false)).isInstanceOf(java.sql.SQLException.class);
        var controller = new jp.hanaawase.web.controller.GameSetupController(service,
                new ReadinessGuard(life, service.coordinator()), setup);
        var failure = controller.index(new MockHttpSession(), true, false);
        assertThat(failure.getStatus().value()).isEqualTo(503);
        assertThat(failure.getModel()).containsEntry("listRetry", "/?includeInactive=true").doesNotContainKey("players");
    }

    @Test void inputBoundariesAndStaleOrAlienForms() throws Exception {
        for (String name : List.of("", " ", "名".repeat(256), "x\0y")) {
            var result = setup.execute(owner, command(Action.REGISTER_PLAYER, seats, 9, null, name));
            assertThat(result.operation().state()).isEqualTo(REJECTED_BEFORE_EXECUTION);
            assertThat(service.view(owner).inputs().setup().input().selectedPlayerIds()).isEqualTo(seats);
        }
        String name = "𠮷".repeat(255);
        var request = command(Action.REGISTER_PLAYER, seats, 9, null, " " + name + " ");
        assertThatThrownBy(() -> setup.execute(UpdateCoordinator.caller(new MockHttpSession()), request))
                .isInstanceOf(UpdateRejectedException.class);
        assertThat(setup.execute(owner, request).operation().state()).isEqualTo(COMMITTED);
        assertThat(setup.players(false).getLast().player().name()).isEqualTo(name);
        for (var ids : List.of(List.of(1L,2L,3L,4L), List.of(1L,1L,3L)))
            assertThatThrownBy(() -> GameSetupService.selection(ids, 3)).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThatThrownBy(() -> GameSetupService.selection(seats, 4)).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        var old = command(Action.START_GAME, seats, 6, null, "");
        var shortList = command(Action.START_GAME, List.of(1L,2L), 9, null, "");
        assertThatThrownBy(() -> setup.execute(owner, old)).isInstanceOf(UpdateRejectedException.class);
        assertThat(setup.execute(owner, shortList).operation().state()).isEqualTo(REJECTED_BEFORE_EXECUTION);
        assertThat(setup.execute(owner, command(Action.START_GAME, List.of(1L,2L,99L), 3, null, "")).operation().state()).isEqualTo(ROLLED_BACK);
    }
}
