package jp.hanaawase.persistence;

import java.sql.*;
import java.util.*;
import java.util.regex.Pattern;

/** Trusted SQL is executed in memory only. Target structure is inspected, never probed by writes. */
final class DatabaseSchema {
    private static final Pattern TOKEN = Pattern.compile(
            "--[^\\r\\n]*|/\\*[\\s\\S]*?\\*/|'(?:''|[^'])*'|\"(?:\"\"|[^\"])*\"|`(?:``|[^`])*`|\\[[^]]*]|[\\p{L}_][\\p{L}\\p{N}_]*|0[xX][0-9a-fA-F]+|(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?|>=|<=|<>|!=|==|\\|\\||[^\\s]"
    );
    private final Map<String, List<List<String>>> metadata;
    private final Map<String, List<String>> definitions;
    private final List<String> dataChecks;

    DatabaseSchema(String masterSql, String gameSql) throws SQLException {
        try (var reference = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            for (String source : List.of(masterSql, gameSql)) {
                var statement = new ArrayList<String>();
                for (String token : rawTokens(source)) {
                    if (token.equals(";")) {
                        if (statement.size() > 2 && statement.get(0).equalsIgnoreCase("CREATE")
                                && (statement.get(1).equalsIgnoreCase("TABLE") || statement.get(1).equalsIgnoreCase("INDEX"))) {
                            DatabaseVerifier.execute(reference, String.join(" ", statement));
                        }
                        statement.clear();
                    } else statement.add(token);
                }
            }
            metadata = metadata(reference);
            definitions = definitions(reference);
            var checks = new ArrayList<String>();
            for (var table : DatabaseVerifier.rows(reference, "SELECT name,sql FROM sqlite_schema WHERE type='table'")) {
                String name = quote(table.getFirst());
                var tokens = rawTokens(table.get(1));
                for (int i = 0; i < tokens.size(); i++) if (tokens.get(i).equalsIgnoreCase("CHECK")) {
                    int depth = 1; var expression = new ArrayList<String>();
                    if (!tokens.get(++i).equals("(")) throw new SQLException("Invalid trusted CHECK expression");
                    while (depth > 0 && ++i < tokens.size()) {
                        String token = tokens.get(i);
                        if (token.equals("(")) depth++;
                        if (token.equals(")")) depth--;
                        if (depth > 0) expression.add(token);
                    }
                    if (depth != 0) throw new SQLException("Unbalanced trusted CHECK expression");
                    checks.add("SELECT 1 FROM " + name + " WHERE NOT (" + String.join(" ", expression) + ") LIMIT 1");
                }
                for (var column : DatabaseVerifier.rows(reference, "PRAGMA table_xinfo(" + name + ")")) {
                    if (column.get(3).equals("1")) checks.add("SELECT 1 FROM " + name + " WHERE typeof(" + quote(column.get(1)) + ")='null' LIMIT 1");
                }
            }
            dataChecks = List.copyOf(checks);
            long tables = DatabaseVerifier.rows(reference,
                    "SELECT name FROM sqlite_schema WHERE type='table' AND name NOT LIKE 'sqlite_%'").size();
            if (tables != 8) throw new SQLException("Trusted reference must describe exactly eight tables");
        }
    }

    void check(Connection target) throws SQLException {
        if (!metadata.equals(metadata(target))) throw new IllegalStateException("Required schema metadata differs");
        if (!definitions.equals(definitions(target))) {
            // Do not claim non-equivalent semantics when our deliberately limited matcher cannot prove them.
            throw new SQLException("Schema definition equivalence unverified", "SCHEMA_UNVERIFIABLE");
        }
    }

    void checkData(Connection target) throws SQLException {
        for (String check : dataChecks) {
            if (!DatabaseVerifier.rows(target, check).isEmpty()) throw new IllegalStateException("Stored data violates required constraints");
        }
    }

    private static String quote(String name) { return "\"" + name.replace("\"", "\"\"") + "\""; }

    private static Map<String, List<List<String>>> metadata(Connection connection) throws SQLException {
        var result = new TreeMap<String, List<List<String>>>();
        var objects = DatabaseVerifier.rows(connection,
                "SELECT type,name,tbl_name FROM sqlite_schema WHERE name NOT LIKE 'sqlite_%' ORDER BY type,name");
        result.put("objects", objects);
        for (var table : objects) if (table.get(0).equals("table")) {
            String name = table.get(1);
            var columns = new ArrayList<List<String>>();
            for (var source : DatabaseVerifier.rows(connection, "PRAGMA table_xinfo(" + quote(name) + ")")) {
                var column = new ArrayList<>(source);
                if (column.get(4) != null) column.set(4, String.join("\u001f", canonicalTokens(column.get(4))));
                columns.add(Collections.unmodifiableList(column));
            }
            result.put(name + ":columns", List.copyOf(columns));
            result.put(name + ":foreign_keys", DatabaseVerifier.rows(connection, "PRAGMA foreign_key_list(" + quote(name) + ")"));
            var indices = DatabaseVerifier.rows(connection, "PRAGMA index_list(" + quote(name) + ")");
            var canonicalIndices = new ArrayList<List<String>>();
            for (var index : indices) {
                canonicalIndices.add(index.subList(1, index.size())); // Index enumeration position is not a constraint.
                result.put(name + ":index:" + index.get(1), DatabaseVerifier.rows(connection,
                        "PRAGMA index_xinfo(" + quote(index.get(1)) + ")"));
            }
            canonicalIndices.sort(Comparator.comparing(Object::toString));
            result.put(name + ":indices", List.copyOf(canonicalIndices));
        }
        return Collections.unmodifiableMap(result);
    }

    private static Map<String, List<String>> definitions(Connection connection) throws SQLException {
        var result = new TreeMap<String, List<String>>();
        for (var object : DatabaseVerifier.rows(connection,
                "SELECT type,name,sql FROM sqlite_schema WHERE name NOT LIKE 'sqlite_%' ORDER BY type,name")) {
            result.put(object.get(0) + ":" + object.get(1), canonicalTokens(object.get(2)));
        }
        return Collections.unmodifiableMap(result);
    }

    private static List<String> canonicalTokens(String sql) {
            var tokens = new ArrayList<String>();
            String previous = "";
            for (String token : rawTokens(sql)) {
                if (token.equals(";")) continue;
                char first = token.charAt(0);
                if (first == '\'' ) tokens.add(token); // Literal values are case-sensitive and never rewritten.
                else if (first == '\"' || first == '`' || first == '[') {
                    String unquoted = token.substring(1, token.length() - 1);
                    if (first != '[') unquoted = unquoted.replace("" + first + first, "" + first);
                    // Only these DDL positions prove an object identifier. In expressions and
                    // DEFAULT, double quotes can denote SQLite fallback string literals.
                    boolean objectName = previous.equals("table") || previous.equals("index") || previous.equals("references");
                    if (objectName && unquoted.matches("[A-Za-z_][A-Za-z_0-9]*")) tokens.add(asciiLower(unquoted));
                    else tokens.add(token);
                } else tokens.add(asciiLower(token));
                previous = asciiLower(token);
            }
            return List.copyOf(tokens);
    }

    private static String asciiLower(String token) {
        var result = new StringBuilder(token.length());
        for (char c : token.toCharArray()) result.append(c >= 'A' && c <= 'Z' ? (char)(c + ('a' - 'A')) : c);
        return result.toString();
    }

    private static List<String> rawTokens(String sql) {
        if (sql == null) return List.of();
        var result = new ArrayList<String>();
        var matcher = TOKEN.matcher(sql);
        while (matcher.find()) {
            String token = matcher.group();
            if (!token.startsWith("--") && !token.startsWith("/*")) result.add(token);
        }
        return result;
    }
}
