package jp.hanaawase.web.lifecycle;

import com.fasterxml.jackson.core.*;
import com.fasterxml.jackson.databind.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.Connection;
import java.time.*;
import java.util.*;
import jp.hanaawase.lifecycle.DatabasePaths;
import jp.hanaawase.persistence.ValidatedDatabase;
import static jp.hanaawase.web.lifecycle.RecoveryFiles.*;

/** Compares the manual backup ticket, sqlite3 report and restore receipt to both locked files. */
final class BackupEvidence {
    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private BackupEvidence() {}

    static RecoveryFiles.Restore verify(Path source, ValidatedDatabase backupDb, ValidatedDatabase targetDb,
                                        Path evidence, DatabaseUsageRecord.Backup completed) throws Exception {
        Path backup = backupDb.path(), target = targetDb.path();
        require(evidence != null && evidence.isAbsolute() && evidence.equals(evidence.toRealPath()), "保全資料には正規化したディレクトリを指定してください");
        Path info = fixedFile(Path.of(backup + ".info.json"));
        Path checks = fixedFile(Path.of(backup + ".checks.txt"));
        Path receipt = fixedFile(evidence.resolve("restore.json"));
        var acquired = json(info);
        var restored = json(receipt);
        path(acquired, "sourceDb", source); path(acquired, "backupDb", backup);
        path(restored, "sourceDb", source); path(restored, "backupDb", backup); path(restored, "restoredDb", target);
        var version = acquired.path("userVersion");
        require(version.isIntegralNumber() && version.canConvertToInt() && version.intValue() == 1, "取得記録の版が一致しません");
        require(!value(acquired, "method").isBlank() && "SQLとアプリの読取り確認に合格".equals(value(acquired, "validation")),
                "取得方法または検証合格の記録を確認できません");
        Instant takenAt = OffsetDateTime.parse(value(acquired, "createdAt")).toInstant();
        Instant restoredAt = OffsetDateTime.parse(value(restored, "restoredAt")).toInstant();
        require(!restoredAt.isBefore(takenAt) && !restoredAt.isAfter(Instant.now()), "取得日時と復元日時が一致しません");
        String hash = digest(backup);
        if (acquired.has("sha256")) require(hash.equalsIgnoreCase(value(acquired, "sha256")), "取得時のSHA-256が一致しません");
        require(hash.equalsIgnoreCase(value(restored, "sha256")), "手動コピー記録のSHA-256が一致しません");
        if (completed == null) require(digest(target).equals(hash), "復元コピーとバックアップが一致しません");
        try (var connection = backupDb.open(false)) {
            var expected = checkReport(connection);
            try (var lines = Files.lines(checks, StandardCharsets.UTF_8)) {
                var actual = new ArrayDeque<>(lines.map(line -> line.replace("\uFEFF", "").strip().replaceAll("\\s+", " "))
                        .filter(line -> !line.isEmpty() && !line.matches("[- ]+")).toList());
                for (var section : expected) {
                    // sqlite3 versions differ on printing a header for a query that returned no rows.
                    if (section.size() == 1 && !section.getFirst().equals(actual.peekFirst())) continue;
                    for (String line : section)
                        require(line.equals(actual.pollFirst()), "取得時のSQLite検査ログがバックアップと一致しません");
                }
                require(actual.isEmpty(), "取得時のSQLite検査ログに不明な行があります");
            }
        }
        // The original target identity allows replay after normal use has changed its contents.
        String validation = "info=" + digest(info) + ";checks=" + digest(checks) + ";restore=" + digest(receipt)
                + ";fileId=" + DatabasePaths.fileIdentity(target);
        var facts = new DatabaseUsageRecord.Backup(backup.toString(), takenAt, source.toString(), 1, validation, hash);
        require(completed == null || facts.equals(completed), "登録済みの復元結果・資料と一致しません");
        return new RecoveryFiles.Restore(facts, restoredAt, List.of(info.toString(), checks.toString(), receipt.toString()));
    }

    // Same ordered SQL as the manual's sqlite3 -header -column acquisition report.
    static List<List<String>> checkReport(Connection connection) throws Exception {
        String queries;
        try (var input = BackupEvidence.class.getResourceAsStream("/db-bootstrap/backup-checks.sql")) {
            if (input == null) throw new IOException("バックアップ検査SQLを読み込めません");
            queries = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        var sections = new ArrayList<List<String>>();
        try (var statement = connection.createStatement()) {
            for (String sql : queries.split(";")) {
                if (sql.isBlank()) continue;
                try (var rows = statement.executeQuery(sql)) {
                    var section = new ArrayList<String>();
                    int columns = rows.getMetaData().getColumnCount();
                    var header = new StringJoiner(" ");
                    for (int i = 1; i <= columns; i++) header.add(rows.getMetaData().getColumnLabel(i));
                    section.add(header.toString());
                    while (rows.next()) {
                        var row = new StringJoiner(" ");
                        for (int i = 1; i <= columns; i++) row.add(rows.getString(i));
                        section.add(row.toString());
                    }
                    sections.add(section);
                }
            }
        }
        return sections;
    }
    private static Path fixedFile(Path path) throws IOException {
        require(normalized(path).equals(path) && Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS), "保全資料のパスが不正です: " + path);
        return path;
    }
    private static JsonNode json(Path path) throws IOException {
        try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            var data = JSON.readTree(input);
            require(data != null && data.isObject(), "保全資料のJSON形式が不正です");
            return data;
        }
    }
    private static String value(JsonNode node, String field) throws IOException {
        require(node.path(field).isTextual(), "保全資料に必要な値がありません: " + field);
        return node.get(field).textValue();
    }
    private static void path(JsonNode node, String field, Path expected) throws IOException {
        require(normalized(Path.of(value(node, field))).equals(expected), "保全資料のパスが一致しません: " + field);
    }
}
