package jp.hanaawase.web.lifecycle;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import jp.hanaawase.lifecycle.*;
import jp.hanaawase.persistence.*;

/** Observed startup facts and candidates only. Never saves a registry, creates a DB, or grants READY. */
public final class DatabaseStartupDecision {
    public enum Category { FIRST_START, EXISTING_DATABASE, USED_DATABASE_MISSING, EXPLICIT_DATABASE_MISSING, CORRUPT_DATABASE, UNSUPPORTED_DATABASE }
    public enum Candidate { NONE, AUTOMATIC_CREATION, EXPLICIT_CREATION, EXISTING_USE, EXISTING_REGISTRATION }
    public enum Selection { EXPLICIT, REGISTERED, DEFAULT }
    public enum Stage { HOME, LIFECYCLE_LOCK, BEFORE_CREATION, REGISTRY, PATH_SELECTION, DATABASE_LOCK, RECHECK, CLASSIFICATION, VERIFICATION, COMPLETE }
    public enum Reason {
        NONE, INVALID_HOME, INVALID_CONFIGURATION, INVALID_PATH, LIFECYCLE_CONFLICT, DATABASE_CONFLICT,
        LOCK_UNAVAILABLE, ACCESS_UNAVAILABLE, REGISTRY_UNAVAILABLE, INCOMPLETE_OPERATION, HISTORY_UNKNOWN,
        STATE_CHANGED, USED_DATABASE_MISSING, CREATION_NOT_REQUESTED, EXISTING_CREATION_TARGET,
        DATABASE_INVALID, DATABASE_UNVERIFIABLE
    }

    // Test dependencies stay package-private and are never selected through HTTP/configuration.
    interface Hooks {
        default DatabaseUsageRegistry registry(LifecycleProcessLock life) throws IOException { return DatabaseUsageRegistry.open(life); }
        default void beforeLock(Path target) throws Exception { }
        default void afterLock(Path target) throws Exception { }
        default DatabaseVerifier.Result verify(LifecycleProcessLock life, DatabaseProcessLock lock) throws Exception {
            return DatabaseResources.load().verifier().verify(life, lock);
        }
        default void afterVerification(Path target) throws Exception { }
    }

    private final Inspection scope;
    private final Category category;
    private final Candidate candidate;
    private final Stage stage;
    private final Reason reason;
    private final Throwable failure;

    private DatabaseStartupDecision(Inspection scope) {
        this.scope = scope; category = scope.category; candidate = scope.candidate;
        stage = scope.stage; reason = scope.reason;
        Throwable validationFailure = scope.verification == null ? null : scope.verification.failure();
        failure = scope.failure == null ? validationFailure : scope.failure;
        if (scope.failure != null && validationFailure != null && scope.failure != validationFailure)
            scope.failure.addSuppressed(validationFailure);
    }
    static DatabaseStartupDecision inspect(Path home, String explicit, boolean createRequested) {
        return inspect(home, explicit, createRequested, new Hooks() { });
    }
    static DatabaseStartupDecision inspect(Path home, String explicit, boolean createRequested, Hooks hooks) {
        var scope = new Inspection(home, explicit, createRequested, hooks);
        scope.run();
        return new DatabaseStartupDecision(scope);
    }
    public Category category() { return category; }
    public Candidate candidate() { return candidate; }
    public Stage stage() { return stage; }
    public Reason reason() { return reason; }
    public Throwable failure() { return failure; }
    public Path target() { return scope.target; }
    /** Canonical home was established before attempting the Lifecycle lock. No new path resolution. */
    public Path lifecycleLockPath() { return scope.home == null ? null : scope.home.resolve(".hanaawase-lifecycle.lock"); }
    public Selection selection() { return scope.selection; }
    public ApplicationLifecycle.BeforeCreation beforeCreation() { return scope.before; }
    public DatabaseUsageRegistry.Snapshot registry() { return scope.snapshot; }
    public DatabaseVerifier.Result verification() { return scope.verification; }
    public List<Path> evidence() { return scope.observed == null ? List.of() : List.copyOf(scope.observed.keySet()); }
    LifecycleProcessLock lifecycleLock() { return scope.life; }
    DatabaseProcessLock databaseLock() { return scope.lock; }
    DatabaseUsageRegistry registryStore() throws IOException { scope.life.checkHeld(); return scope.registry; }
    ValidatedDatabase validatedDatabase() { return scope.verification == null ? null : scope.verification.database(); }

    /** C must recheck this before its separate authorization/start-record contract. This grants no authority. */
    public void checkCurrent(LifecycleProcessLock life, DatabaseProcessLock database, Path target) throws IOException {
        if (reason != Reason.NONE || candidate == Candidate.NONE || life != scope.life || database != scope.lock
                || !Objects.equals(target, scope.target)) throw new IOException("Startup decision does not belong to this scope");
        synchronized (life) { scope.recheck(); }
    }

    private record Stamp(boolean directory, boolean regular, long size, String modified, String identity, String digest) { }
    private static final class Inspection {
        final Path requestedHome;
        final String explicit;
        final boolean createRequested;
        final Hooks hooks;
        LifecycleProcessLock life;
        DatabaseProcessLock lock;
        Path home, target, area;
        Selection selection;
        ApplicationLifecycle.BeforeCreation before;
        DatabaseUsageRegistry registry;
        DatabaseUsageRegistry.Snapshot snapshot;
        DatabaseVerifier.Result verification;
        Map<Path, Stamp> observed;
        final Set<Path> createdDirectories = new HashSet<>();
        Category category;
        Candidate candidate = Candidate.NONE;
        Stage stage = Stage.HOME;
        Reason reason = Reason.NONE;
        Throwable failure;

        Inspection(Path home, String explicit, boolean createRequested, Hooks hooks) {
            requestedHome = home; this.explicit = explicit; this.createRequested = createRequested; this.hooks = hooks;
        }
        void stop(Reason reason) { this.reason = reason; candidate = Candidate.NONE; }
        void run() {
            try {
                if (requestedHome == null || requestedHome.toString().isBlank()) {
                    stop(Reason.INVALID_HOME); return;
                }
                // Resolving/validating home does not create the data area.
                home = requestedHome.toRealPath();
                if (!Files.isDirectory(home)) { stop(Reason.INVALID_HOME); return; }
                stage = Stage.LIFECYCLE_LOCK;
                life = LifecycleProcessLock.acquire(home);
                synchronized (life) { inspectLocked(); }
            } catch (Exception problem) {
                failure = problem; candidate = Candidate.NONE;
                if (problem instanceof ProcessLockConflictException)
                    reason = stage == Stage.LIFECYCLE_LOCK ? Reason.LIFECYCLE_CONFLICT : Reason.DATABASE_CONFLICT;
                else if (problem instanceof AccessDeniedException || problem instanceof SecurityException) reason = Reason.ACCESS_UNAVAILABLE;
                else if (stage == Stage.HOME) reason = Reason.INVALID_HOME;
                else if (stage == Stage.PATH_SELECTION) reason = explicit != null && explicit.isBlank() ? Reason.INVALID_CONFIGURATION : Reason.INVALID_PATH;
                else if (stage == Stage.LIFECYCLE_LOCK || stage == Stage.DATABASE_LOCK) reason = Reason.LOCK_UNAVAILABLE;
                else if (stage == Stage.RECHECK) reason = Reason.STATE_CHANGED;
                else reason = Reason.DATABASE_UNVERIFIABLE;
            }
        }
        void inspectLocked() throws Exception {
            stage = Stage.BEFORE_CREATION;
            area = home.resolve(".hanaawase");
            boolean areaExists = exists(area);
            stage = Stage.REGISTRY;
            registry = hooks.registry(life); snapshot = registry.read();
            if (!usableRegistry(snapshot)) return;
            var record = snapshot.record();
            stage = Stage.PATH_SELECTION;
            String registered = record == null ? null : record.currentDatabase();
            selection = explicit != null ? Selection.EXPLICIT : registered != null ? Selection.REGISTERED : Selection.DEFAULT;
            target = DatabasePaths.select(explicit, registered, home);
            before = new ApplicationLifecycle.BeforeCreation(areaExists, exists(target));
            if (createRequested && (explicit == null || !Path.of(explicit).isAbsolute())) {
                stop(Reason.INVALID_CONFIGURATION); return;
            }
            stage = Stage.BEFORE_CREATION;
            // Remember only directories absent before DB-lock preparation; allow only those additions later.
            for (Path parent = target.getParent(); parent != null && !exists(parent); parent = parent.getParent()) createdDirectories.add(parent);
            observed = observe();
            hooks.beforeLock(target);
            stage = Stage.RECHECK;
            if (!observe().equals(observed)) throw new IOException("Startup evidence changed before lock acquisition");
            stage = Stage.DATABASE_LOCK;
            lock = DatabaseProcessLock.acquire(target);
            hooks.afterLock(target);
            stage = Stage.RECHECK;
            recheck();
            if (interrupted()) { stop(Reason.INCOMPLETE_OPERATION); return; }
            stage = Stage.CLASSIFICATION;
            boolean present = exists(target);
            if (present) {
                stage = Stage.VERIFICATION;
                verification = hooks.verify(life, lock);
                hooks.afterVerification(target);
                stage = Stage.RECHECK;
                recheck();
                stage = Stage.VERIFICATION;
                if (verification.verdict() == DatabaseVerifier.Verdict.UNVERIFIABLE) { stop(Reason.DATABASE_UNVERIFIABLE); return; }
                if (verification.verdict() == DatabaseVerifier.Verdict.INVALID) {
                    category = switch (verification.cause()) {
                        case VERSION_MISMATCH, SCHEMA_MISMATCH, MASTER_MISMATCH -> Category.UNSUPPORTED_DATABASE;
                        case INVALID_FORMAT, CORRUPTION, FOREIGN_KEY_VIOLATION, LOGICAL_INCONSISTENCY -> Category.CORRUPT_DATABASE;
                        default -> null;
                    };
                    stop(Reason.DATABASE_INVALID); return;
                }
                stage = Stage.CLASSIFICATION;
                category = Category.EXISTING_DATABASE;
                if (createRequested) { stop(Reason.EXISTING_CREATION_TARGET); return; }
                candidate = record != null && Objects.equals(record.currentDatabase(), target.toString())
                        ? Candidate.EXISTING_USE : Candidate.EXISTING_REGISTRATION;
            } else {
                if (used(record)) { category = Category.USED_DATABASE_MISSING; stop(Reason.USED_DATABASE_MISSING); return; }
                boolean unused = record != null && record.state() == DatabaseUsageRecord.State.UNINITIALIZED;
                // Missing registry proves no usage only together with the before-creation observation and evidence.
                boolean unknown = (record == null && before.userAreaExists()) || pastFiles(record) || (unused && priorUsageEvidence());
                if (selection == Selection.EXPLICIT) {
                    category = Category.EXPLICIT_DATABASE_MISSING;
                    if (unknown) { stop(Reason.HISTORY_UNKNOWN); return; }
                    if (!createRequested) { stop(Reason.CREATION_NOT_REQUESTED); return; }
                    candidate = Candidate.EXPLICIT_CREATION;
                } else {
                    if (unknown || (record != null && !unused)) { stop(Reason.HISTORY_UNKNOWN); return; }
                    category = Category.FIRST_START; candidate = Candidate.AUTOMATIC_CREATION;
                }
            }
            stage = Stage.COMPLETE;
        }
        boolean usableRegistry(DatabaseUsageRegistry.Snapshot value) {
            if (value.kind() != DatabaseUsageRegistry.Kind.MISSING && value.kind() != DatabaseUsageRegistry.Kind.PRESENT) {
                failure = value.failure(); stop(value.kind() == DatabaseUsageRegistry.Kind.HISTORY_UNKNOWN ? Reason.HISTORY_UNKNOWN : Reason.REGISTRY_UNAVAILABLE); return false;
            }
            var record = value.record();
            if (record != null && (record.state() == DatabaseUsageRecord.State.INITIALIZING || record.state() == DatabaseUsageRecord.State.FAILED)) {
                stop(Reason.INCOMPLETE_OPERATION); return false;
            }
            return true;
        }
        void recheck() throws IOException {
            life.checkHeld(); lock.checkHeld();
            String registered = snapshot.record() == null ? null : snapshot.record().currentDatabase();
            if (!DatabasePaths.select(explicit, registered, home).equals(target) || !lock.database().equals(target))
                throw new IOException("Startup target changed");
            var latest = registry.read();
            if (latest.kind() != snapshot.kind() || !Objects.equals(latest.record(), snapshot.record()) || !latest.evidence().equals(snapshot.evidence())
                    || !observe().equals(observed)) throw new IOException("Startup evidence changed");
            if (verification != null && verification.database() != null) verification.database().check();
            life.checkHeld(); lock.checkHeld();
        }
        boolean used(DatabaseUsageRecord record) {
            if (record == null) return false;
            if (record.usedDatabases().stream().anyMatch(this::historicalTarget)) return true;
            return record.history().stream().anyMatch(event -> historicalTarget(event.targetDatabase())
                    || (event.temporaryDatabase() != null && historicalTarget(event.temporaryDatabase()))
                    || (event.recovery() != null && historicalTarget(event.recovery().sourceDatabase())));
        }
        boolean historicalTarget(String value) {
            Path past = Path.of(value);
            // Preserve a historically used name even if an external directory/link change redirects its resolution.
            return target.equals(past) || (explicit != null && Path.of(explicit).toAbsolutePath().normalize().equals(past))
                    || (selection == Selection.REGISTERED && Path.of(snapshot.record().currentDatabase()).equals(past));
        }
        boolean interrupted() {
            return observed.keySet().stream().map(path -> path.getFileName().toString())
                    .anyMatch(name -> name.contains(".initializing.db") && !name.endsWith(".lock"));
        }
        boolean pastFiles(DatabaseUsageRecord record) {
            return observed.entrySet().stream().anyMatch(entry -> !entry.getValue().directory() && !entry.getKey().equals(target)
                    && databaseEvidence(entry.getKey()) && !knownPath(record, entry.getKey()));
        }
        boolean knownPath(DatabaseUsageRecord record, Path path) {
            if (record == null) return false;
            if (record.usedDatabases().stream().map(Path::of).anyMatch(path::equals)) return true;
            return record.history().stream().anyMatch(event -> path.equals(Path.of(event.targetDatabase()))
                    || (event.recovery() != null && (path.equals(Path.of(event.recovery().sourceDatabase()))
                    || (event.recovery().backup() != null && path.equals(Path.of(event.recovery().backup().path()))))));
        }
        boolean priorUsageEvidence() throws IOException {
            for (Path path : snapshot.evidence()) {
                try {
                    var prior = RegistryCodec.decode(Files.readAllBytes(path));
                    if (prior.state() != DatabaseUsageRecord.State.UNINITIALIZED) return true;
                } catch (IOException | RuntimeException unknown) { failure = unknown; return true; }
            }
            return false;
        }
        Map<Path, Stamp> observe() throws IOException {
            var result = new TreeMap<Path, Stamp>();
            if (exists(area)) {
                try (var paths = Files.walk(area)) {
                    for (Path path : paths.toList()) add(result, path);
                } catch (java.io.UncheckedIOException failure) { throw failure.getCause(); }
            }
            if (exists(target.getParent())) {
                add(result, target.getParent());
                try (var paths = Files.list(target.getParent())) {
                    for (Path path : paths.filter(DatabaseStartupDecision::databaseEvidence).toList()) add(result, path);
                }
            }
            if (exists(target)) add(result, target);
            // Recorded paths may be outside both the user area and selected parent. Missing past paths stay history.
            for (Path path : recordedPaths()) if (!result.containsKey(path) && exists(path)) add(result, path);
            return Collections.unmodifiableMap(result);
        }
        Set<Path> recordedPaths() {
            var paths = new HashSet<Path>();
            var record = snapshot.record();
            if (record == null) return paths;
            record.usedDatabases().stream().map(Path::of).forEach(paths::add);
            if (record.currentDatabase() != null) paths.add(Path.of(record.currentDatabase()));
            for (var event : record.history()) {
                paths.add(Path.of(event.targetDatabase()));
                if (event.temporaryDatabase() != null) paths.add(Path.of(event.temporaryDatabase()));
                var recovery = event.recovery();
                if (recovery != null) {
                    paths.add(Path.of(recovery.sourceDatabase()));
                    if (recovery.backup() != null) {
                        paths.add(Path.of(recovery.backup().path())); paths.add(Path.of(recovery.backup().sourceDatabase()));
                    }
                    recovery.evidence().stream().map(Path::of).forEach(paths::add);
                }
            }
            return paths;
        }
        void add(Map<Path, Stamp> facts, Path path) throws IOException {
            if (path.equals(target.resolveSibling(target.getFileName() + ".lock"))) return;
            var attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (lock != null && createdDirectories.contains(path) && attributes.isDirectory()) return;
            // Our lock changes its parent and newly prepared ancestors. Other external evidence directories retain mtimes.
            boolean lockDirectory = path.startsWith(area) || path.equals(target.getParent())
                    || createdDirectories.stream().anyMatch(created -> path.equals(created.getParent()));
            String identity = attributes.fileKey() == null ? DatabasePaths.fileIdentity(path) : attributes.fileKey().toString();
            facts.put(path, new Stamp(attributes.isDirectory(), attributes.isRegularFile(), attributes.isDirectory() ? 0 : attributes.size(),
                    attributes.isDirectory() && lockDirectory ? "" : attributes.lastModifiedTime().toString(), identity,
                    attributes.isRegularFile() ? digest(path) : attributes.isSymbolicLink() ? Files.readSymbolicLink(path).toString() : ""));
        }
    }
    private static boolean exists(Path path) throws IOException {
        try { Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS); return true; }
        catch (NoSuchFileException absent) { return false; }
    }
    private static boolean databaseEvidence(Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".db") || name.contains(".db-") || name.endsWith(".bak") || name.contains("backup") || name.endsWith(".backup");
    }
    private static String digest(Path path) throws IOException {
        try {
            var hash = MessageDigest.getInstance("SHA-256");
            try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                byte[] buffer = new byte[8192]; int count;
                while ((count = input.read(buffer)) != -1) hash.update(buffer, 0, count);
            }
            return HexFormat.of().formatHex(hash.digest());
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
