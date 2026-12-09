package jp.hanaawase.web.lifecycle;

import com.fasterxml.jackson.core.JsonProcessingException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;
import jp.hanaawase.lifecycle.*;

/** Lock-scoped persistence only; never called automatically by startup in STEP05-4-A. */
public final class DatabaseUsageRegistry {
    public enum Kind { PRESENT, MISSING, CORRUPT, INVALID_FORMAT, ACCESS_UNAVAILABLE, UNSUPPORTED_FORMAT, HISTORY_UNKNOWN }
    public enum Outcome { SAVED, REFUSED, NOT_SAVED, UNCONFIRMED }
    public static final class Snapshot {
        private final DatabaseUsageRegistry owner;
        private final Kind kind;
        private final DatabaseUsageRecord record;
        private final byte[] bytes;
        private final Throwable failure;
        private final List<Path> evidence;
        private RegistryRecovery recovery;
        private Snapshot(DatabaseUsageRegistry owner,Kind kind,DatabaseUsageRecord record,byte[] bytes,Throwable failure,List<Path> evidence) {
            this.owner=owner; this.kind=kind; this.record=record; this.bytes=bytes; this.failure=failure; this.evidence=List.copyOf(evidence);
        }
        public Kind kind() { return kind; }
        public DatabaseUsageRecord record() { return record; }
        public Throwable failure() { return failure; }
        public List<Path> evidence() { return evidence; }
        public boolean requiresResolution() { return recovery != null && kind != Kind.PRESENT; }
        public boolean reconstructed() { return recovery != null && recovery.reconstructed(); }
        DatabaseUsageRecord pendingRecovery() { return recovery == null ? null : recovery.pendingRecovery(); }
    }
    public record SaveResult(Outcome outcome, Throwable failure, List<Path> evidence) {
        public SaveResult { evidence=List.copyOf(evidence); }
    }
    interface IO {
        default byte[] read(Path path) throws IOException {
            try(var input=Files.newInputStream(path,LinkOption.NOFOLLOW_LINKS)) { return input.readAllBytes(); }
        }
        default void write(Path path,byte[] bytes) throws IOException {
            try(var channel=FileChannel.open(path,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)) {
                ByteBuffer buffer=ByteBuffer.wrap(bytes); while(buffer.hasRemaining()) channel.write(buffer); channel.force(true);
            }
        }
        default void move(Path source,Path target) throws IOException {
            // Atomic replacement is required, including when target already exists. Never retry without ATOMIC_MOVE.
            Files.move(source,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }
    }
    private final LifecycleProcessLock lifecycle;
    private final Path path;
    private final IO io;
    private boolean writeBlocked;
    public static DatabaseUsageRegistry open(LifecycleProcessLock lifecycle) throws IOException { return new DatabaseUsageRegistry(lifecycle,new IO(){}); }
    DatabaseUsageRegistry(LifecycleProcessLock lifecycle,IO io) throws IOException {
        this.lifecycle=Objects.requireNonNull(lifecycle); this.io=Objects.requireNonNull(io);
        path=lifecycle.home().resolve(".hanaawase/config/database-state.json");
    }
    public Path path() throws IOException { lifecycle.checkHeld(); return path; }
    private void checkPath() throws IOException {
        lifecycle.checkHeld();
        if(!DatabasePaths.database(path.toString()).equals(path)) throw new IOException("Registry path was redirected");
    }
    private List<Path> artifacts() throws IOException {
        try(var files=Files.list(path.getParent())) {
            return files.filter(p->p.getFileName().toString().startsWith("database-state.json."))
                    .filter(p->List.of(".intent",".pending",".previous",".done").stream().anyMatch(s->p.toString().endsWith(s))).sorted().toList();
        } catch(NoSuchFileException missing) { return List.of(); }
    }
    public Snapshot read() throws IOException {
        synchronized(lifecycle) { return readLocked(); }
    }
    private Snapshot readLocked() throws IOException {
        lifecycle.checkHeld();
        List<Path> evidence=List.of();
        try {
            checkPath();
            evidence=artifacts();
            if(evidence.stream().anyMatch(p->p.toString().endsWith(".intent") || p.toString().endsWith(".pending")))
                return snapshot(Kind.HISTORY_UNKNOWN,null,null,null,evidence);
            byte[] bytes;
            try { bytes=io.read(path); } catch(NoSuchFileException missing) { return snapshot(evidence.isEmpty()?Kind.MISSING:Kind.HISTORY_UNKNOWN,null,null,null,evidence); }
            try { return snapshot(Kind.PRESENT,RegistryCodec.decode(bytes),bytes,null,evidence); }
            catch(RegistryCodec.Unsupported unsupported) { return snapshot(Kind.UNSUPPORTED_FORMAT,null,bytes,unsupported,evidence); }
            catch(RegistryCodec.UnknownHistory unknown) { return snapshot(Kind.HISTORY_UNKNOWN,null,bytes,unknown,evidence); }
            catch(JsonProcessingException corrupt) { return snapshot(Kind.CORRUPT,null,bytes,corrupt,evidence); }
            catch(RuntimeException invalid) { return snapshot(Kind.INVALID_FORMAT,null,bytes,invalid,evidence); }
        } catch(IOException | SecurityException failure) { return snapshot(Kind.ACCESS_UNAVAILABLE,null,null,failure,evidence); }
    }
    private Snapshot snapshot(Kind kind,DatabaseUsageRecord record,byte[] bytes,Throwable failure,List<Path> evidence) {
        return new Snapshot(this,kind,record,bytes,failure,evidence);
    }
    /** Only explicit recovery may reconcile an interrupted write or a preserved registry. */
    Snapshot readForRecovery(Path evidenceDirectory) throws IOException {
        synchronized (lifecycle) {
            var observed = readLocked();
            if (observed.kind == Kind.ACCESS_UNAVAILABLE || observed.kind == Kind.UNSUPPORTED_FORMAT)
                throw new IOException("Cannot recover this registry: " + observed.kind, observed.failure);
            checkPath();
            var facts = RegistryRecovery.inspect(path, observed.evidence, evidenceDirectory, io);
            var result = snapshot(observed.kind, facts.base(), facts.mainBytes(), null, observed.evidence);
            result.recovery = facts;
            return result;
        }
    }
    SaveResult saveRecovery(Snapshot expected, DatabaseProcessLock database, DatabaseUsageRecord next) {
        synchronized (lifecycle) { return saveLocked(expected, database, next, true); }
    }
    /** Resolve the receipt of an already published recovery after the caller has reverified its result. */
    SaveResult finishRecovery(Snapshot expected, DatabaseProcessLock database) {
        synchronized (lifecycle) {
            try {
                checkPath(); database.checkHeld();
                if (writeBlocked || expected == null || expected.owner != this || !expected.requiresResolution()
                        || !database.database().toString().equals(expected.record.currentDatabase()))
                    throw new IOException("No matching interrupted recovery");
                expected.recovery.checkPublished();
                recheckRecovery(expected);
                expected.recovery.finishPublished(io);
                var latest = readLocked();
                if (latest.kind != Kind.PRESENT || !latest.record.equals(expected.record))
                    throw new IOException("Recovery receipt could not be confirmed");
                return new SaveResult(Outcome.SAVED, null, expected.evidence);
            } catch (Exception failure) {
                writeBlocked = true;
                return new SaveResult(Outcome.UNCONFIRMED, failure, expected == null ? List.of() : expected.evidence);
            }
        }
    }
    private void recheckRecovery(Snapshot expected) throws IOException {
        checkPath();
        expected.recovery.checkCurrent(path, artifacts(), io);
    }
    /** Caller supplies facts after its own validation/authorization; this method does not decide startup or transitions. */
    public SaveResult save(Snapshot expected,DatabaseProcessLock database,DatabaseUsageRecord next) {
        synchronized(lifecycle) { return saveLocked(expected,database,next); }
    }
    private SaveResult saveLocked(Snapshot expected,DatabaseProcessLock database,DatabaseUsageRecord next) {
        return saveLocked(expected, database, next, false);
    }
    private SaveResult saveLocked(Snapshot expected,DatabaseProcessLock database,DatabaseUsageRecord next,boolean recoveryWrite) {
        var evidence=new ArrayList<Path>(); boolean started=false, publishing=false;
        try {
            checkPath(); Objects.requireNonNull(database).checkHeld(); Objects.requireNonNull(next);
            if(writeBlocked || expected==null || expected.owner!=this
                    || (expected.recovery == null && expected.kind!=Kind.MISSING && expected.kind!=Kind.PRESENT)) throw new IOException("Registry snapshot is unavailable");
            if (expected.recovery != null) {
                if (!recoveryWrite) throw new IOException("Explicit recovery is required");
                recheckRecovery(expected);
                expected.recovery.checkNext(next);
            } else {
                Snapshot latest=read();
                if(latest.kind!=expected.kind || !Arrays.equals(latest.bytes,expected.bytes)) throw new IOException("Registry changed since read");
            }
            checkUpdate(expected.record,next,database);
            byte[] bytes=RegistryCodec.encode(next);
            Files.createDirectories(path.getParent()); checkPath();
            supported();
            String prefix=path.getFileName()+"."+UUID.randomUUID();
            Path intent=path.resolveSibling(prefix+".intent"), previous=path.resolveSibling(prefix+".previous"), candidate=path.resolveSibling(prefix+".pending");
            evidence.add(intent); evidence.add(previous); evidence.add(candidate);
            started=true;
            io.write(intent,bytes); // Complete intended facts survive even if the later candidate write fails.
            if(expected.bytes!=null) io.write(previous,expected.bytes);
            io.write(candidate,bytes);
            lifecycle.checkHeld(); database.checkHeld(); checkPath();
            // Compare again without treating our own intent as an unknown earlier operation.
            byte[] current;
            try { current=io.read(path); } catch(NoSuchFileException missing) { current=null; }
            if(!Arrays.equals(current,expected.bytes)) throw new IOException("Registry changed before replacement");
            if (expected.recovery != null) expected.recovery.checkBeforeMove(path, artifacts(), List.of(intent, previous, candidate), io);
            publishing=true; io.move(candidate,path);
            checkPath();
            if(!Arrays.equals(io.read(path),bytes)) throw new IOException("Registry replacement verification failed");
            if (expected.recovery != null) expected.recovery.retireInterrupted(io);
            // Keep all preimages. A missing completion receipt is never inferred from the current file alone.
            Path done=path.resolveSibling(prefix+".done"); io.move(intent,done); evidence.add(done);
            return new SaveResult(Outcome.SAVED,null,evidence);
        } catch(Exception failure) {
            if(started) writeBlocked=true;
            return new SaveResult(publishing && !(failure instanceof AtomicMoveNotSupportedException)
                    ?Outcome.UNCONFIRMED:started?Outcome.NOT_SAVED:Outcome.REFUSED,failure,evidence);
        }
    }
    private void supported() throws IOException {
        if(!System.getProperty("os.name").startsWith("Windows") || Runtime.version().feature()!=21
                || path.toString().startsWith("\\\\")
                || !path.getFileSystem().provider().getClass().getName().equals("sun.nio.fs.WindowsFileSystemProvider")
                || !Files.getFileStore(path.getParent()).type().equalsIgnoreCase("NTFS"))
            throw new IOException("Atomic registry persistence is unsupported on this platform");
    }
    private static void checkUpdate(DatabaseUsageRecord old,DatabaseUsageRecord next,DatabaseProcessLock lock) throws IOException {
        String target=lock.database().toString();
        if(!DatabasePaths.database(target).equals(lock.database())) throw new IOException("Database lock target changed");
        if(next.revision()!=(old==null?0:Math.addExact(old.revision(),1))) throw new IOException("Invalid revision");
        List<String> used=old==null?List.of():old.usedDatabases();
        List<DatabaseUsageRecord.Event> history=old==null?List.of():old.history();
        if(!prefix(next.usedDatabases(),used) || !prefix(next.history(),history)) throw new IOException("History cannot be removed or rewritten");
        if(old!=null && next.history().size()==history.size()) throw new IOException("Every update requires an appended operation event");
        for(String added:next.usedDatabases().subList(used.size(),next.usedDatabases().size()))
            if(!added.equals(target)) throw new IOException("Used path lacks its database lock");
        for(var added:next.history().subList(history.size(),next.history().size())) {
            if(!added.targetDatabase().equals(target)) throw new IOException("Operation lacks its database lock");
            if(!DatabasePaths.database(added.targetDatabase()).toString().equals(added.targetDatabase())) throw new IOException("Noncanonical operation target");
        }
        if(!Objects.equals(old==null?null:old.currentDatabase(),next.currentDatabase())
                && !target.equals(next.currentDatabase())) throw new IOException("Current database lacks its lock");
    }
    private static <T> boolean prefix(List<T> next,List<T> old) { return next.size()>=old.size() && next.subList(0,old.size()).equals(old); }
}
