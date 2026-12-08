package jp.hanaawase.persistence;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.*;
import jp.hanaawase.lifecycle.DatabasePaths;

/** Existing files only. No initialization, journal-mode changes, repair, or fallback. */
public final class ExistingDatabaseConnections {
    private ExistingDatabaseConnections() { }
    public static final class UnconfirmedCloseException extends SQLException {
        private static final long serialVersionUID = 1L;
        UnconfirmedCloseException(Throwable failure, SQLException close) {
            super("Database connection cleanup unconfirmed", "CONNECTION_CLEANUP_UNCONFIRMED", failure);
            addSuppressed(close);
        }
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
            return connection;
        } catch (IOException | SQLException | RuntimeException | Error failure) {
            try { connection.close(); } catch (SQLException close) { throw new UnconfirmedCloseException(failure, close); }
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
