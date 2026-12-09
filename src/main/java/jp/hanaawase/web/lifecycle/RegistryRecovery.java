package jp.hanaawase.web.lifecycle;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import jp.hanaawase.lifecycle.DatabasePaths;
import static jp.hanaawase.web.lifecycle.DatabaseUsageRecord.*;

/** Lock-scoped observations for an explicit registry repair. Intent files describe attempts, receipts describe commits. */
final class RegistryRecovery {
    private final Path registry;
    private final Map<Path, byte[]> files = new LinkedHashMap<>();
    private final Map<Path, DatabaseUsageRecord> intents = new LinkedHashMap<>();
    private final List<Path> artifacts;
    private final byte[] mainBytes;
    private final DatabaseUsageRecord base;
    private final boolean reconstructed;
    private final Path publishedIntent;
    private final DatabaseUsageRecord pendingRecovery;

    static RegistryRecovery inspect(Path path, List<Path> artifacts, Path evidenceDirectory,
                                    DatabaseUsageRegistry.IO io) throws IOException {
        try {
            return new RegistryRecovery(path, artifacts, evidenceDirectory, io);
        } catch (RuntimeException invalid) {
            throw new IOException("Invalid or unsupported registry recovery evidence", invalid);
        }
    }
    private RegistryRecovery(Path path, List<Path> artifacts, Path evidenceDirectory,
                             DatabaseUsageRegistry.IO io) throws IOException {
        registry = path;
        this.artifacts = List.copyOf(artifacts);
        mainBytes = optionalRead(path, io);
        DatabaseUsageRecord main = null;
        if (mainBytes != null) {
            try { main = RegistryCodec.decode(mainBytes); }
            catch (RegistryCodec.Unsupported unsupported) { throw new IOException("Unsupported registry", unsupported); }
            catch (IOException | RuntimeException damaged) { /* Require independently preserved history below. */ }
        }
        DatabaseUsageRecord committed = null;
        for (Path artifact : artifacts) {
            byte[] data = readFile(artifact, io);
            files.put(artifact, data);
            if (suffix(artifact, ".done")) committed = latest(committed, RegistryCodec.decode(data));
            if (suffix(artifact, ".intent")) intents.put(artifact, RegistryCodec.decode(data));
        }
        for (Path pending : artifacts) {
            if (!suffix(pending, ".pending")) continue;
            byte[] planned = files.get(withSuffix(pending, ".intent"));
            byte[] partial = files.get(pending);
            if (planned == null || partial.length > planned.length
                    || !Arrays.equals(partial, 0, partial.length, planned, 0, partial.length))
                throw new IOException("Pending registry file differs from its intent");
        }
        if (main != null && !main.equals(latest(main, committed)))
            throw new IOException("Current registry predates a completed write");
        if (main == null && evidenceDirectory != null) {
            Path preserved = evidenceDirectory.resolve("database-state.json");
            if (path.equals(preserved)) throw new IOException("Expected an independent evidence directory");
            byte[] archived = optionalRead(preserved, io);
            if (archived != null) {
                files.put(preserved, archived);
                if (!Arrays.equals(archived, mainBytes)) {
                    DatabaseUsageRecord saved = RegistryCodec.decode(archived);
                    if (committed == null || !committed.equals(saved))
                        throw new IOException("Preserved registry differs from the latest completed write");
                }
            } else if (committed != null) {
                // With a missing main the preserved receipt, named by its unique save ID, can
                // corroborate the last commit. Never trust a copied record from a different home.
                boolean confirmed = false;
                for (Path artifact : artifacts) {
                    if (!suffix(artifact, ".done") || !RegistryCodec.decode(files.get(artifact)).equals(committed)) continue;
                    Path preservedReceipt = evidenceDirectory.resolve(artifact.getFileName());
                    if (artifact.equals(preservedReceipt)) throw new IOException("Expected an independent evidence directory");
                    byte[] receipt = optionalRead(preservedReceipt, io);
                    if (Arrays.equals(receipt, files.get(artifact))) {
                        files.put(preservedReceipt, receipt);
                        confirmed = true;
                        break;
                    }
                }
                if (!confirmed) throw new IOException("Preserved copy of the latest registry receipt is missing");
            }
        }
        boolean interruptedFirstWrite = mainBytes == null && committed == null && intents.size() == 1
                && intents.values().iterator().next().revision() == 0;
        reconstructed = main == null && !interruptedFirstWrite;
        if (reconstructed && (evidenceDirectory == null || committed == null))
            throw new IOException("Preserved history required to reconstruct the registry");
        DatabaseUsageRecord actual = main == null ? committed : main;
        // Generation/filename ordering cannot establish commit order. Every active intent must belong
        // to the committed history, or describe the very next interrupted operation.
        DatabaseUsageRecord attempt = null;
        DatabaseUsageRecord pending = null;
        Path published = null;
        for (var entry : intents.entrySet()) {
            var intended = entry.getValue();
            if (actual != null && intended.equals(actual)) {
                if (Arrays.equals(files.get(entry.getKey()), mainBytes)) published = entry.getKey();
                attempt = latest(attempt, intended);
            } else if (actual != null && extension(actual, intended)) {
                // An earlier intent can survive a crash while its successor retires it.
                continue;
            } else if (actual != null && supersededRecovery(actual, intended)) {
                continue;
            } else if (actual == null || (intended.revision() == Math.addExact(actual.revision(), 1)
                    && extension(intended, actual))) {
                if (recoveryAction(intended.history().getLast().action())) {
                    if (pending != null && !sameRequest(pending.history().getLast(), intended.history().getLast()))
                        throw new IOException("Conflicting interrupted recovery requests");
                    pending = intended;
                } else attempt = latest(attempt, intended);
            } else if (actual != null && actual.history().stream().anyMatch(e ->
                    e.operationId().equals(intended.operationId()) && e.stage().equals("REGISTRY_SAVE_INTERRUPTED"))) {
                // A successful explicit repair retained this previously uncommitted operation as a failure.
                continue;
            } else throw new IOException("Interrupted registry history does not match the current record");
        }
        publishedIntent = published;
        pendingRecovery = pending;
        if (attempt != null && !recoveryAction(attempt.history().getLast().action())) {
            Event event = attempt.history().getLast();
            var history = new ArrayList<>(actual == null ? List.<Event>of() : actual.history());
            history.add(new Event(event.operationId(), event.action(), event.targetDatabase(), event.temporaryDatabase(),
                    "REGISTRY_SAVE_INTERRUPTED", "Registry write was interrupted at " + event.stage(), event.at(), event.recovery()));
            base = new DatabaseUsageRecord(1, actual == null ? 0 : actual.revision(), State.FAILED,
                    actual == null ? null : actual.currentDatabase(), actual == null ? List.of() : actual.usedDatabases(),
                    event.operationId(), history);
        } else {
            if (actual == null) throw new IOException("No established registry history");
            base = actual;
        }
    }
    DatabaseUsageRecord base() { return base; }
    DatabaseUsageRecord pendingRecovery() { return pendingRecovery; }
    byte[] mainBytes() { return mainBytes; }
    boolean reconstructed() { return reconstructed; }
    void checkPublished() throws IOException {
        if (publishedIntent == null || base.state() != State.READY || !intents.get(publishedIntent).equals(base)
                || !recoveryAction(base.history().getLast().action()))
            throw new IOException("No completed recovery matching the published registry");
    }
    void checkNext(DatabaseUsageRecord next) throws IOException {
        var appended = next.history().getLast();
        if (!recoveryAction(appended.action()) || appended.recovery() == null)
            throw new IOException("An explicit recovery event is required");
        for (var intended : intents.values()) {
            Event interrupted = intended.history().getLast();
            if (!recoveryAction(interrupted.action()) || base.history().contains(interrupted) || supersededRecovery(base, intended)) continue;
            if (!sameRequest(interrupted, appended))
                throw new IOException("Outstanding registry intent belongs to another request");
        }
    }
    private static boolean supersededRecovery(DatabaseUsageRecord base, DatabaseUsageRecord intended) {
        if (intended.revision() > base.revision() || intended.history().isEmpty()
                || base.history().size() < intended.history().size()) return false;
        int position = intended.history().size() - 1;
        return base.history().subList(0, position).equals(intended.history().subList(0, position))
                && sameRequest(base.history().get(position), intended.history().getLast());
    }
    private static boolean sameRequest(Event first, Event second) {
        Recovery prior = first.recovery(), now = second.recovery();
        return prior != null && now != null && recoveryAction(first.action()) && first.action() == second.action()
                && first.targetDatabase().equals(second.targetDatabase())
                && Objects.equals(prior.sourceOperationId(), now.sourceOperationId())
                && prior.sourceDatabase().equals(now.sourceDatabase()) && Objects.equals(prior.backup(), now.backup())
                && requestEvidence(first).equals(requestEvidence(second));
    }
    private static List<String> requestEvidence(Event event) {
        var evidence = event.recovery().evidence();
        if (event.action() != Action.RETRY_INITIALIZATION) return evidence;
        // A new attempt may have a new copy of the same validated initialization files.
        var archive = Path.of(event.targetDatabase()).resolveSibling("recovery-" + event.operationId()).toString();
        return evidence.stream().filter(path -> !path.equals(archive)).toList();
    }
    void checkCurrent(Path path, List<Path> liveArtifacts, DatabaseUsageRegistry.IO io) throws IOException {
        if (!registry.equals(path) || !liveArtifacts.equals(artifacts) || !Arrays.equals(mainBytes, optionalRead(path, io)))
            throw new IOException("Registry changed during recovery");
        for (var entry : files.entrySet()) {
            if (!Arrays.equals(entry.getValue(), readFile(entry.getKey(), io)))
                throw new IOException("Registry evidence changed: " + entry.getKey());
        }
    }
    void checkBeforeMove(Path path, List<Path> live, List<Path> owned, DatabaseUsageRegistry.IO io) throws IOException {
        var other = new ArrayList<>(live);
        other.removeAll(owned);
        checkCurrent(path, other, io);
    }
    void finishPublished(DatabaseUsageRegistry.IO io) throws IOException {
        retire(io, publishedIntent);
        Path done = withSuffix(publishedIntent, ".done");
        if (Files.exists(done, LinkOption.NOFOLLOW_LINKS)) throw new FileAlreadyExistsException(done.toString());
        io.move(publishedIntent, done);
    }
    void retireInterrupted(DatabaseUsageRegistry.IO io) throws IOException { retire(io, null); }
    private void retire(DatabaseUsageRegistry.IO io, Path keep) throws IOException {
        // A verified new registry and its active intent are in place throughout. Keep the old
        // pending bytes intact, including partially written candidates, under fresh archival names.
        for (String suffix : List.of(".pending", ".intent")) {
            for (Path artifact : artifacts) {
                if (suffix(artifact, suffix) && !artifact.equals(keep)) {
                    if (!Arrays.equals(files.get(artifact), readFile(artifact, io)))
                        throw new IOException("Registry evidence changed before archival");
                    Path dest = artifact.resolveSibling(artifact.getFileName() + ".preserved-" + UUID.randomUUID());
                    if (Files.exists(dest, LinkOption.NOFOLLOW_LINKS)) throw new FileAlreadyExistsException(dest.toString());
                    io.move(artifact, dest);
                }
            }
        }
    }
    private static boolean recoveryAction(Action action) {
        return action == Action.REGISTER_RESTORED || action == Action.REPAIR_REGISTRY || action == Action.RETRY_INITIALIZATION;
    }
    private static DatabaseUsageRecord latest(DatabaseUsageRecord a, DatabaseUsageRecord b) throws IOException {
        if (a == null || a.equals(b)) return b;
        if (b == null) return a;
        if (extension(a,b)) return a;
        if (extension(b,a)) return b;
        throw new IOException("Conflicting registry revisions or operation histories");
    }
    private static boolean extension(DatabaseUsageRecord newer, DatabaseUsageRecord older) {
        return newer.revision() > older.revision() && prefix(newer.history(), older.history())
                && prefix(newer.usedDatabases(), older.usedDatabases());
    }
    private static <T> boolean prefix(List<T> full, List<T> prefix) {
        return full.size() >= prefix.size() && full.subList(0, prefix.size()).equals(prefix);
    }
    private static boolean suffix(Path path, String suffix) { return path.getFileName().toString().endsWith(suffix); }
    private static Path withSuffix(Path file, String suffix) {
        String name = file.getFileName().toString();
        return file.resolveSibling(name.substring(0, name.lastIndexOf('.')) + suffix);
    }
    private static byte[] readFile(Path path, DatabaseUsageRegistry.IO io) throws IOException {
        if (!DatabasePaths.database(path.toString()).equals(path)) throw new IOException("Registry evidence redirected: " + path);
        return io.read(path);
    }
    private static byte[] optionalRead(Path path, DatabaseUsageRegistry.IO io) throws IOException {
        try { return readFile(path, io); } catch (NoSuchFileException absent) { return null; }
    }
}
