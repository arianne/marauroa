/***************************************************************************
 *                   (C) Copyright 2026 - Marauroa                         *
 ***************************************************************************/
package marauroa.tools.h2;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;

/**
 * Captures and compares the logical schema, data digest, and sequence state of
 * an H2 database, independent of the physical file format or driver version.
 *
 * <p>This is migration-only tooling. It is not a DAO framework and does not
 * invoke application startup paths.
 */
public final class H2MigrationManifest {

    private static final Set<String> STATUS_DOMAIN = new HashSet<>();
    static {
        STATUS_DOMAIN.add("active");
        STATUS_DOMAIN.add("inactive");
        STATUS_DOMAIN.add("banned");
        STATUS_DOMAIN.add("merged");
    }

    private H2MigrationManifest() {
    }

    /**
     * Captures the canonical logical state of the database.
     *
     * @param connection      an open JDBC connection to the source database
     * @param expectedVersion the numeric version string expected (e.g. "1.4.198")
     * @return properties describing schema, data, and sequence state
     * @throws SQLException on database access errors
     * @throws IOException  on hashing errors
     */
    public static Properties capture(Connection connection, String expectedVersion)
            throws SQLException, IOException {
        Properties props = new Properties();

        // --- Version verification ---
        String actualVersion = detectNumericVersion(connection);
        props.setProperty("capture.driver.version", actualVersion);
        props.setProperty("capture.driver.expected", expectedVersion);
        if (!actualVersion.equals(expectedVersion)) {
            throw new IllegalStateException("Driver version mismatch: expected="
                    + expectedVersion + " actual=" + actualVersion);
        }

        // --- Schema signature ---
        List<String> tables = listApplicationTables(connection);
        props.setProperty("schema.tables", String.join(",", tables));
        List<String> schemaLines = captureSchema(connection, tables);
        props.setProperty("schema.signature", String.join("\n", schemaLines));

        // --- Row counts and data digests ---
        for (String table : tables) {
            long count = rowCount(connection, table);
            props.setProperty("data." + table + ".count", Long.toString(count));
            String digest = dataDigest(connection, table);
            props.setProperty("data." + table + ".digest", digest);
        }

        // --- Sequence / identity state ---
        Map<String, Long> sequences = captureSequences(connection);
        for (Map.Entry<String, Long> entry : sequences.entrySet()) {
            props.setProperty("seq." + entry.getKey(), Long.toString(entry.getValue()));
        }
        for (Map.Entry<String, Long> entry : captureIdentityIncrements(connection).entrySet()) {
            props.setProperty("seq.increment." + entry.getKey(), Long.toString(entry.getValue()));
        }

        // --- Max IDs for auto-increment tables ---
        for (String table : tables) {
            Long maxId = maxPrimaryKeyValue(connection, table);
            if (maxId != null) {
                props.setProperty("maxid." + table, Long.toString(maxId));
            }
        }

        return props;
    }

    /**
     * Asserts that the logical content of {@code migrated} matches what was
     * captured in {@code source} properties.
     *
     * @param source   properties captured from the source database
     * @param migrated an open connection to the migrated database
     * @throws SQLException           on database access errors
     * @throws IOException            on hashing errors
     * @throws AssertionError         on any logical mismatch
     */
    public static void assertPreserved(Properties source, Connection migrated)
            throws SQLException, IOException {
        String migratedVersion = detectNumericVersion(migrated);
        String expectedNew = source.getProperty("import.expected.driver.version");
        if (expectedNew != null && !migratedVersion.equals(expectedNew)) {
            throw new AssertionError("Migrated driver version mismatch: expected="
                    + expectedNew + " actual=" + migratedVersion);
        }

        // Schema tables must match
        String sourceTables = source.getProperty("schema.tables", "");
        List<String> expected = new ArrayList<>();
        for (String t : sourceTables.split(",")) {
            if (!t.isBlank()) expected.add(t.trim());
        }
        List<String> actual = listApplicationTables(migrated);
        if (!expected.equals(actual)) {
            throw new AssertionError("Table list mismatch.\nExpected: " + expected
                    + "\nActual:   " + actual);
        }

        // Schema signature must match (allowing normalized deduplication of old H2 index entries)
        List<String> expectedSchema = new ArrayList<>();
        for (String line : source.getProperty("schema.signature", "").split("\n")) {
            if (!line.isBlank()) expectedSchema.add(line.trim());
        }
        List<String> actualSchema = captureSchema(migrated, actual);
        if (!expectedSchema.equals(actualSchema)) {
            List<String> missing = new ArrayList<>(expectedSchema);
            missing.removeAll(actualSchema);
            List<String> extra = new ArrayList<>(actualSchema);
            extra.removeAll(expectedSchema);
            throw new AssertionError("Schema signature mismatch.\nMissing: " + missing
                    + "\nExtra:   " + extra);
        }

        // QUALITY-4: require at least one table's data to have been captured
        long coveredTables = actual.stream()
                .filter(t -> source.getProperty("data." + t + ".count") != null
                        || source.getProperty("data." + t + ".digest") != null)
                .count();
        if (coveredTables == 0) {
            throw new AssertionError(
                    "Source capture properties contain no data counts or digests — cannot verify data preservation");
        }

        // Row counts and data digests
        List<String> countMismatches = new ArrayList<>();
        List<String> digestMismatches = new ArrayList<>();
        for (String table : actual) {
            String expectedCount = source.getProperty("data." + table + ".count");
            if (expectedCount != null) {
                long actualCount = rowCount(migrated, table);
                if (!expectedCount.equals(Long.toString(actualCount))) {
                    countMismatches.add(table + ": expected=" + expectedCount + " actual=" + actualCount);
                }
            }
            String expectedDigest = source.getProperty("data." + table + ".digest");
            if (expectedDigest != null) {
                String actualDigest = dataDigest(migrated, table);
                if (!expectedDigest.equals(actualDigest)) {
                    digestMismatches.add(table + ": expected=" + expectedDigest + " actual=" + actualDigest);
                }
            }
        }
        if (!countMismatches.isEmpty()) {
            throw new AssertionError("Row count mismatches: " + countMismatches);
        }
        if (!digestMismatches.isEmpty()) {
            throw new AssertionError("Data digest mismatches: " + digestMismatches);
        }

        // Max IDs must be preserved
        List<String> idMismatches = new ArrayList<>();
        for (String key : source.stringPropertyNames()) {
            if (key.startsWith("maxid.")) {
                String table = key.substring("maxid.".length());
                Long migratedMax = maxPrimaryKeyValue(migrated, table);
                if (migratedMax == null || !source.getProperty(key).equals(Long.toString(migratedMax))) {
                    idMismatches.add(table + ": expected=" + source.getProperty(key)
                            + " actual=" + migratedMax);
                }
            }
        }
        if (!idMismatches.isEmpty()) {
            throw new AssertionError("Max ID mismatches: " + idMismatches);
        }

        // Compare the actual next allocation and increment for every logical identity column.
        // MAX(id) remains a row diagnostic; it is deliberately unrelated to allocation state.
        String migratedVer = detectNumericVersion(migrated);
        if (migratedVer.startsWith("2.")) {
            Map<String, Long> sourceNext = new LinkedHashMap<>();
            for (String key : source.stringPropertyNames()) {
                if (key.startsWith("seq.") && !key.startsWith("seq.increment.")) {
                    sourceNext.put(key.substring("seq.".length()),
                            Long.parseLong(source.getProperty(key)));
                }
            }
            if (sourceNext.isEmpty()) {
                System.out.println("Note: source DB uses table-based generators (no identity columns);"
                        + " generator state is verified through its data digest.");
            } else {
                Map<String, Long> actualNext = captureIdentityBases(migrated);
                Map<String, Long> actualIncrements = captureIdentityIncrements(migrated);
                List<String> seqMismatches = new ArrayList<>();
                if (!sourceNext.keySet().equals(actualNext.keySet())) {
                    seqMismatches.add("identity columns expected=" + sourceNext.keySet()
                            + " actual=" + actualNext.keySet());
                }
                for (Map.Entry<String, Long> entry : sourceNext.entrySet()) {
                    String column = entry.getKey();
                    Long actualNextValue = actualNext.get(column);
                    if (!entry.getValue().equals(actualNextValue)) {
                        seqMismatches.add(column + ": expected next=" + entry.getValue()
                                + " actual=" + actualNextValue);
                    }
                    String expectedIncrement = source.getProperty("seq.increment." + column);
                    if (expectedIncrement == null) {
                        seqMismatches.add(column + ": source increment is missing");
                    } else if (!expectedIncrement.equals(String.valueOf(actualIncrements.get(column)))) {
                        seqMismatches.add(column + ": expected increment=" + expectedIncrement
                                + " actual=" + actualIncrements.get(column));
                    }
                }
                if (!seqMismatches.isEmpty()) {
                    throw new AssertionError("Sequence / identity state mismatches after migration: "
                            + seqMismatches);
                }
            }
        }
    }

    /**
     * Detects the numeric version string from the connected H2 database (e.g. "1.4.198").
     */
    public static String detectNumericVersion(Connection connection) throws SQLException {
        try (Statement stmt = connection.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT H2VERSION()")) {
            if (rs.next()) {
                return extractNumericVersion(rs.getString(1));
            }
        }
        // Fallback to DatabaseMetaData
        return extractNumericVersion(connection.getMetaData().getDatabaseProductVersion());
    }

    /**
     * Extracts the numeric part of a version string like "1.4.198 (2019-02-22)".
     */
    static String extractNumericVersion(String version) {
        if (version == null) {
            return "";
        }
        int paren = version.indexOf('(');
        if (paren > 0) {
            return version.substring(0, paren).trim();
        }
        int space = version.indexOf(' ');
        if (space > 0) {
            return version.substring(0, space).trim();
        }
        return version.trim();
    }

    // ---- private helpers ----

    private static List<String> listApplicationTables(Connection connection) throws SQLException {
        DatabaseMetaData meta = connection.getMetaData();
        List<String> tables = new ArrayList<>();
        try (ResultSet rs = meta.getTables(null, "PUBLIC", null, new String[]{"TABLE"})) {
            while (rs.next()) {
                String type = rs.getString("TABLE_TYPE");
                if ("TABLE".equals(type) || "BASE TABLE".equals(type)) {
                    tables.add(rs.getString("TABLE_NAME").toUpperCase(Locale.ROOT));
                }
            }
        }
        Collections.sort(tables);
        return tables;
    }

    private static List<String> captureSchema(Connection connection, List<String> tables)
            throws SQLException {
        DatabaseMetaData meta = connection.getMetaData();
        List<String> lines = new ArrayList<>();
        for (String table : tables) {
            try (ResultSet rs = meta.getColumns(null, "PUBLIC", table, null)) {
                while (rs.next()) {
                    int dataType = rs.getInt("DATA_TYPE");
                    // H2 versions differ in how they report column size for integer types
                    // (e.g. INTEGER: 10 in 1.4.198 vs 32 in 2.5.252; TINYINT: 3 vs 8).
                    // Normalize to 0 for integer numeric types — size is not application-meaningful.
                    int colSize = isIntegerNumericType(dataType) ? 0 : rs.getInt("COLUMN_SIZE");
                    lines.add("COLUMN:" + table + ":" + rs.getString("COLUMN_NAME")
                            + ":" + rs.getInt("ORDINAL_POSITION")
                            + ":type=" + dataType
                            + ":size=" + colSize
                            + ":nullable=" + rs.getInt("NULLABLE"));
                }
            }
            try (ResultSet rs = meta.getPrimaryKeys(null, "PUBLIC", table)) {
                while (rs.next()) {
                    lines.add("PK:" + table + ":" + rs.getString("COLUMN_NAME")
                            + ":" + rs.getShort("KEY_SEQ"));
                }
            }
            try (ResultSet rs = meta.getImportedKeys(null, "PUBLIC", table)) {
                while (rs.next()) {
                    lines.add("FK:" + table + ":" + rs.getString("FKCOLUMN_NAME") + "->"
                            + rs.getString("PKTABLE_NAME") + "." + rs.getString("PKCOLUMN_NAME")
                            + ":" + rs.getShort("KEY_SEQ"));
                }
            }
            // Deduplicate index entries (old H2 versions may emit duplicate rows)
            Set<String> seen = new TreeSet<>();
            try (ResultSet rs = meta.getIndexInfo(null, "PUBLIC", table, false, false)) {
                while (rs.next()) {
                    String col = rs.getString("COLUMN_NAME");
                    if (col != null) {
                        String entry = "INDEX:" + table + ":" + col
                                + ":nonUnique=" + rs.getBoolean("NON_UNIQUE")
                                + ":position=" + rs.getShort("ORDINAL_POSITION")
                                + ":order=" + rs.getString("ASC_OR_DESC");
                        seen.add(entry);
                    }
                }
            }
            lines.addAll(seen);
        }
        Collections.sort(lines);
        return lines;
    }

    /**
     * Returns true for integer numeric SQL types (INTEGER, BIGINT, SMALLINT, TINYINT)
     * whose display size differs between H2 1.4.198 and H2 2.5.252 without affecting
     * application semantics (e.g. INTEGER: size=10 in 1.4.198 vs size=32 in 2.5.252).
     */
    private static boolean isIntegerNumericType(int sqlType) {
        return sqlType == Types.INTEGER || sqlType == Types.BIGINT
                || sqlType == Types.SMALLINT || sqlType == Types.TINYINT;
    }

    private static long rowCount(Connection connection, String table) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT COUNT(*) FROM \"" + table + "\"");
             ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getLong(1) : 0L;
        }
    }

    private static String dataDigest(Connection connection, String table) throws SQLException, IOException {
        // Find primary key columns for deterministic ordering
        List<String> pkCols = new ArrayList<>();
        DatabaseMetaData meta = connection.getMetaData();
        try (ResultSet rs = meta.getPrimaryKeys(null, "PUBLIC", table)) {
            Map<Short, String> pkMap = new LinkedHashMap<>();
            while (rs.next()) {
                pkMap.put(rs.getShort("KEY_SEQ"), rs.getString("COLUMN_NAME"));
            }
            List<Short> keys = new ArrayList<>(pkMap.keySet());
            Collections.sort(keys);
            for (Short k : keys) {
                pkCols.add(pkMap.get(k));
            }
        }

        // Build ORDER BY clause
        StringBuilder orderBy = new StringBuilder();
        if (!pkCols.isEmpty()) {
            orderBy.append(" ORDER BY ");
            for (int i = 0; i < pkCols.size(); i++) {
                if (i > 0) orderBy.append(", ");
                orderBy.append("\"").append(pkCols.get(i)).append("\"");
            }
        }

        MessageDigest md;
        try {
            md = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 not available", e);
        }

        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT * FROM \"" + table + "\"" + orderBy);
             ResultSet rs = ps.executeQuery()) {
            ResultSetMetaData rsmd = rs.getMetaData();
            int cols = rsmd.getColumnCount();
            while (rs.next()) {
                for (int i = 1; i <= cols; i++) {
                    String colName = rsmd.getColumnName(i);
                    int sqlType = rsmd.getColumnType(i);
                    String canonical = canonicalValue(rs, i, sqlType, colName, table);
                    md.update(canonical.getBytes(StandardCharsets.UTF_8));
                    md.update((byte) '|');
                }
                md.update((byte) '\n');
            }
        }

        StringBuilder hex = new StringBuilder();
        for (byte b : md.digest()) {
            hex.append(String.format("%02x", b & 0xff));
        }
        return hex.toString();
    }

    private static String canonicalValue(ResultSet rs, int col, int sqlType,
            String colName, String table) throws SQLException {
        Object value = rs.getObject(col);
        if (value == null) {
            return "null";
        }
        // Binary/BLOB
        if (sqlType == Types.BLOB || sqlType == Types.BINARY
                || sqlType == Types.VARBINARY || sqlType == Types.LONGVARBINARY) {
            byte[] bytes;
            if (value instanceof Blob) {
                Blob blob = (Blob) value;
                try {
                    bytes = blob.getBytes(1L, (int) blob.length());
                } finally {
                    blob.free();
                }
            } else {
                bytes = rs.getBytes(col);
            }
            if (bytes == null) {
                return "null";
            }
            MessageDigest md;
            try {
                md = MessageDigest.getInstance("SHA-256");
            } catch (NoSuchAlgorithmException e) {
                throw new SQLException("SHA-256 not available", e);
            }
            StringBuilder hex = new StringBuilder("bytes:");
            for (byte b : md.digest(bytes)) {
                hex.append(String.format("%02x", b & 0xff));
            }
            return hex.toString();
        }
        // CLOB
        if (sqlType == Types.CLOB || sqlType == Types.LONGNVARCHAR) {
            if (value instanceof Clob) {
                Clob clob = (Clob) value;
                try {
                    return "text:" + clob.getSubString(1L, (int) clob.length());
                } finally {
                    clob.free();
                }
            }
            return "text:" + value.toString();
        }
        if (sqlType == Types.TIMESTAMP_WITH_TIMEZONE
                || value instanceof OffsetDateTime) {
            OffsetDateTime timestamp = rs.getObject(col, OffsetDateTime.class);
            return "timestamp:" + sqlType + ":" + timestamp.toLocalDateTime()
                    + ":nanos=" + timestamp.getNano()
                    + ":offset-seconds=" + timestamp.getOffset().getTotalSeconds();
        }
        // Timestamp text plus getNanos retains all precision; SQL kind remains significant.
        if (sqlType == Types.TIMESTAMP || value instanceof Timestamp) {
            Timestamp ts = rs.getTimestamp(col);
            return "timestamp:" + sqlType + ":" + ts.toLocalDateTime() + ":nanos=" + ts.getNanos();
        }
        // DATE/TIME
        if (sqlType == Types.DATE) {
            java.sql.Date d = rs.getDate(col);
            return "date:" + d.toLocalDate().toString();
        }
        // Normalize status values in known STATUS columns (account/character tables)
        if ("STATUS".equalsIgnoreCase(colName)
                && ("ACCOUNT".equals(table) || "CHARACTERS".equals(table))) {
            String s = value.toString().trim();
            if (STATUS_DOMAIN.contains(s.toLowerCase(Locale.ROOT))) {
                return "status:" + s.toLowerCase(Locale.ROOT);
            }
        }
        // All other types: exact string representation
        return value.getClass().getName() + ":" + value.toString();
    }

    /** Captures next allocation, keyed by {@code TABLE_NAME.COLUMN_NAME}. */
    private static Map<String, Long> captureSequences(Connection connection) throws SQLException {
        Map<String, Long> result = new LinkedHashMap<>();
        String version = detectNumericVersion(connection);
        String sql = version.startsWith("1.")
                ? "SELECT COLUMNS.TABLE_NAME, COLUMNS.COLUMN_NAME,"
                + " SEQUENCES.CURRENT_VALUE + SEQUENCES.INCREMENT"
                + " FROM INFORMATION_SCHEMA.COLUMNS COLUMNS"
                + " JOIN INFORMATION_SCHEMA.SEQUENCES SEQUENCES"
                + " ON COLUMNS.SEQUENCE_NAME=SEQUENCES.SEQUENCE_NAME"
                + "    AND SEQUENCES.SEQUENCE_SCHEMA='PUBLIC'"
                + " WHERE COLUMNS.TABLE_SCHEMA='PUBLIC'"
                : "SELECT TABLE_NAME, COLUMN_NAME, IDENTITY_BASE"
                + " FROM INFORMATION_SCHEMA.COLUMNS"
                + " WHERE TABLE_SCHEMA='PUBLIC' AND IS_IDENTITY='YES'";
        try (Statement stmt = connection.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                result.put(rs.getString(1).toUpperCase(Locale.ROOT) + "."
                        + rs.getString(2).toUpperCase(Locale.ROOT), rs.getLong(3));
            }
        }
        return result;
    }

    /** Captures identity increment semantics with the same per-column keys. */
    private static Map<String, Long> captureIdentityIncrements(Connection connection)
            throws SQLException {
        Map<String, Long> result = new LinkedHashMap<>();
        String version = detectNumericVersion(connection);
        String sql = version.startsWith("1.")
                ? "SELECT COLUMNS.TABLE_NAME, COLUMNS.COLUMN_NAME, SEQUENCES.INCREMENT"
                + " FROM INFORMATION_SCHEMA.COLUMNS COLUMNS"
                + " JOIN INFORMATION_SCHEMA.SEQUENCES SEQUENCES"
                + " ON COLUMNS.SEQUENCE_NAME=SEQUENCES.SEQUENCE_NAME"
                + "    AND SEQUENCES.SEQUENCE_SCHEMA='PUBLIC'"
                + " WHERE COLUMNS.TABLE_SCHEMA='PUBLIC'"
                : "SELECT TABLE_NAME, COLUMN_NAME, IDENTITY_INCREMENT"
                + " FROM INFORMATION_SCHEMA.COLUMNS"
                + " WHERE TABLE_SCHEMA='PUBLIC' AND IS_IDENTITY='YES'";
        try (Statement stmt = connection.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                result.put(rs.getString(1).toUpperCase(Locale.ROOT) + "."
                        + rs.getString(2).toUpperCase(Locale.ROOT), rs.getLong(3));
            }
        }
        return result;
    }

    /** Returns the actual next allocation for every H2 2.x identity column. */
    static Map<String, Long> captureIdentityBases(Connection connection) throws SQLException {
        return captureSequences(connection);
    }

    private static Long maxPrimaryKeyValue(Connection connection, String table) throws SQLException {
        // Find first integer primary key column
        DatabaseMetaData meta = connection.getMetaData();
        String pkCol = null;
        try (ResultSet rs = meta.getPrimaryKeys(null, "PUBLIC", table)) {
            if (rs.next()) {
                pkCol = rs.getString("COLUMN_NAME");
            }
        }
        if (pkCol == null) {
            return null;
        }
        // Verify the column is numeric
        boolean numeric = false;
        try (ResultSet rs = meta.getColumns(null, "PUBLIC", table, pkCol)) {
            if (rs.next()) {
                int type = rs.getInt("DATA_TYPE");
                numeric = (type == Types.INTEGER || type == Types.BIGINT
                        || type == Types.SMALLINT || type == Types.TINYINT);
            }
        }
        if (!numeric) {
            return null;
        }
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT MAX(\"" + pkCol + "\") FROM \"" + table + "\"");
             ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
                long v = rs.getLong(1);
                return rs.wasNull() ? null : v;
            }
        }
        return null;
    }
}
