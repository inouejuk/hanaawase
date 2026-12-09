package jp.hanaawase.web.lifecycle;

import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import com.sun.nio.file.ExtendedOpenOption;
import jp.hanaawase.lifecycle.*;
import jp.hanaawase.persistence.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static jp.hanaawase.web.lifecycle.DatabaseUsageRecord.*;
import static jp.hanaawase.web.lifecycle.DatabaseUsageRegistry.*;
import static org.assertj.core.api.Assertions.*;

/** Windows/JDK21/NTFS persistence contract. No application startup or real home access. */
@EnabledOnOs(OS.WINDOWS)
class DatabaseUsageRegistryTest {
    Path root,home,db; LifecycleProcessLock life; DatabaseProcessLock lock; DatabaseUsageRegistry registry;
    byte[] original;
    java.nio.file.attribute.FileTime originalModified;
    @BeforeEach void setup() throws Exception {
        Path parent=Path.of("build/phase2-verification/step05-4-A/registry").toAbsolutePath(); Files.createDirectories(parent);
        root=Files.createTempDirectory(parent,"run-"); home=Files.createDirectory(root.resolve("home")); db=root.resolve("saved.db");
        SqliteDatabase.initialize(db,Path.of(".")); new GameService(db).registerPlayer("preserved"); original=Files.readAllBytes(db);
        originalModified=Files.getLastModifiedTime(db);
        life=LifecycleProcessLock.acquire(home); lock=DatabaseProcessLock.acquire(db); registry=DatabaseUsageRegistry.open(life);
    }
    @AfterEach void close() throws Exception {
        try { if(lock!=null) lock.close(); } finally { if(life!=null) life.close(); }
        assertThat(Files.readAllBytes(db)).isEqualTo(original);
        assertThat(Files.getLastModifiedTime(db)).isEqualTo(originalModified);
        for(String suffix:List.of("-journal","-wal","-shm")) assertThat(Files.exists(Path.of(db+suffix))).isFalse();
    }
    Event event(Path target,String stage,String failure) {
        return new Event(UUID.randomUUID(),Action.REGISTER_EXISTING,target.toString(),null,stage,failure,Instant.parse("2026-12-08T00:00:00Z"),null);
    }
    DatabaseUsageRecord ready(long revision,Path target,List<String> used,List<Event> history) {
        return new DatabaseUsageRecord(1,revision,State.READY,target.toString(),used,history.getLast().operationId(),history);
    }
    DatabaseUsageRecord first() { var e=event(db,"COMPLETE",null); return ready(0,db,List.of(db.toString()),List.of(e)); }
    void save(DatabaseUsageRecord record) throws Exception { assertThat(registry.save(registry.read(),lock,record).outcome()).isEqualTo(Outcome.SAVED); }
    byte[] bytes() throws Exception { return Files.readAllBytes(registry.path()); }

    @Test void allFourStatesRoundTripAndReloadWithoutGrantingStartupPermission() throws Exception {
        assertThat(registry.read().kind()).isEqualTo(Kind.MISSING);
        assertThat(Files.exists(home.resolve(".hanaawase"))).isFalse();
        save(DatabaseUsageRecord.unused());
        var start=new Event(UUID.randomUUID(),Action.INITIALIZE,db.toString(),root.resolve("new.initializing.db").toString(),"AUTHORIZATION",null,Instant.now(),null);
        save(new DatabaseUsageRecord(1,1,State.INITIALIZING,null,List.of(),start.operationId(),List.of(start)));
        var done=new Event(start.operationId(),start.action(),start.targetDatabase(),start.temporaryDatabase(),"COMPLETE",null,Instant.now(),null);
        var successful=ready(2,db,List.of(db.toString()),List.of(start,done)); save(successful);
        assertThat(DatabaseUsageRegistry.open(life).read().record()).isEqualTo(successful);
        var failure=event(db,"VALIDATION","verification unavailable");
        var failed=new DatabaseUsageRecord(1,3,State.FAILED,db.toString(),successful.usedDatabases(),failure.operationId(),List.of(start,done,failure)); save(failed);
        assertThat(registry.read().record()).isEqualTo(failed);
        try(var raw=Files.list(registry.path().getParent())) {
            assertThat(raw.filter(p->p.toString().endsWith(".previous")).count()).isEqualTo(3);
        }
    }
    @Test void currentPastAndRecoveryFactsArePreservedEvenWhenPastDatabaseDisappears() throws Exception {
        var first=first(); save(first);
        var failed=event(db,"VALIDATION","old failure retained");
        save(new DatabaseUsageRecord(1,1,State.FAILED,db.toString(),first.usedDatabases(),failed.operationId(),List.of(first.history().getFirst(),failed)));
        Path other=root.resolve("restored.db"); SqliteDatabase.initialize(other,Path.of("."));
        lock.close(); lock=DatabaseProcessLock.acquire(other);
        var backup=new Backup(root.resolve("backup.db").toString(),Instant.now(),db.toString(),1,"checks.txt: valid", "a".repeat(64));
        var recovery=new Recovery(db.toString(),failed.operationId(),Instant.now(),Instant.now(),"REGISTERED",backup,List.of(root.resolve("evidence").toString()));
        var e=new Event(UUID.randomUUID(),Action.REGISTER_RESTORED,other.toString(),null,"COMPLETE",null,Instant.now(),recovery);
        var next=ready(2,other,List.of(db.toString(),other.toString()),List.of(first.history().getFirst(),failed,e)); save(next);
        // Simulate a removed former path without deleting or changing the preserved DB.
        Path former=root.resolve("absent-former.db");
        var encoded=RegistryCodec.encode(next); String json=new String(encoded,java.nio.charset.StandardCharsets.UTF_8)
                .replace(db.toString().replace("\\","\\\\"),former.toString().replace("\\","\\\\"));
        Files.writeString(registry.path(),json);
        var loaded=registry.read(); assertThat(loaded.kind()).isEqualTo(Kind.PRESENT);
        assertThat(loaded.record().history().getLast().recovery().sourceDatabase()).isEqualTo(former.toString());
        assertThat(loaded.record().history().getLast().recovery().backup().sha256()).isEqualTo("a".repeat(64));
        assertThat(loaded.record().history().get(1).failureReason()).isEqualTo("old failure retained");
        assertThat(loaded.record().history().getLast().recovery().sourceOperationId()).isEqualTo(failed.operationId());
    }
    @ParameterizedTest @ValueSource(strings={"empty","corrupt","duplicate","trailing","version0","version2","state","field","revision","overflow","history","nullHistory","date","relative","directory"})
    void abnormalRecordNeverBecomesUnusedAndCannotBeSaved(String fault) throws Exception {
        save(first()); String json=new String(bytes(),java.nio.charset.StandardCharsets.UTF_8); Kind kind=Kind.INVALID_FORMAT;
        switch(fault) {
            case "empty" -> { json=""; kind=Kind.CORRUPT; }
            case "corrupt" -> { json="{"; kind=Kind.CORRUPT; }
            case "duplicate" -> { json=json.replace("\"formatVersion\" : 1","\"formatVersion\" : 1, \"formatVersion\" : 1"); kind=Kind.CORRUPT; }
            case "trailing" -> { json+=" {}"; kind=Kind.CORRUPT; }
            case "version0" -> { json=json.replace("\"formatVersion\" : 1","\"formatVersion\" : 0"); kind=Kind.UNSUPPORTED_FORMAT; }
            case "version2" -> { json=json.replace("\"formatVersion\" : 1","\"formatVersion\" : 2"); kind=Kind.UNSUPPORTED_FORMAT; }
            case "state" -> { json=json.replace("\"READY\"","\"MIGRATING\""); kind=Kind.UNSUPPORTED_FORMAT; }
            case "field" -> json=json.replace("\"formatVersion\" : 1","\"extra\" : 1, \"formatVersion\" : 1");
            case "revision" -> json=json.replace("\"revision\" : 0","\"revision\" : \"0\"");
            case "overflow" -> json=json.replace("\"revision\" : 0","\"revision\" : 9223372036854775808");
            case "history" -> { json=json.replace("\"history\" :","\"lostHistory\" :"); kind=Kind.HISTORY_UNKNOWN; }
            case "nullHistory" -> json=json.substring(0,json.indexOf("\"history\""))+"\"history\" : null }";
            case "date" -> json=json.replace("2026-12-08T00:00:00Z","bad-time");
            case "relative" -> json=json.replace(db.toString().replace("\\","\\\\"),"relative.db");
            case "directory" -> { Files.move(registry.path(),registry.path().resolveSibling("preserved.json")); Files.createDirectory(registry.path()); kind=Kind.ACCESS_UNAVAILABLE; }
        }
        if(!fault.equals("directory")) Files.writeString(registry.path(),json);
        byte[] before=fault.equals("directory")?null:bytes();
        var result=registry.read(); assertThat(result.kind()).isEqualTo(kind); assertThat(result.record()).isNull();
        assertThat(registry.save(result,lock,first()).outcome()).isEqualTo(Outcome.REFUSED);
        if(before!=null) assertThat(bytes()).isEqualTo(before);
    }
    @Test void inaccessibleIsDifferentFromMissingAndNeverCreatesAReplacement() throws Exception {
        save(first()); byte[] before=bytes();
        var denied=new DatabaseUsageRegistry(life,new IO(){ @Override public byte[] read(Path p) throws IOException { throw new AccessDeniedException(p.toString()); }});
        assertThat(denied.read().kind()).isEqualTo(Kind.ACCESS_UNAVAILABLE);
        assertThat(denied.save(denied.read(),lock,first()).outcome()).isEqualTo(Outcome.REFUSED);
        try(var held=FileChannel.open(registry.path(),StandardOpenOption.READ,ExtendedOpenOption.NOSHARE_READ)) {
            assertThat(held.isOpen()).isTrue(); assertThat(registry.read().kind()).isEqualTo(Kind.ACCESS_UNAVAILABLE);
        }
        assertThat(bytes()).isEqualTo(before);
    }
    @ParameterizedTest @ValueSource(strings={"intent","previous","partial","force","moveBefore","moveAfter","verify","receipt"})
    void writeOrReplacementFailurePreservesOldAndForensicFiles(String mode) throws Exception {
        var old=first(); save(old); byte[] before=bytes(); var e=event(db,"COMPLETE",null);
        var next=ready(1,db,old.usedDatabases(),List.of(old.history().getFirst(),e));
        var failing=new DatabaseUsageRegistry(life,new IO(){
            boolean moved;
            @Override public void write(Path p,byte[] b) throws IOException {
                if(mode.equals("intent") && p.toString().endsWith(".intent")) { IO.super.write(p,b); throw new IOException("injected intent close"); }
                if(mode.equals("previous") && p.toString().endsWith(".previous")) throw new IOException("injected previous");
                if(mode.equals("partial") && p.toString().endsWith(".pending")) { IO.super.write(p,Arrays.copyOf(b,b.length/2)); throw new IOException("injected partial"); }
                IO.super.write(p,b);
                if(mode.equals("force") && p.toString().endsWith(".pending")) throw new IOException("injected force/close response");
            }
            @Override public void move(Path source,Path target) throws IOException {
                if(mode.equals("moveBefore")) throw new AtomicMoveNotSupportedException(source.toString(),target.toString(),"injected");
                if(mode.equals("receipt") && source.toString().endsWith(".intent")) throw new IOException("injected receipt");
                IO.super.move(source,target); moved=true;
                if(mode.equals("moveAfter")) throw new IOException("injected lost move response");
            }
            @Override public byte[] read(Path p) throws IOException {
                if(mode.equals("verify") && moved) throw new IOException("injected postmove read"); return IO.super.read(p);
            }
        });
        var result=failing.save(failing.read(),lock,next);
        boolean publishing=Set.of("moveAfter","verify","receipt").contains(mode);
        assertThat(result.outcome()).isEqualTo(publishing?Outcome.UNCONFIRMED:Outcome.NOT_SAVED);
        assertThat(result.failure()).isNotNull();
        assertThat(RegistryCodec.decode(Files.readAllBytes(result.evidence().getFirst()))).isEqualTo(next);
        if(!Set.of("moveAfter","verify","receipt").contains(mode)) assertThat(bytes()).isEqualTo(before);
        else assertThat(RegistryCodec.decode(bytes())).isEqualTo(next);
        if(!mode.equals("intent") && !mode.equals("previous")) assertThat(Files.readAllBytes(result.evidence().get(1))).isEqualTo(before);
        assertThat(DatabaseUsageRegistry.open(life).read().kind()).isEqualTo(Kind.HISTORY_UNKNOWN);
        assertThat(failing.save(failing.read(),lock,next).outcome()).isEqualTo(Outcome.REFUSED);
    }
    @Test void missingMainWithPendingFactsIsHistoryUnknown() throws Exception {
        Files.createDirectories(registry.path().getParent()); Files.writeString(registry.path().resolveSibling("database-state.json.abandoned.intent"),"incomplete");
        assertThat(registry.read().kind()).isEqualTo(Kind.HISTORY_UNKNOWN);
        assertThat(registry.save(registry.read(),lock,DatabaseUsageRecord.unused()).outcome()).isEqualTo(Outcome.REFUSED);
        assertThat(Files.exists(registry.path())).isFalse();
    }
    @Test void missingMainWithPastSaveEvidenceIsNotAFreshMissingRecord() throws Exception {
        save(first()); var observed=registry.read(); assertThat(observed.evidence()).isNotEmpty();
        Files.move(registry.path(),root.resolve("preserved-registry.json"));
        var missing=registry.read(); assertThat(missing.kind()).isEqualTo(Kind.HISTORY_UNKNOWN);
        assertThat(missing.evidence()).containsAll(observed.evidence());
        assertThat(registry.save(missing,lock,DatabaseUsageRecord.unused()).outcome()).isEqualTo(Outcome.REFUSED);
    }
    @Test void lockScopeAndSnapshotCannotBeForgedOrReused() throws Exception {
        var missing=registry.read();
        assertThat(registry.save(missing,null,first()).outcome()).isEqualTo(Outcome.REFUSED);
        assertThat(Files.exists(home.resolve(".hanaawase"))).isFalse();
        var other=DatabaseUsageRegistry.open(life);
        assertThat(other.save(missing,lock,first()).outcome()).isEqualTo(Outcome.REFUSED);
        save(first()); assertThat(registry.save(missing,lock,first()).outcome()).isEqualTo(Outcome.REFUSED);
        var snapshot=registry.read(); lock.close();
        assertThat(registry.save(snapshot,lock,first()).outcome()).isEqualTo(Outcome.REFUSED);
        life.close(); assertThatThrownBy(registry::read).isInstanceOf(IOException.class);
        assertThat(registry.save(snapshot,lock,first()).outcome()).isEqualTo(Outcome.REFUSED);
    }
    @Test void twoInstancesSharingOneLifecycleCannotLoseAnUpdate() throws Exception {
        var old=first(); save(old);
        var firstRead=new CountDownLatch(1); var bothRead=new CountDownLatch(2); var bothCompared=new CountDownLatch(2);
        var firstDone=new CountDownLatch(1); var armed=new java.util.concurrent.atomic.AtomicBoolean();
        var reads=ThreadLocal.withInitial(()->0);
        IO schedule=new IO(){
            @Override public byte[] read(Path p) throws IOException {
                byte[] data=IO.super.read(p);
                if(armed.get()) {
                    int count=reads.get()+1; reads.set(count);
                    if(count==1) { firstRead.countDown(); rendezvous(bothRead); }
                    if(count==2) rendezvous(bothCompared);
                }
                return data;
            }
            private void rendezvous(CountDownLatch latch) throws IOException {
                latch.countDown();
                // A serial implementation may enter alone; a concurrent implementation is
                // deliberately allowed to compare the same old bytes before either publishes.
                try { latch.await(2,TimeUnit.SECONDS); }
                catch(InterruptedException failure) { Thread.currentThread().interrupt(); throw new IOException(failure); }
            }
            @Override public void move(Path source,Path target) throws IOException {
                if(target.equals(registry.path()) && Thread.currentThread().getName().equals("registry-writer-B")) {
                    try { if(!firstDone.await(15,TimeUnit.SECONDS)) throw new IOException("first writer did not finish"); }
                    catch(InterruptedException failure) { Thread.currentThread().interrupt(); throw new IOException(failure); }
                }
                IO.super.move(source,target);
                if(source.toString().endsWith(".intent") && Thread.currentThread().getName().equals("registry-writer-A")) firstDone.countDown();
            }
        };
        var a=new DatabaseUsageRegistry(life,schedule); var b=new DatabaseUsageRegistry(life,schedule);
        var sa=a.read(); var sb=b.read();
        var ea=event(db,"A",null); var eb=event(db,"B",null);
        var na=ready(1,db,old.usedDatabases(),List.of(old.history().getFirst(),ea));
        var nb=ready(1,db,old.usedDatabases(),List.of(old.history().getFirst(),eb));
        var fa=new FutureTask<SaveResult>(()->a.save(sa,lock,na)); var fb=new FutureTask<SaveResult>(()->b.save(sb,lock,nb));
        armed.set(true); Thread ta=Thread.ofPlatform().name("registry-writer-A").start(fa);
        assertThat(firstRead.await(10,TimeUnit.SECONDS)).isTrue();
        Thread tb=Thread.ofPlatform().name("registry-writer-B").start(fb);
        try {
            assertThat(fa.get(30,TimeUnit.SECONDS).outcome()).isEqualTo(Outcome.SAVED);
            assertThat(fb.get(30,TimeUnit.SECONDS).outcome()).isEqualTo(Outcome.REFUSED);
            assertThat(registry.read().record()).isEqualTo(na);
        } finally { ta.join(30000); tb.join(30000); }
    }
    @ParameterizedTest @ValueSource(strings={"history","used","target","revision","noEvent"})
    void saveCannotDropHistoryOrUseAnotherDatabaseLock(String fault) throws Exception {
        var first=first(); save(first); byte[] before=bytes(); Path other=root.resolve("other.db");
        var e=event(db,"COMPLETE",null); List<Event> history=List.of(first.history().getFirst(),e);
        var next=switch(fault) {
            case "history" -> ready(1,db,first.usedDatabases(),List.of(e));
            case "used" -> ready(1,other,List.of(other.toString()),List.of(first.history().getFirst(),event(other,"COMPLETE",null)));
            case "target" -> ready(1,db,first.usedDatabases(),List.of(first.history().getFirst(),event(other,"VALIDATION",null),e));
            case "revision" -> ready(0,db,first.usedDatabases(),history);
            default -> ready(1,db,first.usedDatabases(),first.history());
        };
        assertThat(registry.save(registry.read(),lock,next).outcome()).isEqualTo(Outcome.REFUSED); assertThat(bytes()).isEqualTo(before);
    }
    @ParameterizedTest @ValueSource(strings={"lifecycle","database"})
    void separateJvmCannotAccessOrUpdateRegistryWhileOwnerHoldsNecessaryLock(String held) throws Exception {
        save(first()); byte[] before=bytes(); Path registryPath=registry.path();
        if(held.equals("database")) life.close();
        runChild(home,db,1);
        assertThat(Files.readAllBytes(registryPath)).isEqualTo(before);
        lock.close(); life.close();
        runChild(home,db,0);
        assertThat(RegistryCodec.decode(Files.readAllBytes(registryPath)).revision()).isEqualTo(1);
    }
    private void runChild(Path childHome,Path target,int code) throws Exception {
        Path tmp=Files.createDirectories(root.resolve("child-tmp")); Path log=root.resolve("child-"+UUID.randomUUID()+".log");
        var command=List.of(Path.of(System.getProperty("java.home"),"bin/java").toString(),"-Duser.home="+childHome,
                "-Djava.io.tmpdir="+tmp,"-Dorg.sqlite.tmpdir="+tmp,"-cp",System.getProperty("java.class.path"),Worker.class.getName(),target.toString());
        Process child=new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try { assertThat(child.waitFor(30,TimeUnit.SECONDS)).isTrue(); assertThat(child.exitValue()).withFailMessage(Files.readString(log)).isEqualTo(code); }
        finally { if(child.isAlive()) {child.destroyForcibly(); child.waitFor();} }
    }
    public static class Worker {
        public static void main(String[] args) {
            try(var life=LifecycleProcessLock.acquire(Path.of(System.getProperty("user.home")))) {
                var registry=DatabaseUsageRegistry.open(life); var snapshot=registry.read(); Path target=Path.of(args[0]);
                try(var lock=DatabaseProcessLock.acquire(target)) {
                    var old=snapshot.record(); var history=new ArrayList<>(old.history());
                    history.add(new Event(UUID.randomUUID(),Action.REGISTER_EXISTING,target.toString(),null,"COMPLETE",null,Instant.now(),null));
                    var next=new DatabaseUsageRecord(1,old.revision()+1,State.READY,target.toString(),old.usedDatabases(),history.getLast().operationId(),history);
                    if(registry.save(snapshot,lock,next).outcome()!=Outcome.SAVED) throw new IOException("save failed");
                }
            } catch(Exception failure) { failure.printStackTrace(); System.exit(1); }
        }
    }
}
