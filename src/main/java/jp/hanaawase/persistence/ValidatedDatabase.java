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
    private boolean closing;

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
        Connection connection = ExistingDatabaseConnections.open(database.database(), write);
        try {
            check();
            connections.add(connection);
            return (Connection) java.lang.reflect.Proxy.newProxyInstance(Connection.class.getClassLoader(),
                    new Class<?>[]{Connection.class}, (proxy, method, args) -> {
                        try {
                            Object result = method.invoke(connection, args);
                            if (method.getName().equals("close")) synchronized (this) { connections.remove(connection); }
                            return result;
                        } catch (java.lang.reflect.InvocationTargetException failure) { throw failure.getCause(); }
                    });
        }
        catch (IOException | RuntimeException | Error failure) {
            try { connection.close(); } catch (SQLException close) { throw new ExistingDatabaseConnections.UnconfirmedCloseException(failure, close); }
            throw failure;
        }
    }

    public synchronized boolean hasOpenConnections() { return !connections.isEmpty(); }

    /** Stop further connections, then confirm all outstanding connections have closed before OS unlock. */
    @Override public synchronized void close() throws SQLException {
        closing = true;
        SQLException failure = null;
        for (Connection connection : java.util.List.copyOf(connections)) {
            try { connection.close(); connections.remove(connection); }
            catch (SQLException close) { if (failure == null) failure = close; else failure.addSuppressed(close); }
        }
        if (failure != null) throw failure;
    }
}
