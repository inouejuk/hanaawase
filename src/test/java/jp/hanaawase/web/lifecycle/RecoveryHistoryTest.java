package jp.hanaawase.web.lifecycle;

import java.io.IOException;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static jp.hanaawase.web.lifecycle.DatabaseUsageRecord.*;
import static org.assertj.core.api.Assertions.*;

class RecoveryHistoryTest {
    @TempDir Path root;
    final UUID failedId = UUID.randomUUID();

    DatabaseUsageRecord failure(Path path) {
        var event = new Event(failedId, Action.REGISTER_EXISTING, path.toString(), null, "SUCCESS_RECORD", "save failed", Instant.now(), null);
        return new DatabaseUsageRecord(1, 2, State.FAILED, path.toString(), List.of(path.toString()), failedId, List.of(event));
    }

    @Test void repairIsBoundToLatestFailureAndTarget() throws Exception {
        var path = root.resolve("game.db");
        var failed = failure(path);
        new RecoveryHistory(Action.REPAIR_REGISTRY, path, null, failedId, null, null).requireFailure(failed, false);
        for (UUID id : Arrays.asList(null, UUID.randomUUID()))
            assertThatThrownBy(() -> new RecoveryHistory(Action.REPAIR_REGISTRY, path, null, id, null, null)
                    .requireFailure(failed, false)).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> new RecoveryHistory(Action.REPAIR_REGISTRY, root.resolve("wrong"), null, failedId, null, null)
                .requireFailure(failed, false)).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> new RecoveryHistory(Action.RETRY_INITIALIZATION, path, null, failedId, null, null)
                .requireFailure(failed, false)).isInstanceOf(IOException.class);
    }

    @Test void onlyLaterSuccessfulUseOfSameDatabaseMayFollowTheReceipt() throws Exception {
        var path = root.resolve("game.db");
        var original = failure(path);
        var request = new RecoveryHistory(Action.REPAIR_REGISTRY, path, null, failedId, null, root);
        Files.write(root.resolve("database-state.json"), RegistryCodec.encode(original));
        request.checkPreservedRecord(original);
        var result = request.append(original, UUID.randomUUID(), State.READY, null, "COMPLETE", null, null, null, List.of());
        var receipt = result.history().getLast();
        assertThat(request.completed(result)).isEqualTo(receipt);
        var use = new Event(UUID.randomUUID(), Action.REGISTER_EXISTING, path.toString(), null, "COMPLETE", null, Instant.now(), null);
        var history = new ArrayList<>(result.history());
        history.add(use);
        var restarted = new DatabaseUsageRecord(1, 4, State.READY, path.toString(), result.usedDatabases(), use.operationId(), history);
        assertThat(request.completed(restarted)).isEqualTo(receipt);
        history.add(new Event(UUID.randomUUID(), Action.REGISTER_EXISTING, root.resolve("other").toString(), null,
                "COMPLETE", null, Instant.now(), null));
        history.add(use);
        var switched = new DatabaseUsageRecord(1, 6, State.READY, path.toString(), result.usedDatabases(), use.operationId(), history);
        assertThat(request.completed(switched)).isNull();
        Files.write(root.resolve("database-state.json"), RegistryCodec.encode(result));
        assertThatThrownBy(() -> request.checkPreservedRecord(switched)).isInstanceOf(IOException.class);
    }
}
