package jp.hanaawase.web.lifecycle;

import java.io.IOException;
import java.nio.file.*;
import java.sql.*;
import java.util.UUID;
import jp.hanaawase.lifecycle.*;
import jp.hanaawase.persistence.*;

/** Preparation only: no registry, READY, repair, retry, deletion, or business authorization. */
public final class DatabasePreparation {
    public enum Stage { PRECONDITIONS, AUTHORIZATION, TEMPORARY_FILE, INITIALIZATION, VALIDATION, PUBLICATION, PUBLISHED_VALIDATION, COMPLETE }
    public enum Outcome { PREPARED, REFUSED, FAILED, PUBLICATION_UNCONFIRMED }
    public record Request(UUID operationId, Path target, Path temporary, ApplicationLifecycle.BeforeCreation beforeCreation) { }
    public record Result(Outcome outcome, Stage stage, Request request, boolean published,
                         boolean connectionsClosed, DatabaseVerifier.Cause cause, ValidatedDatabase database, Throwable failure) {
        public Result(Outcome outcome, Stage stage, Request request, boolean published, boolean connectionsClosed,
                      DatabaseVerifier.Cause cause, ValidatedDatabase database) {
            this(outcome, stage, request, published, connectionsClosed, cause, database, null);
        }
    }

    /**
     * Trusted STEP05-4 adapter, called under both locks before any temporary DB is created.
     * Must recheck registry/path/request conditions and durably record INITIALIZING, or throw.
     * beforeCreation is the lifecycle's pre-directory snapshot; null cannot prove a first use.
     * DatabaseUsagePreparation supplies the production adapter; no configuration switch grants authority.
     */
    @FunctionalInterface public interface CreationAuthority { void authorizeAndRecordStart(Request request) throws Exception; }
    @FunctionalInterface interface Progress { void entered(Stage stage) throws Exception; }

    // Narrow I/O seam for resource ownership and tests. Fault behavior exists only in test sources.
    interface IO {
        default void create(Path path) throws IOException { Files.createFile(path); }
        default Connection connect(Path path) throws Exception { return ExistingDatabaseConnections.open(path, true); }
        default void publish(Path source, Path target) throws IOException { DatabasePublisher.publish(source, target); }
    }
    private final DatabaseResources resources;
    private final DatabaseVerifier verifier;
    private final IO io;
    public DatabasePreparation(DatabaseResources resources) throws SQLException { this(resources, new IO() { }); }
    DatabasePreparation(DatabaseResources resources, IO io) throws SQLException {
        this.resources = resources; this.verifier = resources.verifier(); this.io = io;
    }

    public Result create(LifecycleProcessLock lifecycle, DatabaseProcessLock lock, CreationAuthority authority) {
        return create(lifecycle, lock, authority, UUID.randomUUID(), null);
    }

    Result create(LifecycleProcessLock lifecycle, DatabaseProcessLock lock, CreationAuthority authority, UUID operationId,
                  ApplicationLifecycle.BeforeCreation beforeCreation) {
        return create(lifecycle, lock, authority, operationId, beforeCreation, stage -> { });
    }
    Result create(LifecycleProcessLock lifecycle, DatabaseProcessLock lock, CreationAuthority authority, UUID operationId,
                  ApplicationLifecycle.BeforeCreation beforeCreation, Progress progress) {
        Path target = lock.database();
        Request request = new Request(operationId, target,
                target.resolveSibling("." + target.getFileName() + "." + operationId + ".initializing.db"), beforeCreation);
        Stage stage = Stage.PRECONDITIONS;
        boolean published = false, closed = true;
        DatabaseProcessLock temporaryLock = null;
        try {
            lifecycle.checkHeld(); lock.checkHeld();
            absent(target);
            canonical(target);
            if (authority == null) return result(Outcome.REFUSED, Stage.AUTHORIZATION, request, false, true, null);
            stage = Stage.AUTHORIZATION;
            progress.entered(stage);
            authority.authorizeAndRecordStart(request);
            lifecycle.checkHeld(); lock.checkHeld(); canonical(target); absent(target);
            stage = Stage.TEMPORARY_FILE;
            progress.entered(stage);
            // CREATE_NEW, never reopen a previous failed preparation.
            io.create(request.temporary());
            temporaryLock = DatabaseProcessLock.acquire(request.temporary());
            stage = Stage.INITIALIZATION;
            progress.entered(stage);
            Connection connection = null;
            Throwable primary = null;
            try {
                connection = io.connect(request.temporary());
                closed = false;
                execute(connection, "BEGIN IMMEDIATE");
                try {
                    SqliteDatabase.executeProjectScript(connection, resources.masterSql());
                    SqliteDatabase.executeProjectScript(connection, resources.gameSql());
                    SqliteDatabase.loadMaster(connection);
                    execute(connection, "COMMIT");
                } catch (Exception | Error failure) {
                    try { execute(connection, "ROLLBACK"); } catch (Exception | Error rollback) { failure.addSuppressed(rollback); }
                    throw failure;
                }
            } catch (Exception | Error failure) { primary = failure; throw failure; }
            finally {
                if (connection != null) {
                    try { ExistingDatabaseConnections.closeConfirmed(connection); closed = true; }
                    catch (SQLException close) {
                        retain(connection); retain(close);
                        if (primary != null) primary.addSuppressed(close); else throw close;
                    }
                }
            }
            stage = Stage.VALIDATION;
            progress.entered(stage);
            var verified = verifier.verify(lifecycle, temporaryLock);
            if (verified.cause() == DatabaseVerifier.Cause.CONNECTION_CLEANUP_UNCONFIRMED) closed = false;
            if (verified.verdict() != DatabaseVerifier.Verdict.VALID) {
                if (!closed) retain(verified);
                return new Result(Outcome.FAILED, stage, request, false, closed, verified.cause(), null, verified.failure());
            }
            verified.database().close();
            temporaryLock.close(); temporaryLock = null;
            stage = Stage.PUBLICATION;
            progress.entered(stage);
            lifecycle.checkHeld(); lock.checkHeld(); canonical(target); absent(target);
            io.publish(request.temporary(), target);
            published = true;
            stage = Stage.PUBLISHED_VALIDATION;
            progress.entered(stage);
            var fixed = verifier.verify(lifecycle, lock);
            if (fixed.cause() == DatabaseVerifier.Cause.CONNECTION_CLEANUP_UNCONFIRMED) closed = false;
            if (fixed.verdict() != DatabaseVerifier.Verdict.VALID) {
                if (!closed) retain(fixed);
                return new Result(Outcome.FAILED, stage, request, true, closed, fixed.cause(), null, fixed.failure());
            }
            return new Result(Outcome.PREPARED, Stage.COMPLETE, request, true, true, DatabaseVerifier.Cause.NONE, fixed.database());
        } catch (Exception | Error failure) {
            if (ExistingDatabaseConnections.cleanupUnconfirmed(failure)) closed = false;
            if (!closed) retain(failure);
            return new Result(stage == Stage.PUBLICATION ? Outcome.PUBLICATION_UNCONFIRMED
                    : stage == Stage.PRECONDITIONS || stage == Stage.AUTHORIZATION ? Outcome.REFUSED : Outcome.FAILED,
                    stage, request, published, closed, closed ? DatabaseVerifier.Cause.UNVERIFIABLE : DatabaseVerifier.Cause.CONNECTION_CLEANUP_UNCONFIRMED, null, failure);
        } finally {
            // An unconfirmed connection close must never be followed by OS unlock.
            if (temporaryLock != null && closed) {
                try { temporaryLock.close(); } catch (IOException failure) { retain(temporaryLock); }
            } else if (temporaryLock != null) retain(temporaryLock);
        }
    }

    private static final java.util.Set<Object> RETAINED = java.util.concurrent.ConcurrentHashMap.newKeySet();
    static void retain(Object resource) { RETAINED.add(resource); }
    private static Result result(Outcome outcome, Stage stage, Request request, boolean published, boolean closed, ValidatedDatabase database) {
        return new Result(outcome, stage, request, published, closed, DatabaseVerifier.Cause.UNVERIFIABLE, database);
    }
    private static void canonical(Path target) throws IOException {
        if (!DatabasePaths.database(target.toString()).equals(target)) throw new IOException("Database path changed");
    }
    private static void absent(Path target) throws IOException {
        try { Files.readAttributes(target, java.nio.file.attribute.BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS); }
        catch (NoSuchFileException absent) { return; }
        throw new FileAlreadyExistsException("Database target already exists");
    }
    private static void execute(Connection connection, String sql) throws SQLException {
        try (var statement = connection.createStatement()) { statement.execute(sql); }
    }
}
