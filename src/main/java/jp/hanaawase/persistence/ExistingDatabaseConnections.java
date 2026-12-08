package jp.hanaawase.persistence;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.*;
import jp.hanaawase.lifecycle.DatabasePaths;

/** Existing files only. No initialization, journal-mode changes, repair, or fallback. */
public final class ExistingDatabaseConnections {
    private ExistingDatabaseConnections() { }
    private static final java.util.Set<Throwable> RETAINED = java.util.concurrent.ConcurrentHashMap.newKeySet();
    public static final class UnconfirmedCloseException extends SQLException {
        private static final long serialVersionUID = 1L;
        private final transient Connection connection;
        public UnconfirmedCloseException(Throwable failure, Throwable close, Connection connection) {
            super("Database connection cleanup unconfirmed", "CONNECTION_CLEANUP_UNCONFIRMED", failure);
            this.connection = connection;
            if (close != null && close != failure) addSuppressed(close);
        }
        public Connection connection() { return connection; }
    }

    /** A successful close and a successful positive status check are both required. */
    public static void closeConfirmed(Connection connection) throws SQLException {
        try {
            connection.close();
            if (!connection.isClosed()) throw new SQLException("Connection remains open after close");
        } catch (SQLException | RuntimeException | Error close) {
            var failure = new UnconfirmedCloseException(close, null, connection);
            RETAINED.add(failure);
            throw failure;
        }
    }

    public static boolean cleanupUnconfirmed(Throwable failure) {
        return cleanupUnconfirmed(failure, java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>()));
    }
    private static boolean cleanupUnconfirmed(Throwable failure, java.util.Set<Throwable> seen) {
        if (failure == null || !seen.add(failure)) return false;
        if (failure instanceof UnconfirmedCloseException) return true;
        if (failure instanceof SQLException sql && "CONNECTION_CLEANUP_UNCONFIRMED".equals(sql.getSQLState())) return true;
        if (cleanupUnconfirmed(failure.getCause(), seen)) return true;
        for (Throwable suppressed : failure.getSuppressed()) if (cleanupUnconfirmed(suppressed, seen)) return true;
        return false;
    }

    public static Connection open(Path path, boolean write) throws IOException, SQLException {
        Path canonical = DatabasePaths.database(path.toString());
        Connection connection = DriverManager.getConnection("jdbc:sqlite:" + canonical.toUri().toASCIIString()
                + (write ? "?mode=rw" : "?mode=ro"));
        try {
            configure(connection);
            try (var statement = connection.createStatement(); var rows = statement.executeQuery("PRAGMA database_list")) {
                boolean main = false;
                while (rows.next()) if (rows.getString("name").equals("main")) {
                    main = true;
                    if (!Path.of(rows.getString("file")).toRealPath().equals(canonical)) {
                        throw new IOException("Connected database differs from the selected database");
                    }
                }
                if (!main) throw new IOException("Main database identity unavailable");
            }
            return (Connection) java.lang.reflect.Proxy.newProxyInstance(Connection.class.getClassLoader(),
                    new Class<?>[]{Connection.class}, (proxy, method, args) -> {
                        if (method.getName().equals("close")) { closeConfirmed(connection); return null; }
                        try { return method.invoke(connection, args); }
                        catch (java.lang.reflect.InvocationTargetException failure) { throw failure.getCause(); }
                    });
        } catch (IOException | SQLException | RuntimeException | Error failure) {
            try { closeConfirmed(connection); } catch (SQLException close) { throw new UnconfirmedCloseException(failure, close, connection); }
            throw failure;
        }
    }

    public static void configure(Connection connection) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.execute("PRAGMA foreign_keys=ON");
            statement.execute("PRAGMA busy_timeout=5000");
            try (var rows = statement.executeQuery("PRAGMA foreign_keys")) {
                if (!rows.next() || rows.getInt(1) != 1) throw new SQLException("Foreign key enforcement unavailable");
            }
        }
    }
}
