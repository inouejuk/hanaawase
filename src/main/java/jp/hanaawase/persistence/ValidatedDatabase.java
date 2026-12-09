package jp.hanaawase.persistence;

import java.io.IOException;
import java.nio.file.*;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;
import jp.hanaawase.lifecycle.*;

/** Server-held evidence for one fixed DB and the original live OS-lock scope. Not READY. */
public final class ValidatedDatabase implements AutoCloseable {
    private final LifecycleProcessLock lifecycle;
    private final DatabaseProcessLock database;
    private final String identity;
    private final java.util.Set<Connection> connections = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    private volatile boolean closing;
    private SQLException cleanupFailure;

    ValidatedDatabase(LifecycleProcessLock lifecycle, DatabaseProcessLock database, String identity) {
        this.lifecycle = lifecycle; this.database = database; this.identity = identity;
    }

    public Path path() throws IOException { check(); return database.database(); }

    public synchronized void check() throws IOException {
        if (closing) throw new IOException("Validated database scope is closed");
        lifecycle.checkHeld(); database.checkHeld();
        Path canonical = DatabasePaths.database(database.database().toString());
        if (!canonical.equals(database.database())) throw new IOException("Database path changed");
        if (!Objects.equals(identity, DatabasePaths.fileIdentity(canonical))) throw new IOException("Database file was replaced");
    }

    public synchronized Connection open(boolean write) throws IOException, SQLException {
        check();
        Connection connection;
        try { connection = ExistingDatabaseConnections.open(database.database(), write); }
        catch (ExistingDatabaseConnections.UnconfirmedCloseException failure) {
            closing = true;
            cleanupFailure = failure;
            connections.add(failure.connection());
            throw failure;
        }
        connections.add(connection);
        try {
            check();
            return (Connection) java.lang.reflect.Proxy.newProxyInstance(Connection.class.getClassLoader(),
                    new Class<?>[]{Connection.class}, (proxy, method, args) -> {
                        try {
                            if (method.getName().equals("close")) {
                                synchronized (this) {
                                    try { ExistingDatabaseConnections.closeConfirmed(connection); connections.remove(connection); }
                                    catch (SQLException failure) { closing = true; remember(failure); throw failure; }
                                }
                                return null;
                            }
                            synchronized (this) {
                                if (closing && !method.getName().equals("isClosed") && method.getDeclaringClass() != Object.class)
                                    throw new SQLException("Validated database scope is closing");
                            }
                            Object result = method.invoke(connection, args);
                            return result;
                        } catch (java.lang.reflect.InvocationTargetException failure) { throw failure.getCause(); }
                    });
        }
        catch (IOException | RuntimeException | Error failure) {
            try { ExistingDatabaseConnections.closeConfirmed(connection); connections.remove(connection); }
            catch (SQLException close) {
                closing = true;
                var unconfirmed = new ExistingDatabaseConnections.UnconfirmedCloseException(failure, close, connection);
                remember(unconfirmed); throw unconfirmed;
            }
            throw failure;
        }
    }

    public synchronized boolean hasOpenConnections() { return !connections.isEmpty(); }
    public boolean isClosing() { return closing; }
    /** Original cleanup uncertainty for the owning lifecycle; observing it never retries close. */
    public synchronized SQLException cleanupFailure() { return cleanupFailure; }

    private void remember(SQLException failure) {
        if (cleanupFailure == null) cleanupFailure = failure;
        else if (cleanupFailure != failure) cleanupFailure.addSuppressed(failure);
    }

    /** Stop further connections, then confirm all outstanding connections have closed before OS unlock. */
    @Override public synchronized void close() throws SQLException {
        closing = true;
        SQLException failure = null;
        for (Connection connection : java.util.List.copyOf(connections)) {
            try { ExistingDatabaseConnections.closeConfirmed(connection); connections.remove(connection); }
            catch (SQLException close) { if (failure == null) failure = close; else failure.addSuppressed(close); }
        }
        if (failure != null) {
            if (cleanupFailure != null && cleanupFailure != failure) failure.addSuppressed(cleanupFailure);
            cleanupFailure = failure;
            throw failure;
        }
        // A later successful close cannot turn an earlier unconfirmed response into confirmation.
        if (cleanupFailure != null) throw cleanupFailure;
    }
}
