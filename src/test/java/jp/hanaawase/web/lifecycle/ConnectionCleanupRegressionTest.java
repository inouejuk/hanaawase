package jp.hanaawase.web.lifecycle;

import java.io.*;
import java.lang.reflect.*;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.Logger;
import jp.hanaawase.lifecycle.*;
import jp.hanaawase.persistence.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.*;

/** Each fault owns a dedicated JVM: retained uncertain resources live until that JVM exits. */
class ConnectionCleanupRegressionTest {
    @ParameterizedTest @ValueSource(strings={"sql","runtime","sql-close","runtime-close","runtime-close-runtime",
            "sql-rollback-close","isClosed","setup-close","fixed-close","fixed-setup-close","force-runtime-close",
            "prep-sql-close","prep-runtime-close","prep-runtime-close-runtime","prep-isClosed",
            "cli-runtime-close","cli-sql-close","cli-isClosed","master-runtime-close","close-noop","statement-close",
            "runtime-rollback-close","cli-runtime-rollback-close","prep-runtime-rollback-close","fixed-client-close"})
    void s53r01ConnectionTerminationPrecedesBothUnlocks(String mode) throws Exception {
        Path parent=Path.of("build/phase2-verification/step05-3-R/cleanup").toAbsolutePath();
        Files.createDirectories(parent);
        Path root=Files.createTempDirectory(parent,"run-"), home=Files.createDirectory(root.resolve("home"));
        Path db=root.resolve("saved.db"); SqliteDatabase.initialize(db,Path.of("."));
        new GameService(db).registerPlayer("preserved");
        Path preserved=db;
        byte[] before=Files.readAllBytes(preserved);
        if(mode.equals("master-runtime-close")) {
            db=Files.copy(preserved,root.resolve("review-runtime.db"));
            try(var c=ExistingDatabaseConnections.open(db,true);var s=c.createStatement()) { s.execute("UPDATE cards SET month=1.5 WHERE card_id=1"); }
        }
        if(mode.startsWith("prep-")) db=root.resolve("new.db");
        final Path target=db;
        Path tmp=Files.createDirectory(root.resolve("tmp"));
        var command=List.of(Path.of(System.getProperty("java.home"),"bin/java").toString(),
                "-Duser.home="+home,"-Djava.io.tmpdir="+tmp,"-Dorg.sqlite.tmpdir="+tmp,
                "-cp",System.getProperty("java.class.path"),Worker.class.getName(),db.toString(),mode);
        Process child=new ProcessBuilder(command).redirectError(root.resolve("worker.log").toFile()).start();
        try {
            var ready=new FutureTask<String>(()->child.inputReader().readLine()); Thread.startVirtualThread(ready);
            assertThat(ready.get(30,TimeUnit.SECONDS)).withFailMessage("%s: %s",mode,Files.readString(root.resolve("worker.log"))).isEqualTo("READY");
            boolean unsafe=!(mode.equals("sql") || mode.equals("runtime") || mode.equals("statement-close"));
            if (unsafe) {
                if(mode.startsWith("cli-")) {
                    try(var life=LifecycleProcessLock.acquire(home)) { assertThat(life).isNotNull(); }
                } else assertThatThrownBy(()->LifecycleProcessLock.acquire(home)).isInstanceOf(IOException.class);
                assertThatThrownBy(()->DatabaseProcessLock.acquire(target)).isInstanceOf(IOException.class);
                if(mode.startsWith("prep-")) {
                    try(var files=Files.list(root)) {
                        var temporary=files.filter(p->p.toString().endsWith(".initializing.db")).toList();
                        assertThat(temporary).hasSize(1);
                        assertThatThrownBy(()->DatabaseProcessLock.acquire(temporary.getFirst())).isInstanceOf(IOException.class);
                    }
                }
            } else {
                try(var life=LifecycleProcessLock.acquire(home);var lock=DatabaseProcessLock.acquire(db)) { assertThat(lock).isNotNull(); }
            }
            if(mode.startsWith("force")) child.destroyForcibly();
            else { child.outputWriter().write("exit\n"); child.outputWriter().flush(); }
            assertThat(child.waitFor(20,TimeUnit.SECONDS)).isTrue();
            if(!mode.startsWith("force")) assertThat(child.exitValue()).isZero();
            try(var life=LifecycleProcessLock.acquire(home);var lock=DatabaseProcessLock.acquire(db)) { assertThat(lock).isNotNull(); }
            assertThat(Files.readAllBytes(preserved)).isEqualTo(before);
            assertThat(new GameService(preserved).players(true)).hasSize(1);
            if(mode.startsWith("prep-")) assertThat(Files.exists(target)).isFalse();
        } finally { if(child.isAlive()) { child.destroyForcibly(); child.waitFor(); } }
    }

    public static class Worker {
        public static void main(String[] args) throws Exception {
            Path db=Path.of(args[0]); String mode=args[1];
            Class.forName("org.sqlite.JDBC");
            var originals=Collections.list(DriverManager.getDrivers());
            for(var driver:originals) DriverManager.deregisterDriver(driver);
            var fault=new FaultDriver(db.getFileName().toString(),mode); DriverManager.registerDriver(fault);
            if(mode.startsWith("cli-")) {
                Throwable failure=catchThrowable(()->jp.hanaawase.Main.execute(new String[]{db.toString(),"player-add","blocked"}));
                assertThat(ExistingDatabaseConnections.cleanupUnconfirmed(failure)).isTrue();
                StringWriter diagnostic=new StringWriter(); failure.printStackTrace(new PrintWriter(diagnostic));
                assertThat(diagnostic.toString()).contains(mode.endsWith("isClosed") ? "injected isClosed" : "injected primary");
                if(mode.contains("rollback")) assertThat(diagnostic.toString()).contains("injected rollback runtime");
                assertThatThrownBy(()->jp.hanaawase.Main.execute(new String[]{db.toString(),"player-add","retry"})).isInstanceOf(IOException.class);
                System.err.println("CLI retained DB lock: "+failure);
                System.out.println("READY"); System.out.flush();
                new BufferedReader(new InputStreamReader(System.in)).readLine(); return;
            }
            var scope=new ApplicationLifecycle(Path.of(System.getProperty("user.home")),db.toString(),
                    mode.startsWith("prep-") ? request->{} : null);
            scope.start();
            if(mode.startsWith("fixed-")) {
                assertThat(scope.state()).isEqualTo(ApplicationLifecycle.State.PREPARED_AWAITING_PERMISSION);
                fault.armed=true;
                if(mode.equals("fixed-setup-close")) assertThatThrownBy(()->scope.withPreparedDatabase(proof->proof.open(false))).isInstanceOf(SQLException.class);
                else {
                    Connection held=scope.withPreparedDatabase(proof->proof.open(false));
                    if(mode.equals("fixed-client-close")) assertThatThrownBy(held::close).isInstanceOf(SQLException.class);
                }
                if(!mode.equals("fixed-close")) assertThatThrownBy(()->scope.withPreparedDatabase(proof->null)).isInstanceOf(IllegalStateException.class);
            }
            boolean unsafe=!(mode.equals("sql") || mode.equals("runtime") || mode.equals("statement-close"));
            if(unsafe) assertThatThrownBy(scope::close).isInstanceOf(SQLException.class);
            else scope.close();
            System.err.println("mode="+mode+" state="+scope.state()+" cause="+scope.cause());
            assertThat(scope.state()).isEqualTo(unsafe ? ApplicationLifecycle.State.CLOSE_UNCONFIRMED : ApplicationLifecycle.State.CLOSED);
            if(mode.equals("fixed-setup-close")) {
                StringWriter diagnostic=new StringWriter(); scope.failure().printStackTrace(new PrintWriter(diagnostic));
                assertThat(diagnostic.toString()).contains("injected primary runtime").contains("injected close");
            }
            assertThatThrownBy(()->scope.withPreparedDatabase(proof->null)).isInstanceOf(IllegalStateException.class);
            if(unsafe && !mode.startsWith("fixed-")) {
                assertThat(scope.cause()).isEqualTo(DatabaseVerifier.Cause.CONNECTION_CLEANUP_UNCONFIRMED);
                assertThat(scope.failure()).isNotNull();
                StringWriter diagnostic=new StringWriter(); scope.failure().printStackTrace(new PrintWriter(diagnostic));
                assertThat(diagnostic.toString()).contains(mode.equals("master-runtime-close") ? "Master integer attribute" : mode.endsWith("isClosed") ? "injected isClosed" : "injected primary");
                if(mode.equals("close-noop")) assertThat(diagnostic.toString()).contains("Connection remains open");
                else if(mode.contains("close")) assertThat(diagnostic.toString()).contains("injected close");
                if(mode.contains("rollback")) assertThat(diagnostic.toString()).contains("injected rollback");
            }
            System.out.println("READY"); System.out.flush();
            new BufferedReader(new InputStreamReader(System.in)).readLine();
            // No automatic recovery. Only process termination releases uncertain resources.
        }
    }

    static class FaultDriver implements Driver {
        final Driver delegate=new org.sqlite.JDBC(); final String target, mode;
        boolean armed;
        FaultDriver(String target,String mode) { this.target=target;this.mode=mode;armed=!mode.startsWith("fixed-"); }
        public Connection connect(String url,Properties info) throws SQLException {
            Connection raw=delegate.connect(url,info); if(raw==null || !(url.contains(target) || mode.startsWith("prep-") && url.contains(".initializing.db"))) return raw;
            return (Connection)Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class<?>[]{Connection.class},(p,m,a)->{
                if(armed && m.getName().equals("close") && mode.equals("close-noop")) return null;
                if(armed && m.getName().equals("close") && mode.contains("close") && !mode.equals("statement-close")) {
                    if(mode.endsWith("runtime")) throw new IllegalStateException("injected close runtime");
                    throw new SQLException("injected close");
                }
                if(armed && mode.endsWith("isClosed") && m.getName().equals("isClosed")) throw new SQLException("injected isClosed");
                Object result=invoke(m,raw,a);
                if(m.getName().equals("createStatement")) return Proxy.newProxyInstance(Statement.class.getClassLoader(),new Class<?>[]{Statement.class},(sp,sm,sa)->{
                    if(mode.equals("statement-close") && sm.getName().equals("close")) {
                        invoke(sm,result,sa); throw new SQLException("injected statement close");
                    }
                    if(armed && sm.getName().equals("executeQuery") && sa[0].equals(mode.contains("setup") ? "PRAGMA foreign_keys" : "PRAGMA user_version")
                            && !mode.equals("fixed-close") && !mode.equals("fixed-client-close") && !mode.equals("master-runtime-close") && !mode.endsWith("isClosed")) {
                        if(mode.contains("sql")) throw new SQLException("injected primary SQL");
                        throw new IllegalArgumentException("injected primary runtime");
                    }
                    if(mode.contains("rollback") && sm.getName().equals("execute") && sa[0].equals("ROLLBACK")) {
                        if(mode.startsWith("sql")) throw new SQLException("injected rollback");
                        throw new IllegalStateException("injected rollback runtime");
                    }
                    return invoke(sm,result,sa);
                });
                return result;
            });
        }
        static Object invoke(Method method,Object target,Object[] args) throws Throwable {
            try { return method.invoke(target,args); } catch(InvocationTargetException failure) { throw failure.getCause(); }
        }
        public boolean acceptsURL(String url) throws SQLException {return delegate.acceptsURL(url);}
        public DriverPropertyInfo[] getPropertyInfo(String u,Properties p) throws SQLException {return delegate.getPropertyInfo(u,p);}
        public int getMajorVersion(){return delegate.getMajorVersion();}
        public int getMinorVersion(){return delegate.getMinorVersion();}
        public boolean jdbcCompliant(){return false;}
        public Logger getParentLogger(){return Logger.getGlobal();}
    }
}
