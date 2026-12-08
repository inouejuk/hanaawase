package jp.hanaawase.persistence;

import java.io.IOException;
import java.nio.file.*;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;
import jp.hanaawase.lifecycle.*;

/** Server-held evidence for one fixed DB and the original live OS-lock scope. Not READY. */
public final class ValidatedDatabase {
    private final LifecycleProcessLock lifecycle;
    private final DatabaseProcessLock database;
    private final String identity;

    ValidatedDatabase(LifecycleProcessLock lifecycle, DatabaseProcessLock database, String identity) {
        this.lifecycle = lifecycle; this.database = database; this.identity = identity;
    }

    public Path path() throws IOException { check(); return database.database(); }

    public void check() throws IOException {
        lifecycle.checkHeld(); database.checkHeld();
        Path canonical = DatabasePaths.database(database.database().toString());
        if (!canonical.equals(database.database())) throw new IOException("Database path changed");
        if (!Objects.equals(identity, DatabasePaths.fileIdentity(canonical))) throw new IOException("Database file was replaced");
    }

    public Connection open(boolean write) throws IOException, SQLException {
        check();
        Connection connection = ExistingDatabaseConnections.open(database.database(), write);
        try { check(); return connection; }
        catch (IOException | RuntimeException | Error failure) {
            try { connection.close(); } catch (SQLException close) { throw new ExistingDatabaseConnections.UnconfirmedCloseException(failure, close); }
            throw failure;
        }
    }
}
