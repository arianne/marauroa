/***************************************************************************
 *                   (C) Copyright 2026 - Marauroa                         *
 ***************************************************************************/
package marauroa.tools.h2;

import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Arrays;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Explicit offline H2 database conversion and query tool.
 *
 * <p>Commands:
 * <pre>
 *   export &lt;source.mv.db&gt; &lt;output-dir&gt; &lt;expected-old-version&gt; &lt;jdbc-user&gt; [--allow-card-non-keywords]
 *   import &lt;export-dir&gt;   &lt;target.mv.db&gt; &lt;expected-new-version&gt; &lt;jdbc-user&gt; [--allow-card-non-keywords]
 *   query  &lt;db.mv.db&gt;     &lt;expected-version&gt; &lt;user&gt; &lt;sql&gt;
 * </pre>
 *
 * <p><b>Test-only flags (do not use in production):</b>
 * <pre>
 *   import ... --test-force-close-failure
 *       Forces the target JDBC close to throw after the real close succeeds.
 *       Verifies that the success report is not published on close failure.
 *
 *   import ... --test-force-report-publication-failure
 *       Forces an IOException before atomic publication of the pending report.
 *       Verifies that no success marker is left behind on publication failure.
 * </pre>
 *
 * <p>The JDBC password is read from the environment variable {@code H2_MIGRATION_PASSWORD}.
 * If not set, an empty password is used (suitable for synthetic test databases).
 *
 * <p>This class is domain-independent and must not be discovered or invoked by
 * normal application startup. It uses reflection to access H2 tool classes to
 * avoid compile-time H2 dependency coupling.
 */
public final class H2LegacyMigration {

    /** Output file: SQL dump from export. */
    public static final String SCRIPT_FILE = "script.sql";
    /** Output file: source provenance manifest. complete=true only on success. */
    public static final String SOURCE_MANIFEST = "source-manifest.properties";
    /** Output file: written only on successful import. */
    public static final String MIGRATION_REPORT = "migration-report.properties";

    private static final Map<String, String> APPROVED_EXPORT_ARTIFACTS = Map.of(
            "1.4.198", "32dd6b149cb722aa4c2dd4d40a74a9cd41e32ac59a4e755a66e5753660d61d46",
            "2.2.220", "978ab863018d3f965e38880571c36293ea8b10a8086194159c4d5d20b50f0a57");
    private static final String IMPORT_VERSION = "2.5.252";
    private static final String IMPORT_ARTIFACT_HASH =
            "90b11dc413da82070ef15fc943282c1408e6ffd34fa68998335fea8603b5ff20";

    private H2LegacyMigration() {
    }

    /**
     * Entry point.
     *
     * @param args command-line arguments
     */
    public static void main(String[] args) {
        if (args.length < 1) {
            System.err.println("Usage: H2LegacyMigration export|import|query ...");
            System.exit(1);
        }
        int rc;
        try {
            rc = switch (args[0]) {
                case "export" -> runExport(Arrays.copyOfRange(args, 1, args.length));
                case "import" -> runImport(Arrays.copyOfRange(args, 1, args.length));
                case "query" -> runQuery(Arrays.copyOfRange(args, 1, args.length));
                default -> {
                    System.err.println("Unknown command: " + args[0]);
                    yield 2;
                }
            };
        } catch (Exception e) {
            System.err.println("FATAL: " + e.getMessage());
            e.printStackTrace(System.err);
            rc = 1;
        }
        System.exit(rc);
    }

    // ---- export ----

    private static int runExport(String[] args) throws Exception {
        if (args.length < 4) {
            System.err.println("Usage: export <source.mv.db> <output-dir> <expected-version> <jdbc-user> [--allow-card-non-keywords]");
            return 2;
        }
        Path source = Paths.get(args[0]).toAbsolutePath().normalize();
        Path outputDir = Paths.get(args[1]).toAbsolutePath().normalize();
        String expectedVersion = args[2];
        String user = args[3];
        boolean allowNonKeywords = hasFlag(args, "--allow-card-non-keywords");

        // --- Source validation ---
        if (!source.toString().endsWith(".mv.db")) {
            System.err.println("ERROR: Source must be an H2 MVStore file (.mv.db): " + source);
            return 1;
        }
        if (!Files.isRegularFile(source)) {
            System.err.println("ERROR: Source file does not exist or is not a regular file: " + source);
            return 1;
        }
        if (Files.size(source) == 0L) {
            System.err.println("ERROR: Source file is empty: " + source);
            return 1;
        }

        // --- Output directory validation: parent must exist, dir itself must be new ---
        Path outputParent = outputDir.getParent();
        if (outputParent == null || !Files.isDirectory(outputParent)) {
            System.err.println("ERROR: Output directory's parent does not exist: "
                    + outputParent + " (create the parent first)");
            return 1;
        }
        if (Files.exists(outputDir)) {
            try (Stream<Path> entries = Files.list(outputDir)) {
                if (entries.findFirst().isPresent()) {
                    System.err.println("ERROR: Output directory must be new and empty: " + outputDir);
                    return 1;
                }
            }
        } else {
            // Parent exists; create only the final component, owner-only from creation on POSIX.
            try {
                Files.createDirectory(outputDir,
                        PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            } catch (UnsupportedOperationException e) {
                Files.createDirectory(outputDir);
            }
        }

        // --- Source and output must not share the same directory ---
        if (source.getParent() != null && source.getParent().equals(outputDir)) {
            System.err.println("ERROR: Source and output must not be in the same directory");
            return 1;
        }

        // Apply owner-only permissions to output directory
        restrictToOwner(outputDir);

        Path scriptFile = outputDir.resolve(SCRIPT_FILE);
        Path manifestFile = outputDir.resolve(SOURCE_MANIFEST);

        // Record source hash before opening
        String sourceHashBefore = sha256(source);
        long sourceBytes = Files.size(source);

        // Build JDBC URL for read-only access
        String urlBase = source.toString();
        urlBase = urlBase.substring(0, urlBase.length() - 6); // strip .mv.db
        String jdbcUrl = "jdbc:h2:file:" + urlBase
                + ";ACCESS_MODE_DATA=r;IFEXISTS=TRUE;DB_CLOSE_ON_EXIT=FALSE";
        if (allowNonKeywords) {
            jdbcUrl += ";NON_KEYWORDS=VALUE";
        }

        String password = getPassword();

        System.out.println("Loading H2 driver...");
        Class<?> driverClass = Class.forName("org.h2.Driver");
        String actualArtifactHash = verifyExpectedDriverArtifact(
                driverClass, expectedVersion, APPROVED_EXPORT_ARTIFACTS.get(expectedVersion));

        Properties manifest = new Properties();
        manifest.setProperty("source.file", source.toString());
        manifest.setProperty("source.bytes", Long.toString(sourceBytes));
        manifest.setProperty("source.sha256", sourceHashBefore);
        manifest.setProperty("driver.groupId", "com.h2database");
        manifest.setProperty("driver.artifactId", "h2");
        manifest.setProperty("driver.expected", expectedVersion);
        manifest.setProperty("driver.actual.artifact.sha256", actualArtifactHash);
        manifest.setProperty("export.output.dir", outputDir.toString());

        System.out.println("Connecting to source: " + urlBase);
        try (Connection conn = DriverManager.getConnection(jdbcUrl, user, password)) {
            // Verify actual driver version
            String actualVersion = H2MigrationManifest.detectNumericVersion(conn);
            manifest.setProperty("driver.actual.version", actualVersion);
            System.out.println("Source driver version: " + actualVersion);

            if (!actualVersion.equals(expectedVersion)) {
                System.err.println("ERROR: Driver version mismatch: expected="
                        + expectedVersion + " actual=" + actualVersion);
                return 1;
            }

            // Capture logical state
            System.out.println("Capturing logical schema/data snapshot...");
            Properties captureProps = H2MigrationManifest.capture(conn, expectedVersion);
            for (String key : captureProps.stringPropertyNames()) {
                manifest.setProperty("capture." + key, captureProps.getProperty(key));
            }

            // Pre-create the sensitive SQL file owner-only so its first contents are never exposed
            // under default permissions. Script.process overwrites this placeholder.
            try {
                Files.createFile(scriptFile,
                        PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            } catch (UnsupportedOperationException e) {
                Files.createFile(scriptFile);
            }

            // Export via Script.process (old H2 static API, via reflection)
            System.out.println("Exporting SQL dump via Script.process...");
            invokeScriptProcess(conn, scriptFile.toString());
        }

        // QUALITY-1: restrict script.sql immediately after creation
        // script.sql contains all application rows including credentials and cannot be world-readable
        restrictToOwner(scriptFile);

        // Verify source file unchanged
        String sourceHashAfter = sha256(source);
        if (!sourceHashBefore.equals(sourceHashAfter)) {
            System.err.println("ERROR: Source file was modified during export (hash changed)!");
            System.err.println("  Before: " + sourceHashBefore);
            System.err.println("  After:  " + sourceHashAfter);
            return 1;
        }
        manifest.setProperty("source.sha256.after", sourceHashAfter);

        if (!Files.isRegularFile(scriptFile) || Files.size(scriptFile) == 0L) {
            System.err.println("ERROR: Script.process produced no output: " + scriptFile);
            return 1;
        }

        String scriptHash = sha256(scriptFile);
        long scriptBytes = Files.size(scriptFile);
        manifest.setProperty("script.file", SCRIPT_FILE);
        manifest.setProperty("script.sha256", scriptHash);
        manifest.setProperty("script.bytes", Long.toString(scriptBytes));

        // Write manifest with complete=true only at the very end
        manifest.setProperty("complete", "true");
        try (OutputStream out = new FileOutputStream(manifestFile.toFile())) {
            manifest.store(out, "H2 migration export manifest");
        }
        restrictToOwner(manifestFile);

        System.out.println("Export complete.");
        System.out.println("  Script:   " + scriptFile + " (" + scriptBytes + " bytes, sha256=" + scriptHash + ")");
        System.out.println("  Manifest: " + manifestFile);
        return 0;
    }

    // ---- import ----

    private static int runImport(String[] args) throws Exception {
        if (args.length < 4) {
            System.err.println("Usage: import <export-dir> <target.mv.db> <expected-version> <jdbc-user> [--allow-card-non-keywords]");
            return 2;
        }
        Path exportDir = Paths.get(args[0]).toAbsolutePath().normalize();
        Path reportFile = exportDir.resolve(MIGRATION_REPORT);
        // Invalidate only the exact previous report before any new validation or target operation.
        Files.deleteIfExists(reportFile);
        Path target = Paths.get(args[1]).toAbsolutePath().normalize();
        String expectedVersion = args[2];
        String user = args[3];
        boolean allowNonKeywords = hasFlag(args, "--allow-card-non-keywords");

        // --- Target validation ---
        if (!target.toString().endsWith(".mv.db")) {
            System.err.println("ERROR: Target must be an H2 MVStore file (.mv.db): " + target);
            return 1;
        }
        if (Files.exists(target)) {
            System.err.println("ERROR: Target file must not already exist: " + target);
            return 1;
        }
        if (!Files.isDirectory(exportDir)) {
            System.err.println("ERROR: Export directory does not exist: " + exportDir);
            return 1;
        }

        Path scriptFile = exportDir.resolve(SCRIPT_FILE);
        Path manifestFile = exportDir.resolve(SOURCE_MANIFEST);

        // --- Manifest completeness check ---
        if (!Files.isRegularFile(manifestFile)) {
            System.err.println("ERROR: Source manifest not found: " + manifestFile);
            return 1;
        }
        Properties manifest = new Properties();
        try (java.io.InputStream in = Files.newInputStream(manifestFile)) {
            manifest.load(in);
        }
        if (!"true".equals(manifest.getProperty("complete"))) {
            System.err.println("ERROR: Source manifest is incomplete (complete!=true): " + manifestFile);
            return 1;
        }

        // --- Source and target must not be the same, and current source bytes must be intact ---
        String sourcePath = requiredManifestField(manifest, "source.file");
        long expectedSourceBytes = requiredManifestSize(manifest, "source.bytes");
        String expectedSourceHash = requiredManifestHash(manifest, "source.sha256");
        String sourceHashAfter = requiredManifestHash(manifest, "source.sha256.after");
        if (!expectedSourceHash.equals(sourceHashAfter)) {
            throw new IOException("Source before/after hashes differ in complete manifest");
        }
        String sourceDriverVersion = requiredManifestField(manifest, "driver.expected");
        if (!sourceDriverVersion.equals(requiredManifestField(manifest, "driver.actual.version"))) {
            throw new IOException("Complete manifest source driver versions differ");
        }
        String expectedSourceArtifact = APPROVED_EXPORT_ARTIFACTS.get(sourceDriverVersion);
        if (expectedSourceArtifact == null || !expectedSourceArtifact.equals(
                requiredManifestHash(manifest, "driver.actual.artifact.sha256"))) {
            throw new IOException("Complete manifest has unapproved source driver artifact identity");
        }
        if (!"com.h2database".equals(requiredManifestField(manifest, "driver.groupId"))
                || !"h2".equals(requiredManifestField(manifest, "driver.artifactId"))) {
            throw new IOException("Complete manifest must identify the H2 provider coordinates");
        }
        Path source = Paths.get(sourcePath).toAbsolutePath().normalize();
        if (target.equals(source)) {
            System.err.println("ERROR: Import target must be different from the export source");
            return 1;
        }
        if (!Files.isRegularFile(source) || Files.size(source) != expectedSourceBytes
                || !expectedSourceHash.equals(sha256(source))) {
            System.err.println("ERROR: Current source file size or SHA-256 differs from export");
            return 1;
        }

        // --- Verify required script identity, size and hash before creating any target ---
        if (!SCRIPT_FILE.equals(requiredManifestField(manifest, "script.file"))) {
            throw new IOException("Complete manifest must identify the expected script.sql");
        }
        long expectedScriptBytes = requiredManifestSize(manifest, "script.bytes");
        if (!Files.isRegularFile(scriptFile) || Files.size(scriptFile) == 0L) {
            System.err.println("ERROR: Script file missing or empty: " + scriptFile);
            return 1;
        }
        if (Files.size(scriptFile) != expectedScriptBytes) {
            System.err.println("ERROR: Script size differs from complete manifest");
            return 1;
        }
        String expectedScriptHash = requiredManifestHash(manifest, "script.sha256");
        String actualScriptHash = sha256(scriptFile);
        if (!expectedScriptHash.equals(actualScriptHash)) {
            System.err.println("ERROR: Script hash mismatch: expected=" + expectedScriptHash
                    + " actual=" + actualScriptHash);
            return 1;
        }

        // --- Build target JDBC URL ---
        String targetBase = target.toString();
        targetBase = targetBase.substring(0, targetBase.length() - 6);
        String jdbcUrl = "jdbc:h2:file:" + targetBase + ";DB_CLOSE_ON_EXIT=FALSE";
        if (allowNonKeywords) {
            jdbcUrl += ";NON_KEYWORDS=VALUE";
        }

        String password = getPassword();

        System.out.println("Loading H2 driver for import...");
        Class<?> driverClass = Class.forName("org.h2.Driver");
        String actualArtifactHash = verifyExpectedDriverArtifact(
                driverClass, expectedVersion, IMPORT_VERSION.equals(expectedVersion)
                        ? IMPORT_ARTIFACT_HASH : null);

        System.out.println("Connecting to new target: " + targetBase);
        String actualVersion;
        boolean forceCloseFailure = hasFlag(args, "--test-force-close-failure");
        try (Connection conn = openTargetConnection(jdbcUrl, user, password, forceCloseFailure)) {
            // Verify new driver version
            actualVersion = H2MigrationManifest.detectNumericVersion(conn);
            System.out.println("Import driver version: " + actualVersion);

            if (!actualVersion.equals(expectedVersion)) {
                System.err.println("ERROR: Import driver version mismatch: expected="
                        + expectedVersion + " actual=" + actualVersion);
                return 1;
            }

            // Import via RunScript.execute (new H2 API, via reflection)
            System.out.println("Importing SQL dump via RunScript.execute...");
            invokeRunScriptExecute(conn, scriptFile);

            // Capture logical state from migrated DB
            System.out.println("Verifying logical state...");
            Properties captureProps = new Properties();
            // Copy source capture data for comparison
            for (String key : manifest.stringPropertyNames()) {
                if (key.startsWith("capture.")) {
                    String innerKey = key.substring("capture.".length());
                    captureProps.setProperty(innerKey, manifest.getProperty(key));
                }
            }
            captureProps.setProperty("import.expected.driver.version", expectedVersion);

            H2MigrationManifest.assertPreserved(captureProps, conn);
        }

        // Publish only after validation and orderly target JDBC closure both completed.
        Properties report = new Properties();
        report.setProperty("import.target", target.toString());
        report.setProperty("import.target.bytes", Long.toString(Files.size(target)));
        report.setProperty("import.driver.version", actualVersion);
        report.setProperty("import.driver.artifact.sha256", actualArtifactHash);
        report.setProperty("import.script.sha256", actualScriptHash);
        report.setProperty("import.source.sha256", manifest.getProperty("source.sha256", ""));
        report.setProperty("import.success", "true");
        Path pendingReport = null;
        try {
            try {
                pendingReport = Files.createTempFile(exportDir, ".migration-report-", ".tmp",
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rw-------")));
            } catch (UnsupportedOperationException e) {
                pendingReport = Files.createTempFile(exportDir, ".migration-report-", ".tmp");
            }
            try (OutputStream out = new FileOutputStream(pendingReport.toFile())) {
                report.store(out, "H2 migration import report");
            }
            restrictToOwner(pendingReport);
            if (hasFlag(args, "--test-force-report-publication-failure")) {
                throw new IOException("Controlled migration report publication failure");
            }
            Files.move(pendingReport, reportFile,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } finally {
            if (pendingReport != null) {
                Files.deleteIfExists(pendingReport);
            }
        }

        System.out.println("Import complete: " + target);
        System.out.println("  Report: " + reportFile);
        return 0;
    }

    // ---- query command ----

    /**
     * Runs a read-only SQL query against an H2 database and prints results to stdout
     * as tab-separated values, one row per line. Intended for test verification only.
     *
     * <p>Usage: {@code query <db.mv.db> <expected-version> <user> <sql>}
     */
    private static int runQuery(String[] args) throws Exception {
        if (args.length < 4) {
            System.err.println("Usage: query <db.mv.db> <expected-version> <user> <sql>");
            return 2;
        }
        Path dbFile = Paths.get(args[0]).toAbsolutePath().normalize();
        String expectedVersion = args[1];
        String user = args[2];
        String sql = args[3];

        if (!dbFile.toString().endsWith(".mv.db")) {
            System.err.println("ERROR: DB file must be an H2 MVStore file (.mv.db): " + dbFile);
            return 1;
        }
        if (!Files.isRegularFile(dbFile)) {
            System.err.println("ERROR: DB file does not exist: " + dbFile);
            return 1;
        }

        String urlBase = dbFile.toString();
        urlBase = urlBase.substring(0, urlBase.length() - 6);
        String jdbcUrl = "jdbc:h2:file:" + urlBase + ";DB_CLOSE_ON_EXIT=FALSE";
        String password = getPassword();

        Class<?> driverClass = Class.forName("org.h2.Driver");
        Map<String, String> allVersions = new java.util.HashMap<>(APPROVED_EXPORT_ARTIFACTS);
        allVersions.put(IMPORT_VERSION, IMPORT_ARTIFACT_HASH);
        verifyExpectedDriverArtifact(driverClass, expectedVersion, allVersions.get(expectedVersion));
        try (Connection conn = DriverManager.getConnection(jdbcUrl, user, password)) {
            String actualVersion = H2MigrationManifest.detectNumericVersion(conn);
            if (!actualVersion.equals(expectedVersion)) {
                System.err.println("ERROR: Driver version mismatch: expected="
                        + expectedVersion + " actual=" + actualVersion);
                return 1;
            }
            try (Statement stmt = conn.createStatement();
                 java.sql.ResultSet rs = stmt.executeQuery(sql)) {
                java.sql.ResultSetMetaData meta = rs.getMetaData();
                int cols = meta.getColumnCount();
                while (rs.next()) {
                    StringBuilder row = new StringBuilder();
                    for (int i = 1; i <= cols; i++) {
                        if (i > 1) row.append('\t');
                        Object v = rs.getObject(i);
                        if (v == null) {
                            row.append("null");
                        } else if (v instanceof byte[]) {
                            row.append(((byte[]) v).length);
                        } else if (v instanceof java.sql.Blob) {
                            java.sql.Blob b = (java.sql.Blob) v;
                            long len = b.length();
                            b.free();
                            row.append(len);
                        } else {
                            row.append(v.toString());
                        }
                    }
                    System.out.println(row);
                }
            }
        }
        return 0;
    }

    // ---- reflection helpers ----

    private static Connection openTargetConnection(String jdbcUrl, String user, String password,
            boolean forceCloseFailure) throws Exception {
        Connection connection = DriverManager.getConnection(jdbcUrl, user, password);
        if (!forceCloseFailure) {
            return connection;
        }
        // Practical regression control: delegate every operation to the real H2 connection and
        // throw from close() only after the real close succeeded. No database behavior is mocked.
        return (Connection) java.lang.reflect.Proxy.newProxyInstance(
                H2LegacyMigration.class.getClassLoader(), new Class<?>[] { Connection.class },
                (proxy, method, methodArgs) -> {
                    try {
                        Object result = method.invoke(connection, methodArgs);
                        if ("close".equals(method.getName()) && method.getParameterCount() == 0) {
                            throw new java.sql.SQLException("Controlled H2 target close failure");
                        }
                        return result;
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    /**
     * Invokes {@code org.h2.tools.Script.process(Connection, String, String, String)}
     * via reflection to avoid compile-time H2 dependency coupling.
     */
    private static void invokeScriptProcess(Connection conn, String outputFile) throws Exception {
        Class<?> scriptClass = Class.forName("org.h2.tools.Script");
        Method processMethod = scriptClass.getMethod("process",
                Connection.class, String.class, String.class, String.class);
        processMethod.invoke(null, conn, outputFile, "", "");
    }

    /**
     * Invokes {@code org.h2.tools.RunScript.execute(Connection, Reader)}
     * via reflection to avoid compile-time H2 dependency coupling.
     */
    private static void invokeRunScriptExecute(Connection conn, Path scriptFile) throws Exception {
        Class<?> runScriptClass = Class.forName("org.h2.tools.RunScript");
        Method executeMethod = runScriptClass.getMethod("execute",
                Connection.class, Reader.class);
        try (Reader reader = new InputStreamReader(
                Files.newInputStream(scriptFile), StandardCharsets.UTF_8)) {
            executeMethod.invoke(null, conn, reader);
        }
    }

    // ---- utilities ----

    private static boolean hasFlag(String[] args, String flag) {
        for (String arg : args) {
            if (flag.equals(arg)) {
                return true;
            }
        }
        return false;
    }

    private static String getPassword() {
        String pwd = System.getenv("H2_MIGRATION_PASSWORD");
        if (pwd != null) {
            return pwd;
        }
        // Also accept system property for test environments
        pwd = System.getProperty("h2.migration.password");
        if (pwd != null) {
            return pwd;
        }
        // Default to empty for synthetic/test databases
        return "";
    }

    private static String sha256(Path file) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[65536];
        try (java.io.InputStream in = new java.io.BufferedInputStream(Files.newInputStream(file))) {
            int n;
            while ((n = in.read(buf)) != -1) {
                md.update(buf, 0, n);
            }
        }
        StringBuilder hex = new StringBuilder();
        for (byte b : md.digest()) {
            hex.append(String.format("%02x", b & 0xff));
        }
        return hex.toString();
    }

    static String sha256(byte[] bytes) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] digest = md.digest(bytes);
        StringBuilder hex = new StringBuilder();
        for (byte b : digest) {
            hex.append(String.format("%02x", b & 0xff));
        }
        return hex.toString();
    }

    private static String verifyExpectedDriverArtifact(Class<?> driverClass,
            String expectedVersion, String expectedArtifactHash) throws Exception {
        if (expectedArtifactHash == null) {
            throw new IOException("Unsupported H2 provider version " + expectedVersion
                    + "; export supports 1.4.198/2.2.220, import supports 2.5.252,"
                    + " query supports 1.4.198/2.2.220/2.5.252");
        }
        java.security.CodeSource codeSource = driverClass.getProtectionDomain().getCodeSource();
        if (codeSource == null || codeSource.getLocation() == null) {
            throw new IOException("Loaded H2 Driver has no verifiable code-source artifact");
        }
        Path artifact = Paths.get(codeSource.getLocation().toURI()).toAbsolutePath().normalize();
        if (!Files.isRegularFile(artifact)) {
            throw new IOException("Loaded H2 Driver code source is not a JAR artifact");
        }
        String actualHash = sha256(artifact);
        if (!expectedArtifactHash.equals(actualHash)) {
            throw new IOException("Loaded H2 Driver artifact SHA-256 differs from approved "
                    + expectedVersion + " artifact");
        }
        return actualHash;
    }

    private static String requiredManifestField(Properties manifest, String key) throws IOException {
        String value = manifest.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IOException("Complete manifest requires " + key);
        }
        return value;
    }

    private static long requiredManifestSize(Properties manifest, String key) throws IOException {
        try {
            long value = Long.parseLong(requiredManifestField(manifest, key));
            if (value <= 0L) {
                throw new IOException("Complete manifest requires positive " + key);
            }
            return value;
        } catch (NumberFormatException e) {
            throw new IOException("Complete manifest requires numeric " + key, e);
        }
    }

    private static String requiredManifestHash(Properties manifest, String key) throws IOException {
        String value = requiredManifestField(manifest, key);
        if (!value.matches("[0-9a-f]{64}")) {
            throw new IOException("Complete manifest requires lowercase SHA-256 " + key);
        }
        return value;
    }

    private static void restrictToOwner(Path path) throws IOException {
        try {
            Set<PosixFilePermission> ownerOnly = PosixFilePermissions.fromString(
                    Files.isDirectory(path) ? "rwx------" : "rw-------");
            Files.setPosixFilePermissions(path, ownerOnly);
        } catch (UnsupportedOperationException e) {
            // Genuinely non-POSIX filesystem (e.g. Windows) — documented platform fallback.
            // Real permission failures on supported filesystems must fail the export.
        }
    }
}
