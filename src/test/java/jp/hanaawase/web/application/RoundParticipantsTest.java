package jp.hanaawase.web.application;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import jp.hanaawase.io.RoundJsonReader;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.GameSnapshot;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.web.lifecycle.ApplicationLifecycle;
import jp.hanaawase.web.lifecycle.ReadinessGuard;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.mock.web.MockHttpSession;

import static jp.hanaawase.web.application.InputModels.*;
import static jp.hanaawase.web.application.UpdateCoordinator.*;
import static org.assertj.core.api.Assertions.*;

class RoundParticipantsTest {
    @TempDir Path root;
    private static final List<Long> ABC = List.of(1L, 2L, 3L);
    private final RoundDraftService service = new RoundDraftService(Clock.systemUTC());
    private final Caller owner = caller(new MockHttpSession());
    private ApplicationLifecycle lifecycle;
    private Path path;
    private byte[] before;
    private CardInputService input;
    private UUID id;

    private void waiting(int number, boolean gap) throws Exception {
        path = root.resolve("test.db");
        var db = SqliteDatabase.initialize(path, Path.of("."));
        var cli = new GameService(path);
        for (var name : List.of("甲", "乙", "丙", "乙", "別試合")) cli.registerPlayer(name);
        cli.startGame(6, ABC);
        cli.registerSubstitute(1, 2, 4);
        cli.startGame(3, List.of(1L, 5L, 3L));
        if (gap) cli.saveRound(RoundJsonReader.read(Path.of("examples/round-1.json")), false);
        // Version 1 fixture: no appearances for inactive member 4. Copy Q to round 3
        // to leave rounds 2 and 4 missing without deleting any rows.
        var base = db.transaction(true, c -> {
            try (var s = c.createStatement()) {
                s.executeUpdate("UPDATE players SET player_name='現在名', is_active=0 WHERE player_id=4");
                if (gap) {
                    s.executeUpdate("INSERT INTO rounds VALUES(1,3)");
                    for (String spec : List.of("round_results player_id,seat_no,card_points,yaku_points,round_score",
                            "captured_cards player_id,card_id", "round_yaku_results player_id,yaku_code,yaku_name,yaku_points,is_applied")) {
                        var parts = spec.split(" ");
                        s.executeUpdate("INSERT INTO " + parts[0] + " SELECT game_id,3," + parts[1]
                                + " FROM " + parts[0] + " WHERE game_id=1 AND round_no=1");
                    }
                }
            }
            return new BaseSnapshot(GameSnapshot.fingerprint(c, 1));
        });
        before = Files.readAllBytes(path);
        lifecycle = new ApplicationLifecycle(Files.createDirectory(root.resolve("home")), path.toString());
        lifecycle.prepareInternalUsage();
        input = new CardInputService(new ReadinessGuard(lifecycle, service.coordinator()), service, new DefaultResourceLoader());
        service.coordinator().start(owner);
        var action = service.prepareAction(owner, Action.RESUME_GAME, Target.game(1));
        var seed = new DraftSeed(1, number, 6, new Input(ABC, List.of(), List.of(), null, Stage.NEW, null, false),
                base, new ReturnContext(Screen.S01, null, null, null, 0));
        id = service.submit(owner, action, Action.RESUME_GAME, null, new byte[0], command ->
                new Completion<>(CompletionKind.SUCCESS, service.drafts().createNew(command.update(), () -> seed))).value();
    }

    @AfterEach void close() throws Exception {
        if (lifecycle != null) lifecycle.close();
        if (before != null) assertThat(Files.readAllBytes(path)).isEqualTo(before);
    }

    private FormStore.Form form() { return service.prepareForm(owner, id); }

    @Test void noPredecessorRequiresExplicitSelectionAndInactiveMemberKeepsFixedName() throws Exception {
        waiting(1, false);
        var beforeGet = service.view(owner);
        var page = input.participants(owner, id);
        assertThat(service.view(owner)).isEqualTo(beforeGet);
        assertThat(page.candidate(1)).isEqualTo(1L);
        assertThat(page.candidate(2)).isNull();
        assertThat(page.candidate(3)).isEqualTo(3L);
        assertThat(page.inactive()).containsExactly(4L);
        assertThat(page.options(2)).extracting("playerId", "nameAtGame")
                .containsExactly(tuple(2L, "乙"), tuple(4L, "乙"));
        assertThat(input.confirmParticipants(owner, form(), List.of(1L, 0L, 3L))).isFalse();
        assertThat(input.confirmParticipants(owner, form(), List.of(1L, 4L, 3L))).isTrue();
        var board = input.board(owner, id, "a");
        assertThat(board.seats().get(1).nameAtGame()).isEqualTo("乙");
        assertThat(board.draft().data().input().playersBySeat()).containsExactly(1L, 4L, 3L);
        assertThat(board.draft().data().baseSnapshot()).isEqualTo(page.draft().data().baseSnapshot());
        assertThatThrownBy(() -> input.confirmParticipants(owner, form(), ABC)).isInstanceOf(UpdateRejectedException.class);
    }

    @Test void gapRequiresCurrentOwnerTargetAndThreeDistinctMembersEvenForUnchangedCandidates() throws Exception {
        waiting(2, true);
        var page = input.participants(owner, id);
        assertThat(page.dealer()).isEqualTo("B");
        assertThat(page.candidate(2)).isEqualTo(2L);
        var first = form();
        var state = service.view(owner);
        for (var target : List.of(Target.round(1, 3), Target.round(2, 2)))
            assertThatThrownBy(() -> input.confirmParticipants(owner,
                    new FormStore.Form(id, first.kind(), target, first.version()), ABC))
                    .isInstanceOf(UpdateRejectedException.class);
        assertThatThrownBy(() -> input.confirmParticipants(caller(new MockHttpSession()), first, ABC))
                .isInstanceOf(UpdateRejectedException.class);
        assertThat(service.view(owner)).isEqualTo(state);
        for (var ids : List.of(List.of(1L, 99L, 3L), List.of(1L, 5L, 3L), List.of(1L, 3L, 3L),
                List.of(4L, 2L, 3L), List.of(2L, 1L, 3L), List.of(1L, 2L))) {
            assertThat(input.confirmParticipants(owner, form(), ids)).isFalse();
            assertThat(service.view(owner).inputs().fresh().data()).isEqualTo(page.draft().data());
            assertThatThrownBy(() -> input.select(owner, form(), "a", "b", List.of())).isInstanceOf(UpdateRejectedException.class);
        }
        assertThatThrownBy(() -> input.confirmParticipants(owner, first, ABC)).isInstanceOf(UpdateRejectedException.class);
        assertThat(input.confirmParticipants(owner, form(), ABC)).isTrue();
        assertThat(input.board(owner, id, "a").savedRounds()).isEqualTo(2);
    }

    @Test void latestMissingNumberMustMatchEvenWhenPostedTargetMatchesDraft() throws Exception {
        waiting(3, true);
        var state = service.view(owner);
        assertThatThrownBy(() -> input.participants(owner, id)).isInstanceOf(UpdateRejectedException.class);
        assertThatThrownBy(() -> input.confirmParticipants(owner, form(), ABC)).isInstanceOf(UpdateRejectedException.class);
        assertThat(service.view(owner)).isEqualTo(state);
    }
}
