package jp.hanaawase.web.lifecycle;

import java.io.IOException;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import jp.hanaawase.lifecycle.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static jp.hanaawase.web.lifecycle.DatabaseUsageRecord.*;
import static jp.hanaawase.web.lifecycle.DatabaseUsageRegistry.*;
import static org.assertj.core.api.Assertions.*;

@EnabledOnOs(OS.WINDOWS)
class RegistryRecoveryTest {
    Path root, target, archive, main;
    LifecycleProcessLock life;
    DatabaseProcessLock lock;
    DatabaseUsageRegistry store;
    DatabaseUsageRecord initial;

    @BeforeEach void open() throws Exception {
        Path suite = Files.createDirectories(Path.of("build/phase2-verification/step05-5/registry").toAbsolutePath());
        root = Files.createTempDirectory(suite, "run-");
        target = root.resolve("game.db");
        archive = Files.createDirectory(root.resolve("evidence"));
        life = LifecycleProcessLock.acquire(Files.createDirectory(root.resolve("home")));
        lock = DatabaseProcessLock.acquire(target);
        store = DatabaseUsageRegistry.open(life);
        main = store.path();
        UUID id = UUID.randomUUID();
        Event start = new Event(id, Action.INITIALIZE, target.toString(), root.resolve("temp.db").toString(),
                "START_RECORD", null, Instant.now(), null);
        initial = new DatabaseUsageRecord(1, 0, State.INITIALIZING, null, List.of(), id, List.of(start));
        assertThat(store.save(store.read(), lock, initial).outcome()).isEqualTo(Outcome.SAVED);
    }
    @AfterEach void close() throws IOException { try { lock.close(); } finally { life.close(); } }
    private DatabaseUsageRecord ready(DatabaseUsageRecord base, Action action, Path path) {
        Event last = base.history().getLast();
        var history = new ArrayList<>(base.history());
        Recovery recovery = action == Action.REPAIR_REGISTRY ? new Recovery(target.toString(), base.operationId(),
                null, Instant.now(), "VALIDATED", null, List.of(archive.toString())) : null;
        UUID id = recovery == null ? base.operationId() : UUID.randomUUID();
        history.add(new Event(id, action, path.toString(), recovery == null ? last.temporaryDatabase() : null,
                "COMPLETE", null, Instant.now(), recovery));
        return new DatabaseUsageRecord(1, base.revision() + 1, State.READY, path.toString(), List.of(path.toString()), id, history);
    }
    private DatabaseUsageRegistry failing(String boundary) throws IOException {
        return new DatabaseUsageRegistry(life, new IO() {
            @Override public void move(Path src, Path dst) throws IOException {
                if (boundary.equals("before") && dst.equals(main)) throw new IOException("injected before move");
                IO.super.move(src, dst);
                if (boundary.equals("after") && dst.equals(main)) throw new IOException("injected lost move result");
            }
            @Override public void write(Path p, byte[] bytes) throws IOException {
                if (boundary.equals("partial") && p.toString().endsWith(".pending")) {
                    IO.super.write(p, Arrays.copyOf(bytes, bytes.length / 2));
                    throw new IOException("injected partial write");
                }
                IO.super.write(p, bytes);
            }
        });
    }
    @ParameterizedTest @ValueSource(strings={"partial","before","after"})
    void interruptedNormalSaveRecordsFailedAttemptAndRetainsEveryArtifact(String boundary) throws Exception {
        var failing = failing(boundary);
        var normal = ready(initial, Action.INITIALIZE, target);
        assertThat(failing.save(failing.read(), lock, normal).outcome()).isNotEqualTo(Outcome.SAVED);
        assertThat(store.read().kind()).isEqualTo(Kind.HISTORY_UNKNOWN);
        var proof = store.readForRecovery(null);
        assertThat(proof.record().state()).isEqualTo(State.FAILED);
        assertThat(proof.record().operationId()).isEqualTo(initial.operationId());
        var originals = new HashMap<Path, byte[]>();
        for (Path p : proof.evidence()) originals.put(p, Files.readAllBytes(p));
        var next = ready(proof.record(), Action.REPAIR_REGISTRY, target);
        assertThat(store.save(proof, lock, next).outcome()).isEqualTo(Outcome.REFUSED);
        assertThat(store.saveRecovery(proof, lock, next).outcome()).isEqualTo(Outcome.SAVED);
        assertThat(store.read().record()).isEqualTo(next);
        for (var saved : originals.entrySet()) {
            Path p = saved.getKey();
            if (Files.notExists(p)) {
                try (var paths = Files.list(p.getParent())) {
                    p = paths.filter(f -> f.getFileName().toString().startsWith(saved.getKey().getFileName() + ".preserved-"))
                            .findFirst().orElseThrow();
                }
            }
            assertThat(Files.readAllBytes(p)).isEqualTo(saved.getValue());
        }
    }
    @Test void publishedRecoveryFinishesReceiptWithoutAnotherEventOrRegistryReplacement() throws Exception {
        var failing = failing("after");
        var success = ready(initial, Action.REPAIR_REGISTRY, target);
        assertThat(failing.saveRecovery(failing.read(), lock, success).outcome()).isEqualTo(Outcome.UNCONFIRMED);
        var proof = store.readForRecovery(null);
        assertThat(proof.record()).isEqualTo(success);
        var identity = DatabasePaths.fileIdentity(main);
        assertThat(store.finishRecovery(proof, lock).outcome()).isEqualTo(Outcome.SAVED);
        assertThat(DatabasePaths.fileIdentity(main)).isEqualTo(identity);
        assertThat(store.read().record()).isEqualTo(success);
    }
    @Test void recoverySaveBeforePublicationRequiresMatchingPendingRequest() throws Exception {
        var failing = failing("before");
        var proposed = ready(initial, Action.REPAIR_REGISTRY, target);
        failing.saveRecovery(failing.read(), lock, proposed);
        var proof = store.readForRecovery(null);
        assertThat(proof.record()).isEqualTo(initial);
        var other = ready(initial, Action.INITIALIZE, target);
        assertThat(store.saveRecovery(proof, lock, other).outcome()).isEqualTo(Outcome.REFUSED);
        assertThat(store.saveRecovery(proof, lock, ready(initial, Action.REPAIR_REGISTRY, target)).outcome()).isEqualTo(Outcome.SAVED);
    }
    @Test void damagedRegistryRequiresEvidenceAndPreservesRawPreimage() throws Exception {
        Files.copy(main, archive.resolve("database-state.json"));
        byte[] damaged = {123};
        Files.write(main, damaged);
        assertThatThrownBy(() -> store.readForRecovery(null)).isInstanceOf(IOException.class);
        var proof = store.readForRecovery(archive);
        assertThat(proof.reconstructed()).isTrue();
        assertThat(proof.record()).isEqualTo(initial);
        var next = ready(initial, Action.REPAIR_REGISTRY, target);
        var saved = store.saveRecovery(proof, lock, next);
        assertThat(saved.outcome()).isEqualTo(Outcome.SAVED);
        assertThat(Files.readAllBytes(saved.evidence().get(1))).isEqualTo(damaged);
    }
    @Test void amendedOrContradictoryEvidenceNeverReplacesRegistry() throws Exception {
        var unrelated = ready(initial, Action.REPAIR_REGISTRY, target);
        Path preserved = archive.resolve("database-state.json");
        Files.copy(main, preserved);
        Files.writeString(main, "{");
        var proof = store.readForRecovery(archive);
        Files.write(preserved, RegistryCodec.encode(unrelated));
        assertThat(store.saveRecovery(proof, lock, unrelated).outcome()).isEqualTo(Outcome.REFUSED);
        assertThatThrownBy(() -> store.readForRecovery(archive)).isInstanceOf(IOException.class);
        assertThat(Files.readString(main)).isEqualTo("{");
    }
}
