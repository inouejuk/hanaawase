package jp.hanaawase.web.application;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Objects;
import jp.hanaawase.persistence.SqliteDatabase;
import jp.hanaawase.lifecycle.DatabasePaths;
import jp.hanaawase.persistence.ValidatedDatabase;

/** Observed synchronous write boundary; a thrown COMMIT is always UNKNOWN, even after rollback. */
public final class JdbcUpdateTransaction {
    enum State { NOT_STARTED, COMMITTED, ROLLED_BACK, UNKNOWN }
    record Outcome<T>(State state, T value) { }
    @FunctionalInterface interface Connections { Connection open() throws SQLException; }

    private final UpdateCoordinator control;
    private final Connections connections;

    /** Explicit existing DB only. No path selection, schema preparation, lifecycle, or OS locks. */
    public JdbcUpdateTransaction(UpdateCoordinator control, Path existingDatabase) {
        this(control, () -> {
            final Path safe;
            try { safe = DatabasePaths.database(existingDatabase.toString()); }
            catch (java.io.IOException failure) { throw new SQLException("Unsafe database path", failure); }
            return DriverManager.getConnection("jdbc:sqlite:" + safe.toUri().toASCIIString() + "?mode=rw");
        });
        Objects.requireNonNull(existingDatabase);
    }

    // Dependency replacement is package-private: no fault settings or HTTP switches in production.
    JdbcUpdateTransaction(UpdateCoordinator control, Connections connections) {
        this.control = Objects.requireNonNull(control);
        this.connections = Objects.requireNonNull(connections);
    }

    public JdbcUpdateTransaction(UpdateCoordinator control, ValidatedDatabase validated) {
        this(control, () -> {
            try { return validated.open(true); }
            catch (java.io.IOException failure) { throw new SQLException("Validated database unavailable", failure); }
        });
    }

    <T> Outcome<T> execute(UpdateCoordinator.AcceptedUpdate update, SqliteDatabase.Work<T> work) {
        update.checkCoordinator(control);
        Connection connection = null;
        State state = State.NOT_STARTED;
        boolean beginAttempted = false;
        boolean commitAttempted = false;
        T value = null;
        try {
            connection = connections.open();
            sql(connection, "PRAGMA foreign_keys=ON");
            sql(connection, "PRAGMA busy_timeout=5000");
            beginAttempted = true;
            sql(connection, "BEGIN IMMEDIATE");
            value = work.run(connection);
            commitAttempted = true;
            sql(connection, "COMMIT");
            state = State.COMMITTED;
        } catch (Exception | LinkageError failure) {
            if (!beginAttempted) {
                for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                    if (cause instanceof SQLException sql && "CONNECTION_CLEANUP_UNCONFIRMED".equals(sql.getSQLState())) state = State.UNKNOWN;
                }
            }
            if (beginAttempted) {
                state = State.UNKNOWN;
                try {
                    sql(connection, "ROLLBACK");
                    if (!commitAttempted) state = State.ROLLED_BACK;
                } catch (SQLException | RuntimeException rollbackFailure) {
                    // Neither failure nor a missing row proves rollback.
                }
            }
        } finally {
            if (connection != null) {
                try { connection.close(); }
                catch (SQLException | RuntimeException closeFailure) { state = State.UNKNOWN; }
            }
        }
        return new Outcome<>(state, state == State.COMMITTED ? value : null);
    }

    private static void sql(Connection connection, String sql) throws SQLException {
        try (var statement = connection.createStatement()) { statement.execute(sql); }
    }
}
