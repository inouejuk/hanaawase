package jp.hanaawase.web.lifecycle;

import com.fasterxml.jackson.core.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.io.IOException;
import java.time.Instant;
import java.util.*;
import static jp.hanaawase.web.lifecycle.DatabaseUsageRecord.*;

/** Strict JSON boundary; no coercion, default values, or discarded future fields. */
final class RegistryCodec {
    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    static final class Unsupported extends IllegalArgumentException { private static final long serialVersionUID=1L; }
    static final class UnknownHistory extends IllegalArgumentException { private static final long serialVersionUID=1L; }
    static DatabaseUsageRecord decode(byte[] bytes) throws IOException {
        JsonNode n=JSON.readTree(bytes);
        if(n==null || n.isMissingNode()) throw new JsonParseException((JsonParser)null,"Empty registry");
        if(!n.isObject()) throw new IllegalArgumentException("Expected registry object");
        if(number(n.get("formatVersion"))!=1) throw new Unsupported();
        if(!n.has("history") || !n.has("usedDatabases")) throw new UnknownHistory();
        fields(n,"formatVersion","revision","state","currentDatabase","usedDatabases","operationId","history");
        return new DatabaseUsageRecord(1,number(n.get("revision")),choice(State.class,n.get("state")),
                optional(n.get("currentDatabase")),strings(n.get("usedDatabases")),id(n.get("operationId")),events(n.get("history")));
    }
    private static List<Event> events(JsonNode array) {
        array(array); var result=new ArrayList<Event>();
        for(JsonNode n:array) {
            fields(n,"operationId","action","targetDatabase","temporaryDatabase","stage","failureReason","at","recovery");
            result.add(new Event(id(n.get("operationId")),choice(Action.class,n.get("action")),string(n.get("targetDatabase")),
                    optional(n.get("temporaryDatabase")),string(n.get("stage")),optional(n.get("failureReason")),time(n.get("at")),recovery(n.get("recovery"))));
        }
        return List.copyOf(result);
    }
    private static Recovery recovery(JsonNode n) {
        if(n.isNull()) return null;
        fields(n,"sourceDatabase","sourceOperationId","restoredAt","registeredAt","result","backup","evidence");
        return new Recovery(string(n.get("sourceDatabase")),id(n.get("sourceOperationId")),n.get("restoredAt").isNull()?null:time(n.get("restoredAt")),
                time(n.get("registeredAt")),string(n.get("result")),backup(n.get("backup")),strings(n.get("evidence")));
    }
    private static Backup backup(JsonNode n) {
        if(n.isNull()) return null;
        fields(n,"path","takenAt","sourceDatabase","schemaVersion","validationRecord","sha256");
        long version=number(n.get("schemaVersion"));
        if(version!=1) throw new Unsupported();
        return new Backup(string(n.get("path")),time(n.get("takenAt")),string(n.get("sourceDatabase")),1,
                string(n.get("validationRecord")),optional(n.get("sha256")));
    }
    static byte[] encode(DatabaseUsageRecord record) throws IOException {
        ObjectNode n=JSON.createObjectNode(); n.put("formatVersion",record.formatVersion()); n.put("revision",record.revision());
        n.put("state",record.state().name()); n.put("currentDatabase",record.currentDatabase());
        strings(n.putArray("usedDatabases"),record.usedDatabases()); n.put("operationId",record.operationId()==null?null:record.operationId().toString());
        ArrayNode history=n.putArray("history");
        for(Event e:record.history()) {
            ObjectNode h=history.addObject(); h.put("operationId",e.operationId().toString()); h.put("action",e.action().name());
            h.put("targetDatabase",e.targetDatabase()); h.put("temporaryDatabase",e.temporaryDatabase()); h.put("stage",e.stage());
            h.put("failureReason",e.failureReason()); h.put("at",e.at().toString());
            Recovery r=e.recovery();
            if(r==null) h.putNull("recovery");
            else {
                ObjectNode x=h.putObject("recovery"); x.put("sourceDatabase",r.sourceDatabase());
                x.put("sourceOperationId",r.sourceOperationId()==null?null:r.sourceOperationId().toString());
                x.put("restoredAt",r.restoredAt()==null?null:r.restoredAt().toString()); x.put("registeredAt",r.registeredAt().toString());
                x.put("result",r.result()); strings(x.putArray("evidence"),r.evidence());
                Backup b=r.backup();
                if(b==null) x.putNull("backup");
                else {
                    ObjectNode y=x.putObject("backup"); y.put("path",b.path()); y.put("takenAt",b.takenAt().toString());
                    y.put("sourceDatabase",b.sourceDatabase()); y.put("schemaVersion",b.schemaVersion());
                    y.put("validationRecord",b.validationRecord()); y.put("sha256",b.sha256());
                }
            }
        }
        return JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(n);
    }
    private static void fields(JsonNode n,String... names) {
        if(!n.isObject()) throw new IllegalArgumentException("Expected object");
        var actual=new HashSet<String>(); n.fieldNames().forEachRemaining(actual::add);
        if(!actual.equals(Set.of(names))) throw new IllegalArgumentException("Unknown or missing registry fields");
    }
    private static String string(JsonNode n) { if(!n.isTextual()) throw new IllegalArgumentException("Expected string"); return n.textValue(); }
    private static String optional(JsonNode n) { return n.isNull()?null:string(n); }
    private static long number(JsonNode n) {
        if(!n.isIntegralNumber() || !n.canConvertToLong()) throw new IllegalArgumentException("Expected integer"); return n.longValue();
    }
    private static UUID id(JsonNode n) {
        if(n.isNull()) return null;
        String s=string(n); UUID id=UUID.fromString(s);
        if(!id.toString().equals(s)) throw new IllegalArgumentException("Noncanonical UUID"); return id;
    }
    private static Instant time(JsonNode n) { return Instant.parse(string(n)); }
    private static <T extends Enum<T>> T choice(Class<T> type,JsonNode n) {
        String s=string(n); try { return Enum.valueOf(type,s); } catch(IllegalArgumentException invalid) { throw new Unsupported(); }
    }
    private static void array(JsonNode n) { if(!n.isArray()) throw new IllegalArgumentException("Expected array"); }
    private static List<String> strings(JsonNode n) { array(n); var r=new ArrayList<String>(); for(JsonNode x:n) r.add(string(x)); return List.copyOf(r); }
    private static void strings(ArrayNode n,List<String> values) { values.forEach(n::add); }
}
