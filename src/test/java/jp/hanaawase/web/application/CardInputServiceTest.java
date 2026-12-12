package jp.hanaawase.web.application;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.web.lifecycle.ApplicationLifecycle;
import jp.hanaawase.web.lifecycle.ReadinessGuard;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.web.server.ResponseStatusException;

import static jp.hanaawase.web.application.InputModels.*;
import static jp.hanaawase.web.application.UpdateCoordinator.*;
import static jp.hanaawase.web.application.UpdateRejectedException.Reason.*;
import static org.assertj.core.api.Assertions.*;

class CardInputServiceTest {
    @TempDir Path root;
    private Instant now = Instant.EPOCH;
    private final Clock clock = new Clock() {
        @Override public Instant instant() { return now; }
        @Override public java.time.ZoneId getZone() { return java.time.ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return Clock.fixed(now, zone); }
    };
    private final Caller owner = caller(new MockHttpSession());
    private final List<Long> players = List.of(3L, 1L, 2L);
    private RoundDraftService rounds;
    private ReadinessGuard guard;
    private ApplicationLifecycle life;
    private Path path;
    private CardInputService input;
    private UUID id;
    private byte[] before;

    @BeforeEach void setup() throws Exception {
        rounds = new RoundDraftService(clock);
        path = root.resolve("test.db");
        SqliteDatabase.initialize(path, Path.of("."));
        var cli = new GameService(path);
        for (String name : List.of("甲", "乙", "丙")) cli.registerPlayer(name);
        life = new ApplicationLifecycle(Files.createDirectory(root.resolve("home")), path.toString());
        life.prepareInternalUsage();
        guard = new ReadinessGuard(life, rounds.coordinator());
        input = new CardInputService(guard, rounds, new DefaultResourceLoader());
        rounds.coordinator().start(owner);
        var setup = rounds.prepareSetup(owner);
        var selected = new GameSetupInput(players, 6);
        var start = rounds.prepareSetupCommand(owner, setup, selected, Action.START_GAME, setup.target());
        new GameSetupService(guard, rounds).execute(owner, new GameSetupService.Request(setup.id(), start.form(),
                Action.START_GAME, start.value(), selected, "", null, false));
        id = rounds.view(owner).inputs().fresh().id();
        before = Files.readAllBytes(path);
    }

    @AfterEach void close() throws Exception {
        if (life != null) life.close();
        if (before != null) assertThat(Files.readAllBytes(path)).isEqualTo(before);
    }

    private DraftView current() {
        var snapshot = rounds.view(owner).inputs();
        return snapshot.edit() == null ? snapshot.fresh() : snapshot.edit();
    }

    private FormStore.Form form() { return rounds.prepareForm(owner, id); }

    private void edit() {
        var origin = current();
        var open = rounds.prepareAction(owner, Action.START_EDIT, Target.round(1, 2));
        id = rounds.submit(owner, open, Action.START_EDIT, null, new byte[0], command ->
                new Completion<>(CompletionKind.SUCCESS, rounds.drafts().createEdit(command.update(),
                        new DraftRef(origin.id(), origin.revision()), () -> new DraftSeed(1, 2, 6, origin.data().input(),
                                origin.data().baseSnapshot(), origin.data().returnContext())))).value();
    }

    private CardInputService.Result move(String from, String to, String... ids) throws Exception {
        return input.select(owner, form(), from, to, List.of(ids));
    }

    @ParameterizedTest @EnumSource(Mode.class)
    void sharedInputAndBacktracking(Mode mode) throws Exception {
        var fresh = current();
        if (mode == Mode.EDIT) {
            edit();
            assertThatThrownBy(() -> move("a", "setup", "1")).isInstanceOf(UpdateRejectedException.class);
            var origin = rounds.prepareForm(owner, fresh.id());
            assertThatThrownBy(() -> input.select(owner, origin, "a", "b", List.of()))
                    .isInstanceOf(UpdateRejectedException.class);
        } else {
            assertThat(move("a", "setup", "1").destination()).isEqualTo("setup");
            assertThat(current().data().input().pendingACardIds()).containsExactly(1);
        }
        var board = input.board(owner, id, "a");
        assertThat(board.dealer()).isEqualTo(mode == Mode.NEW ? "A" : "B");
        assertThat(board.seats()).extracting("nameAtGame").containsExactly("丙", "甲", "乙");
        assertThat(board.months()).hasSize(12).allSatisfy(m -> assertThat(m.cards()).hasSize(4));
        assertThat(move("a", "b", "1", "5").destination()).isEqualTo("a");
        assertThat(input.board(owner, id, "a").months().stream().filter(CardInputService.Month::odd))
                .extracting(CardInputService.Month::number).containsExactly(1, 2);
        assertThat(move("a", "b", "1", "2").destination()).isEqualTo("b");
        assertThat(input.board(owner, id, "b").unavailable()).containsExactly(1, 2);
        for (var ids : List.of(List.of("1","3"), List.of("5","5"), List.of("49"), List.of("6.0"))) {
            var old = current();
            assertThat(input.select(owner, form(), "b", "c", ids).error()).contains("E04");
            assertThat(current().data()).isEqualTo(old.data());
        }
        assertThat(move("b", "c", "5", "6", "7").destination()).isEqualTo("b");
        assertThatThrownBy(() -> input.board(owner, id, "c")).isInstanceOf(UpdateRejectedException.class);
        assertThat(move("b", "a", "5", "6", "7").destination()).isEqualTo("a");
        assertThat(move("a", "b", "5", "6").destination()).isEqualTo("a");
        assertThat(input.board(owner, id, "a").needsApproval()).isTrue();
        assertThatThrownBy(() -> move("b", "c")).isInstanceOf(UpdateRejectedException.class);
        assertThat(move("a", "b", "2", "1").destination()).isEqualTo("b");
        assertThat(input.board(owner, id, "b").selected()).containsExactly(5, 6, 7);
        assertThat(move("b", "c", "5", "6").destination()).isEqualTo("c");
        var c = input.board(owner, id, "c");
        assertThat(c.selected()).hasSize(44).doesNotContain(1, 2, 5, 6);
        assertThat(c.draft().data().input().stage()).isEqualTo(Stage.B_VALID);
        assertThat(c.draft().data().input().confirmedRevision()).isNull();
        assertThat(move("a", "b", "7", "8").destination()).isEqualTo("a");
        assertThatThrownBy(() -> input.board(owner, id, "c")).isInstanceOf(UpdateRejectedException.class);
        assertThat(current().data().input().bCardIds()).containsExactly(5, 6);
        assertThat(move("a", "b", "2", "1").destination()).isEqualTo("b");
        assertThat(input.board(owner, id, "c").selected()).isEqualTo(c.selected());
        assertThat(current().data().baseSnapshot()).isEqualTo(fresh.data().baseSnapshot());
        if (mode == Mode.EDIT) assertThat(rounds.view(owner).inputs().fresh()).isEqualTo(fresh);
    }

    @Test void noSkippingStageReplayCrossSessionOrRenewalByGet() throws Exception {
        var start = form();
        var other = caller(new MockHttpSession());
        assertThatThrownBy(() -> input.select(other, start, "a", "b", List.of())).isInstanceOf(UpdateRejectedException.class);
        assertThatThrownBy(() -> input.board(other, id, "a")).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> input.board(owner, id, "b")).isInstanceOf(UpdateRejectedException.class);
        assertThatThrownBy(() -> move("b", "c")).isInstanceOf(UpdateRejectedException.class);
        assertThatThrownBy(() -> move("a", "c")).isInstanceOf(ResponseStatusException.class);
        assertThat(form()).isEqualTo(start);
        var issued = rounds.issue(owner, start, Action.SAVE_NEW);
        assertThat(move("a", "b").destination()).isEqualTo("b");
        assertThat(rounds.view(owner).inputs().unaccepted()).isEmpty();
        assertThatThrownBy(() -> rounds.cancelUnaccepted(owner, issued)).isInstanceOf(UpdateRejectedException.class);
        var valid = form();
        var now = valid.version();
        for (var wrong : List.of(start.version(), new Version(now.bootId(), now.generation(), now.revision() - 1),
                new Version(now.bootId(), now.generation() - 1, now.revision()),
                new Version(UUID.randomUUID(), now.generation(), now.revision()))) {
            var stale = new FormStore.Form(id, valid.kind(), valid.target(), wrong);
            assertThatThrownBy(() -> input.select(owner, stale, "b", "c", List.of())).isInstanceOf(UpdateRejectedException.class);
        }
        this.now = Instant.EPOCH.plusSeconds(1799);
        assertThat(input.board(owner, id, "b").operation().lastUsedAt()).isEqualTo(Instant.EPOCH);
        assertThat(form()).isEqualTo(valid);
        this.now = Instant.EPOCH.plusSeconds(1800);
        assertThatThrownBy(() -> input.board(owner, id, "b")).isInstanceOf(UpdateRejectedException.class);
        assertThatThrownBy(() -> input.select(owner, valid, "b", "c", List.of()))
                .isInstanceOfSatisfying(UpdateRejectedException.class, e -> assertThat(e.reasonCode()).isEqualTo(EXPIRED));
        assertThat(rounds.view(owner).inputs().fresh()).isNull();
    }

    @Test void confirmationAndSeatMembershipCannotBeBypassed() throws Exception {
        for (var bad : List.of(new Input(players, List.of(), List.of(), null, Stage.NEW, null, false),
                new Input(players.reversed(), List.of(), List.of(), null, Stage.NEW, null, true))) {
            rounds.submit(owner, form(), Action.UPDATE_INPUT, null, new byte[0], command -> {
                rounds.drafts().retainInput(command.update(), id, bad);
                return new Completion<>(CompletionKind.SUCCESS, null);
            });
            var initial = current();
            for (String page : List.of("a","b","c"))
                assertThatThrownBy(() -> input.board(owner, id, page)).isInstanceOf(UpdateRejectedException.class);
            assertThatThrownBy(() -> move("a", "b")).isInstanceOf(UpdateRejectedException.class);
            assertThat(current()).isEqualTo(initial);
        }
    }

    @Test void missingAndCorruptPackagedImageBlockBothReadAndPost() throws Exception {
        for (Mode mode : Mode.values()) {
            if (mode == Mode.EDIT) edit();
            for (boolean corrupt : List.of(false, true)) {
                var file = root.resolve(mode + "-images-" + corrupt + ".jar");
                try (var jar = new JarOutputStream(Files.newOutputStream(file))) {
                    if (corrupt) {
                        jar.putNextEntry(new JarEntry("static/img/cards/01.png"));
                        jar.write(new byte[]{1, 2, 3});
                        jar.closeEntry();
                    }
                    for (int id = 2; id <= 48; id++) {
                        var path = "img/cards/%02d.png".formatted(id);
                        jar.putNextEntry(new JarEntry("static/" + path));
                        Files.copy(Path.of(path), jar);
                        jar.closeEntry();
                    }
                }
                try (var loader = new URLClassLoader(new URL[]{file.toUri().toURL()}, null)) {
                    var broken = new CardInputService(guard, rounds, new DefaultResourceLoader(loader));
                    var old = current();
                    assertThatThrownBy(() -> broken.board(owner, id, "a")).isInstanceOf(ResponseStatusException.class)
                            .hasMessageContainingAll("E06", "松に鶴", "札ID 1", "再取得");
                    assertThatThrownBy(() -> broken.select(owner, form(), "a", "b", List.of()))
                            .isInstanceOf(ResponseStatusException.class).hasMessageContaining("E06");
                    assertThat(current()).isEqualTo(old);
                }
            }
        }
    }
}
