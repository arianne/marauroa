/***************************************************************************
 *                   (C) Copyright 2026 - Marauroa                         *
 ***************************************************************************/
package marauroa.tools.h2;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeNotNull;

import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringReader;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Properties;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * End-to-end tests for the controlled H2 migration tool.
 *
 * <p>These tests require two specific H2 JARs to be staged by Maven:
 * <ul>
 *   <li>{@code h2.driver.old} system property: path to H2 1.4.198 JAR</li>
 *   <li>{@code h2.driver.new} system property: path to H2 2.5.252 JAR</li>
 * </ul>
 * Both are populated by the {@code stage-h2-test-drivers} Maven execution at
 * {@code generate-test-sources} phase and are never placed in the runtime or
 * OneJar classpath.
 *
 * <p>The genuine H2 1.4.198 fixture is at
 * {@code legacy-h2-1.4.198/marauroa.mv.db} on the test classpath.
 */
public class H2LegacyMigrationTest {

    private static final String OLD_VERSION = "1.4.198";
    private static final String NEW_VERSION = "2.5.252";
    private static final String JDBC_USER = "sa";
    /** Empty password for synthetic test databases. */
    private static final String JDBC_PASSWORD = "";

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private Path oldH2Jar;
    private Path midH2Jar;
    private Path newH2Jar;
    private Path fixtureSource;

    @Before
    public void setUp() throws Exception {
        // Resolve H2 JARs from system properties set by Maven
        String oldJarProp = System.getProperty("h2.driver.old");
        String midJarProp = System.getProperty("h2.driver.mid");
        String newJarProp = System.getProperty("h2.driver.new");
        assumeNotNull("h2.driver.old system property required for migration tests", oldJarProp);
        assumeNotNull("h2.driver.mid system property required for migration tests", midJarProp);
        assumeNotNull("h2.driver.new system property required for migration tests", newJarProp);

        oldH2Jar = Paths.get(oldJarProp);
        midH2Jar = Paths.get(midJarProp);
        newH2Jar = Paths.get(newJarProp);
        assertTrue("H2 1.4.198 JAR must exist: " + oldH2Jar, Files.isRegularFile(oldH2Jar));
        assertTrue("H2 2.2.220 JAR must exist: " + midH2Jar, Files.isRegularFile(midH2Jar));
        assertTrue("H2 2.5.252 JAR must exist: " + newH2Jar, Files.isRegularFile(newH2Jar));

        // Load the genuine H2 1.4.198 fixture from the test classpath
        URL fixtureUrl = H2LegacyMigrationTest.class.getResource(
                "/legacy-h2-1.4.198/marauroa.mv.db");
        assertNotNull("Genuine H2 1.4.198 fixture must be on test classpath", fixtureUrl);
        // Copy fixture to a temp location so we work from an owned copy
        fixtureSource = tmp.newFolder("fixture-original").toPath().resolve("marauroa.mv.db");
        try (InputStream in = fixtureUrl.openStream()) {
            Files.copy(in, fixtureSource, StandardCopyOption.REPLACE_EXISTING);
        }
        assertTrue("Fixture must be non-empty", Files.size(fixtureSource) > 0L);
    }

    // ---- RED gate: tool class must exist ----

    @Test
    public void migrationEntryPointClassExists() throws Exception {
        Class<?> clazz = Class.forName("marauroa.tools.h2.H2LegacyMigration");
        assertNotNull("H2LegacyMigration class must be loadable", clazz);
        clazz.getMethod("main", String[].class);
    }

    // ---- Error condition tests ----

    @Test
    public void exportRejectsNonExistentSource() throws Exception {
        Path exportDir = tmp.newFolder("export-nonexistent").toPath();
        Path bogus = tmp.getRoot().toPath().resolve("no-such-file.mv.db");
        H2MigrationProcess.Result result = H2MigrationProcess.runExport(
                oldH2Jar, bogus, exportDir, OLD_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertFalse("Export must fail for non-existent source: " + result, result.succeeded());
    }

    @Test
    public void exportRejectsNonemptyOutputDir() throws Exception {
        Path exportDir = tmp.newFolder("export-nonempty").toPath();
        Files.writeString(exportDir.resolve("existing.txt"), "data");
        H2MigrationProcess.Result result = H2MigrationProcess.runExport(
                oldH2Jar, fixtureSource, exportDir, OLD_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertFalse("Export must fail when output dir is non-empty: " + result, result.succeeded());
    }

    @Test
    public void exportRejectsWrongDriverVersion() throws Exception {
        // Pass new driver but claim old version — should fail version check
        Path exportDir = tmp.newFolder("export-wrongver").toPath();
        H2MigrationProcess.Result result = H2MigrationProcess.runExport(
                newH2Jar, fixtureSource, exportDir, OLD_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertFalse("Export must fail when actual driver doesn't match expected version: " + result,
                result.succeeded());
    }

    @Test
    public void importRejectsIncompleteManifest() throws Exception {
        Path exportDir = tmp.newFolder("import-incomplete").toPath();
        // Create export dir with no manifest
        Path targetFile = tmp.newFolder("import-incomplete-target").toPath()
                .resolve("migrated.mv.db");
        H2MigrationProcess.Result result = H2MigrationProcess.runImport(
                newH2Jar, exportDir, targetFile, NEW_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertFalse("Import must fail when manifest is absent: " + result, result.succeeded());
    }

    @Test
    public void importRejectsExistingTarget() throws Exception {
        // First do a successful export
        Path exportDir = tmp.newFolder("import-existing-export").toPath();
        H2MigrationProcess.Result exportResult = H2MigrationProcess.runExport(
                oldH2Jar, fixtureSource, exportDir, OLD_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertTrue("Export must succeed for this test: " + exportResult, exportResult.succeeded());

        // Create a target file that already exists
        Path existingTarget = tmp.newFolder("existing-target").toPath().resolve("already.mv.db");
        Files.writeString(existingTarget, "pre-existing");
        H2MigrationProcess.Result result = H2MigrationProcess.runImport(
                newH2Jar, exportDir, existingTarget, NEW_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertFalse("Import must fail when target already exists: " + result, result.succeeded());
        // Also verify target was not overwritten
        assertEquals("pre-existing", Files.readString(existingTarget));
    }

    @Test
    public void importRejectsWrongDriverVersion() throws Exception {
        Path exportDir = tmp.newFolder("import-wrongver-export").toPath();
        H2MigrationProcess.Result exportResult = H2MigrationProcess.runExport(
                oldH2Jar, fixtureSource, exportDir, OLD_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertTrue("Export must succeed: " + exportResult, exportResult.succeeded());

        Path targetFile = tmp.newFolder("import-wrongver-target").toPath().resolve("migrated.mv.db");
        // Try to import with OLD driver but claim NEW version
        H2MigrationProcess.Result result = H2MigrationProcess.runImport(
                oldH2Jar, exportDir, targetFile, NEW_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertFalse("Import must fail when driver doesn't match expected version: " + result,
                result.succeeded());
    }

    @Test
    public void failedRetryInvalidatesPreviousSuccessReport() throws Exception {
        Path exportDir = successfulExport("stale-success-export");
        Path target = tmp.newFolder("stale-success-target").toPath().resolve("migrated.mv.db");
        H2MigrationProcess.Result first = H2MigrationProcess.runImport(
                newH2Jar, exportDir, target, NEW_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertTrue("Initial import must succeed: " + first, first.succeeded());
        Path report = exportDir.resolve(H2LegacyMigration.MIGRATION_REPORT);
        assertEquals("true", loadProperties(report).getProperty("import.success"));

        H2MigrationProcess.Result retry = H2MigrationProcess.runImport(
                newH2Jar, exportDir, target, NEW_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertFalse("Retry with the existing target must fail: " + retry, retry.succeeded());
        assertFalse("Failed retry must remove the previous success marker", Files.exists(report));
    }

    @Test
    public void targetCloseFailurePreventsSuccessPublication() throws Exception {
        Path exportDir = successfulExport("close-failure-export");
        Path target = tmp.newFolder("close-failure-target").toPath().resolve("migrated.mv.db");
        H2MigrationProcess.Result result = H2MigrationProcess.runImport(
                newH2Jar, exportDir, target, NEW_VERSION, JDBC_USER, JDBC_PASSWORD,
                "--test-force-close-failure");
        assertFalse("Controlled real JDBC close failure must fail import: " + result,
                result.succeeded());
        assertFalse("Close failure must leave no success marker",
                Files.exists(exportDir.resolve(H2LegacyMigration.MIGRATION_REPORT)));
    }

    @Test
    public void reportPublicationFailureLeavesNoSuccessMarker() throws Exception {
        Path exportDir = successfulExport("publication-failure-export");
        Path target = tmp.newFolder("publication-failure-target").toPath().resolve("migrated.mv.db");
        H2MigrationProcess.Result result = H2MigrationProcess.runImport(
                newH2Jar, exportDir, target, NEW_VERSION, JDBC_USER, JDBC_PASSWORD,
                "--test-force-report-publication-failure");
        assertFalse("Controlled report publication failure must fail import: " + result,
                result.succeeded());
        assertFalse("Publication failure must leave no success marker",
                Files.exists(exportDir.resolve(H2LegacyMigration.MIGRATION_REPORT)));
    }

    @Test
    public void exportRejectsUnsupportedMatchingVersion() throws Exception {
        Path originalExport = successfulExport("unsupported-provider-original-export");
        Path newSource = tmp.newFolder("unsupported-provider-source").toPath().resolve("new.mv.db");
        H2MigrationProcess.Result converted = H2MigrationProcess.runImport(
                newH2Jar, originalExport, newSource, NEW_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertTrue("New-format source setup must succeed: " + converted, converted.succeeded());

        Path output = tmp.newFolder("unsupported-provider-export").toPath();
        H2MigrationProcess.Result result = H2MigrationProcess.runExport(
                newH2Jar, newSource, output, NEW_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertFalse("Export must reject matching metadata outside 1.4.198/2.2.220: " + result,
                result.succeeded());
    }

    @Test
    public void exportRejectsAlteredDriverArtifactIdentity() throws Exception {
        Path altered = tmp.newFolder("altered-export-driver").toPath().resolve("h2-1.4.198.jar");
        Files.copy(oldH2Jar, altered);
        Files.write(altered, new byte[] { 1 }, java.nio.file.StandardOpenOption.APPEND);
        Path output = tmp.newFolder("altered-export-driver-output").toPath();
        H2MigrationProcess.Result result = H2MigrationProcess.runExport(
                altered, fixtureSource, output, OLD_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertFalse("Matching metadata must not accept altered H2 artifact bytes: " + result,
                result.succeeded());
        assertFalse("Altered artifact must not produce a complete manifest",
                Files.exists(output.resolve(H2LegacyMigration.SOURCE_MANIFEST)));
    }

    @Test
    public void importRejectsAlteredDriverArtifactIdentity() throws Exception {
        Path exportDir = successfulExport("altered-import-driver-export");
        Path altered = tmp.newFolder("altered-import-driver").toPath().resolve("h2-2.5.252.jar");
        Files.copy(newH2Jar, altered);
        Files.write(altered, new byte[] { 1 }, java.nio.file.StandardOpenOption.APPEND);
        Path target = tmp.newFolder("altered-import-driver-target").toPath().resolve("migrated.mv.db");
        H2MigrationProcess.Result result = H2MigrationProcess.runImport(
                altered, exportDir, target, NEW_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertFalse("Matching metadata must not accept altered H2 artifact bytes: " + result,
                result.succeeded());
        assertFalse("Altered artifact must be rejected before target creation", Files.exists(target));
    }

    @Test
    public void resolvedPinnedDriverArtifactsMatchExpectedHashes() throws Exception {
        assertEquals("32dd6b149cb722aa4c2dd4d40a74a9cd41e32ac59a4e755a66e5753660d61d46",
                sha256(oldH2Jar));
        assertEquals("978ab863018d3f965e38880571c36293ea8b10a8086194159c4d5d20b50f0a57",
                sha256(midH2Jar));
        assertEquals("90b11dc413da82070ef15fc943282c1408e6ffd34fa68998335fea8603b5ff20",
                sha256(newH2Jar));
    }

    @Test
    public void ownerOnlyPermissionFailurePropagatesOnPosixFilesystem() throws Exception {
        org.junit.Assume.assumeTrue(Files.getFileStore(tmp.getRoot().toPath())
                .supportsFileAttributeView(java.nio.file.attribute.PosixFileAttributeView.class));
        Path vanishedOutput = tmp.getRoot().toPath().resolve("vanished-permission-target");
        assertFalse("Permission target must really be absent", Files.exists(vanishedOutput));
        java.lang.reflect.Method restrict = H2LegacyMigration.class.getDeclaredMethod(
                "restrictToOwner", Path.class);
        restrict.setAccessible(true);
        try {
            restrict.invoke(null, vanishedOutput);
            fail("A real POSIX permission-enforcement IOException must propagate");
        } catch (java.lang.reflect.InvocationTargetException expected) {
            assertTrue("Expected Files.setPosixFilePermissions failure but got " + expected.getCause(),
                    expected.getCause() instanceof java.nio.file.NoSuchFileException);
        }
        assertFalse("Failed enforcement cannot claim a complete export",
                Files.exists(vanishedOutput.resolve(H2LegacyMigration.SOURCE_MANIFEST)));
    }

    // ---- Full export → import end-to-end test ----

    @Test
    public void fullExportImportPreservesLogicalState() throws Exception {
        // Record original fixture hash before anything
        String originalHash = sha256(fixtureSource);

        // --- Step 1: Export with H2 1.4.198 ---
        Path exportDir = tmp.newFolder("full-export").toPath();
        H2MigrationProcess.Result exportResult = H2MigrationProcess.runExport(
                oldH2Jar, fixtureSource, exportDir, OLD_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertTrue("Export must succeed.\nstdout: " + exportResult.stdout
                + "\nstderr: " + exportResult.stderr, exportResult.succeeded());

        // Verify export artifacts
        Path scriptFile = exportDir.resolve(H2LegacyMigration.SCRIPT_FILE);
        Path manifestFile = exportDir.resolve(H2LegacyMigration.SOURCE_MANIFEST);
        assertTrue("script.sql must exist", Files.isRegularFile(scriptFile));
        assertTrue("script.sql must be non-empty", Files.size(scriptFile) > 0L);
        assertTrue("source-manifest.properties must exist", Files.isRegularFile(manifestFile));

        Properties manifest = new Properties();
        try (InputStream in = Files.newInputStream(manifestFile)) {
            manifest.load(in);
        }
        assertEquals("Manifest must have complete=true", "true", manifest.getProperty("complete"));
        assertEquals("Manifest must record expected version", OLD_VERSION,
                manifest.getProperty("driver.expected"));
        assertEquals("Manifest actual version must be " + OLD_VERSION, OLD_VERSION,
                manifest.getProperty("driver.actual.version"));
        assertEquals("Manifest must record the actual loaded artifact identity",
                "32dd6b149cb722aa4c2dd4d40a74a9cd41e32ac59a4e755a66e5753660d61d46",
                manifest.getProperty("driver.actual.artifact.sha256"));

        // Source hash must not have changed
        String hashAfterExport = sha256(fixtureSource);
        assertEquals("Source file must remain unchanged after export", originalHash, hashAfterExport);

        // --- Step 2: Import with H2 2.5.252 ---
        Path targetFile = tmp.newFolder("full-import").toPath().resolve("migrated.mv.db");
        H2MigrationProcess.Result importResult = H2MigrationProcess.runImport(
                newH2Jar, exportDir, targetFile, NEW_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertTrue("Import must succeed.\nstdout: " + importResult.stdout
                + "\nstderr: " + importResult.stderr, importResult.succeeded());

        // Verify target was created
        assertTrue("Target file must exist", Files.isRegularFile(targetFile));
        assertTrue("Target file must be non-empty", Files.size(targetFile) > 0L);

        // Verify migration report was written
        Path reportFile = exportDir.resolve(H2LegacyMigration.MIGRATION_REPORT);
        assertTrue("migration-report.properties must exist", Files.isRegularFile(reportFile));

        Properties report = new Properties();
        try (InputStream in = Files.newInputStream(reportFile)) {
            report.load(in);
        }
        assertEquals("Report must record success", "true", report.getProperty("import.success"));
        assertEquals("Report driver version must match", NEW_VERSION,
                report.getProperty("import.driver.version"));

        // Target must be different from source (different paths)
        assertFalse("Target must be different from source",
                targetFile.equals(fixtureSource));

        // Source must remain unchanged after import too
        String hashAfterImport = sha256(fixtureSource);
        assertEquals("Source file must remain unchanged after import", originalHash, hashAfterImport);

        // Target bytes != source bytes (different format version)
        assertFalse("Target file bytes may differ from source (different format)",
                Files.size(targetFile) == Files.size(fixtureSource)
                        && sha256(targetFile).equals(originalHash));

        // --- GAP-1: specific value assertions via child JVM query ---
        // Verify RPObject id=1: protocol=35, 58 raw bytes
        // Verify RPObject id=2: protocol=35, 348 raw bytes
        H2MigrationProcess.Result queryResult = H2MigrationProcess.runQuery(
                newH2Jar, targetFile, NEW_VERSION, JDBC_USER, JDBC_PASSWORD,
                "SELECT OBJECT_ID, PROTOCOL_VERSION, LENGTH(DATA) FROM RPOBJECT ORDER BY OBJECT_ID");
        assertTrue("RPOBJECT query must succeed: " + queryResult, queryResult.succeeded());
        String[] rpRows = queryResult.stdout.trim().split("\n");
        assertEquals("RPOBJECT must have exactly 2 rows", 2, rpRows.length);
        // Row 1: id=1, protocol=35, 58 bytes
        String[] row1 = rpRows[0].trim().split("\t");
        assertEquals("RPObject 1: id must be 1", "1", row1[0]);
        assertEquals("RPObject 1: protocol_version must be 35", "35", row1[1]);
        assertEquals("RPObject 1: compressed data must be 58 bytes", "58", row1[2]);
        // Row 2: id=2, protocol=35, 348 bytes
        String[] row2 = rpRows[1].trim().split("\t");
        assertEquals("RPObject 2: id must be 2", "2", row2[0]);
        assertEquals("RPObject 2: protocol_version must be 35", "35", row2[1]);
        assertEquals("RPObject 2: compressed data must be 348 bytes", "348", row2[2]);

        // Verify account statuses are preserved including ban reason (no trimming)
        H2MigrationProcess.Result banQuery = H2MigrationProcess.runQuery(
                newH2Jar, targetFile, NEW_VERSION, JDBC_USER, JDBC_PASSWORD,
                "SELECT ab.REASON FROM ACCOUNTBAN ab"
                + " JOIN ACCOUNT a ON a.ID=ab.PLAYER_ID"
                + " WHERE a.USERNAME='legacy-banned'");
        assertTrue("ACCOUNTBAN query must succeed: " + banQuery, banQuery.succeeded());
        // Strip only the trailing newline — the value itself has leading/trailing spaces
        String banReason = banQuery.stdout.replaceAll("\\r?\\n$", "");
        assertEquals("Ban reason must preserve leading/trailing spaces",
                "  ban reason with spaces  ", banReason);

        System.out.println("fullExportImportPreservesLogicalState: PASSED");
        System.out.println("  Source: " + fixtureSource + " (" + Files.size(fixtureSource) + " bytes)");
        System.out.println("  Target: " + targetFile + " (" + Files.size(targetFile) + " bytes)");
        System.out.println("  Script: " + Files.size(scriptFile) + " bytes");
    }

    @Test
    public void exportManifestContainsCaptureData() throws Exception {
        Path exportDir = tmp.newFolder("manifest-data-export").toPath();
        H2MigrationProcess.Result exportResult = H2MigrationProcess.runExport(
                oldH2Jar, fixtureSource, exportDir, OLD_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertTrue("Export must succeed: " + exportResult, exportResult.succeeded());

        Properties manifest = new Properties();
        try (InputStream in = Files.newInputStream(exportDir.resolve(H2LegacyMigration.SOURCE_MANIFEST))) {
            manifest.load(in);
        }

        // Verify capture data was recorded
        assertNotNull("Must capture schema tables",
                manifest.getProperty("capture.schema.tables"));
        assertNotNull("Must capture schema signature",
                manifest.getProperty("capture.schema.signature"));
        // Should have at least the core tables
        String tables = manifest.getProperty("capture.schema.tables", "");
        assertTrue("Must capture ACCOUNT table", tables.contains("ACCOUNT"));
        assertTrue("Must capture RPOBJECT table", tables.contains("RPOBJECT"));
        assertTrue("Must capture CHARACTERS table", tables.contains("CHARACTERS"));
    }

    @Test
    public void exportDoesNotModifySourceFile() throws Exception {
        String hashBefore = sha256(fixtureSource);
        long bytesBefore = Files.size(fixtureSource);

        Path exportDir = tmp.newFolder("source-unchanged-export").toPath();
        H2MigrationProcess.Result exportResult = H2MigrationProcess.runExport(
                oldH2Jar, fixtureSource, exportDir, OLD_VERSION, JDBC_USER, JDBC_PASSWORD);
        // Export may succeed or fail — either way source must be unchanged
        String hashAfter = sha256(fixtureSource);
        long bytesAfter = Files.size(fixtureSource);
        assertEquals("Source hash must be unchanged", hashBefore, hashAfter);
        assertEquals("Source size must be unchanged", bytesBefore, bytesAfter);
    }

    // ---- GAP-4: nonexistent output parent rejected ----

    @Test
    public void exportRejectsNonexistentOutputParent() throws Exception {
        // The output dir's parent must exist. Use a path whose grandparent exists but parent does not.
        Path nonExistentParent = tmp.getRoot().toPath()
                .resolve("does-not-exist").resolve("output-dir");
        // nonExistentParent.getParent() ("does-not-exist") does not exist
        H2MigrationProcess.Result result = H2MigrationProcess.runExport(
                oldH2Jar, fixtureSource, nonExistentParent, OLD_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertFalse("Export must fail when output parent directory does not exist: " + result,
                result.succeeded());
        // Also verify no partial output was created
        assertFalse("No output directory should have been created",
                Files.exists(nonExistentParent));
    }

    // ---- GAP-5: corrupt manifest rejected ----

    @Test
    public void importRejectsCorruptManifest() throws Exception {
        // First do a valid export
        Path exportDir = tmp.newFolder("corrupt-manifest-export").toPath();
        H2MigrationProcess.Result exportResult = H2MigrationProcess.runExport(
                oldH2Jar, fixtureSource, exportDir, OLD_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertTrue("Export must succeed: " + exportResult, exportResult.succeeded());

        // Overwrite source-manifest.properties with complete=true but a stale (wrong) script hash
        Path manifestFile = exportDir.resolve(H2LegacyMigration.SOURCE_MANIFEST);
        java.util.Properties corruptManifest = new java.util.Properties();
        try (java.io.InputStream in = Files.newInputStream(manifestFile)) {
            corruptManifest.load(in);
        }
        corruptManifest.setProperty("script.sha256", "0000000000000000000000000000000000000000000000000000000000000000");
        corruptManifest.setProperty("complete", "true");
        try (java.io.OutputStream out = Files.newOutputStream(manifestFile)) {
            corruptManifest.store(out, "Corrupt manifest for test");
        }

        Path targetFile = tmp.newFolder("corrupt-manifest-target").toPath().resolve("migrated.mv.db");
        H2MigrationProcess.Result importResult = H2MigrationProcess.runImport(
                newH2Jar, exportDir, targetFile, NEW_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertFalse("Import must fail when manifest has stale (wrong) hash: " + importResult,
                importResult.succeeded());
        assertFalse("Target must not be created for corrupt manifest",
                Files.exists(targetFile));
    }

    // ---- GAP-2: DAO-layer post-migration ID allocation ----

    @Test
    public void daoInsertAfterMigrationAllocatesNonCollidingIds() throws Exception {
        // Step 1: Export
        Path exportDir = tmp.newFolder("dao-ext-export").toPath();
        H2MigrationProcess.Result exportResult = H2MigrationProcess.runExport(
                oldH2Jar, fixtureSource, exportDir, OLD_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertTrue("Export must succeed: " + exportResult, exportResult.succeeded());

        // Load the max IDs from the manifest
        java.util.Properties manifest = new java.util.Properties();
        try (java.io.InputStream in = Files.newInputStream(
                exportDir.resolve(H2LegacyMigration.SOURCE_MANIFEST))) {
            manifest.load(in);
        }
        long maxAccountId = Long.parseLong(manifest.getProperty("capture.maxid.ACCOUNT", "0"));
        long maxObjectId = Long.parseLong(manifest.getProperty("capture.maxid.RPOBJECT", "0"));
        assertTrue("Source must have at least one account", maxAccountId > 0);
        assertTrue("Source must have at least one RPObject", maxObjectId > 0);

        // Step 2: Import
        Path targetFile = tmp.newFolder("dao-ext-import").toPath().resolve("migrated.mv.db");
        H2MigrationProcess.Result importResult = H2MigrationProcess.runImport(
                newH2Jar, exportDir, targetFile, NEW_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertTrue("Import must succeed: " + importResult, importResult.succeeded());

        // Step 3: Run DAO-level extension and verify IDs advance beyond existing max
        H2MigrationProcess.Result daoResult = H2MigrationProcess.runDaoExtend(
                newH2Jar, targetFile, NEW_VERSION, JDBC_USER, JDBC_PASSWORD,
                maxAccountId, maxObjectId);
        assertTrue("DAO extension must succeed (new IDs must be > existing max).\nstdout: "
                + daoResult.stdout + "\nstderr: " + daoResult.stderr, daoResult.succeeded());

        // Parse output properties from stdout
        java.util.Properties daoOut = new java.util.Properties();
        try (java.io.StringReader sr = new java.io.StringReader(daoResult.stdout)) {
            daoOut.load(sr);
        }
        assertEquals("DAO extension must report success", "true", daoOut.getProperty("extend.success"));

        long allocAccountId = Long.parseLong(daoOut.getProperty("extend.account.id", "0"));
        long allocObjectId = Long.parseLong(daoOut.getProperty("extend.object.id", "0"));
        assertTrue("New account ID " + allocAccountId + " must be > existing max " + maxAccountId,
                allocAccountId > maxAccountId);
        assertTrue("New object ID " + allocObjectId + " must be > existing max " + maxObjectId,
                allocObjectId > maxObjectId);

        System.out.println("daoInsertAfterMigrationAllocatesNonCollidingIds: PASSED");
        System.out.println("  Source max account id=" + maxAccountId + " -> new=" + allocAccountId);
        System.out.println("  Source max object id=" + maxObjectId + " -> new=" + allocObjectId);
    }

    @Test
    public void importRejectsMissingScriptHash() throws Exception {
        assertManifestMutationRejected("missing-script-hash", "script.sha256", null);
    }

    @Test
    public void importRejectsMalformedSourceHash() throws Exception {
        assertManifestMutationRejected("malformed-source-hash", "source.sha256", "not-a-sha256");
    }

    @Test
    public void importRejectsTruncatedButCompleteManifest() throws Exception {
        assertManifestMutationRejected("truncated-complete", "script.bytes", null);
    }

    @Test
    public void importRejectsChangedCurrentSource() throws Exception {
        Path exportDir = successfulExport("changed-source-export");
        Files.write(fixtureSource, new byte[] { 0 }, java.nio.file.StandardOpenOption.APPEND);
        Path target = tmp.newFolder("changed-source-target").toPath().resolve("migrated.mv.db");
        H2MigrationProcess.Result result = H2MigrationProcess.runImport(
                newH2Jar, exportDir, target, NEW_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertFalse("Import must rehash and reject the changed current source: " + result,
                result.succeeded());
        assertFalse("Changed source must be rejected before target creation", Files.exists(target));
    }

    private void assertManifestMutationRejected(String name, String key, String value)
            throws Exception {
        Path exportDir = successfulExport(name + "-export");
        Path manifestFile = exportDir.resolve(H2LegacyMigration.SOURCE_MANIFEST);
        Properties manifest = loadProperties(manifestFile);
        if (value == null) {
            manifest.remove(key);
        } else {
            manifest.setProperty(key, value);
        }
        manifest.setProperty("complete", "true");
        try (OutputStream out = Files.newOutputStream(manifestFile)) {
            manifest.store(out, "Isolated corrupt-manifest regression");
        }
        Path target = tmp.newFolder(name + "-target").toPath().resolve("migrated.mv.db");
        H2MigrationProcess.Result result = H2MigrationProcess.runImport(
                newH2Jar, exportDir, target, NEW_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertFalse("Manifest mutation " + key + " must be rejected: " + result, result.succeeded());
        assertFalse("Manifest mutation must be rejected before target creation", Files.exists(target));
    }

    private Path successfulExport(String name) throws Exception {
        Path exportDir = tmp.newFolder(name).toPath();
        H2MigrationProcess.Result result = H2MigrationProcess.runExport(
                oldH2Jar, fixtureSource, exportDir, OLD_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertTrue("Export must succeed: " + result, result.succeeded());
        return exportDir;
    }

    private static Properties loadProperties(Path file) throws Exception {
        Properties properties = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            properties.load(in);
        }
        return properties;
    }

    @Test
    public void timestampPrecisionSurvivesMigrationAndSubmillisecondDamageIsDetected() throws Exception {
        H2MigrationProcess.Result updateSource = H2MigrationProcess.runSql(oldH2Jar, fixtureSource,
                JDBC_USER, JDBC_PASSWORD,
                "UPDATE ACCOUNTBAN SET TIMEDATE=TIMESTAMP '2026-12-17 08:15:36.123456000',"
                + " EXPIRE=TIMESTAMP '2026-12-17 08:15:36.123457000' WHERE ID=1");
        assertTrue("Old-driver precise timestamp setup must succeed: " + updateSource,
                updateSource.succeeded());

        Path exportDir = tmp.newFolder("timestamp-export").toPath();
        H2MigrationProcess.Result exportResult = H2MigrationProcess.runExport(
                oldH2Jar, fixtureSource, exportDir, OLD_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertTrue("Export must succeed: " + exportResult, exportResult.succeeded());
        Path targetFile = tmp.newFolder("timestamp-import").toPath().resolve("migrated.mv.db");
        H2MigrationProcess.Result importResult = H2MigrationProcess.runImport(
                newH2Jar, exportDir, targetFile, NEW_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertTrue("Nanosecond timestamps must survive conversion: " + importResult,
                importResult.succeeded());

        Properties manifest = new Properties();
        try (InputStream in = Files.newInputStream(
                exportDir.resolve(H2LegacyMigration.SOURCE_MANIFEST))) {
            manifest.load(in);
        }
        Properties sourceCapture = sourceCapture(manifest);
        String base = targetFile.toString().replaceFirst("\\.mv\\.db$", "");
        try (java.sql.Connection connection = java.sql.DriverManager.getConnection(
                "jdbc:h2:file:" + base, JDBC_USER, JDBC_PASSWORD);
             java.sql.Statement statement = connection.createStatement();
             java.sql.ResultSet timestamps = statement.executeQuery(
                     "SELECT TIMEDATE, EXPIRE FROM ACCOUNTBAN WHERE ID=1")) {
            assertTrue(timestamps.next());
            java.sql.Timestamp timedate = timestamps.getTimestamp(1);
            java.sql.Timestamp expire = timestamps.getTimestamp(2);
            assertEquals("New driver must return complete nanoseconds", 123456000,
                    timedate.getNanos());
            assertEquals("Same-millisecond control must differ below one millisecond", 123457000,
                    expire.getNanos());
            assertEquals("Both precise values must share the same epoch millisecond",
                    timedate.toInstant().toEpochMilli(), expire.toInstant().toEpochMilli());
            H2MigrationManifest.assertPreserved(sourceCapture, connection);

            try (java.sql.Statement damage = connection.createStatement()) {
                damage.executeUpdate("UPDATE ACCOUNTBAN SET TIMEDATE="
                        + "TIMESTAMP '2026-12-17 08:15:36.123457000' WHERE ID=1");
            }
            boolean mismatchDetected = false;
            try {
                H2MigrationManifest.assertPreserved(sourceCapture, connection);
            } catch (AssertionError expected) {
                mismatchDetected = true;
            }
            assertTrue("A one-microsecond change in the converted copy must be detected",
                    mismatchDetected);
        }
    }

    private static Properties sourceCapture(Properties manifest) {
        Properties capture = new Properties();
        for (String key : manifest.stringPropertyNames()) {
            if (key.startsWith("capture.")) {
                capture.setProperty(key.substring("capture.".length()), manifest.getProperty(key));
            }
        }
        capture.setProperty("import.expected.driver.version", NEW_VERSION);
        return capture;
    }

    @Test
    public void h2220IdentityGapUsesActualNextAllocation() throws Exception {
        Path source = tmp.newFolder("h2220-source").toPath().resolve("identity.mv.db");
        H2MigrationProcess.Result setup = H2MigrationProcess.runSql(midH2Jar, source,
                JDBC_USER, JDBC_PASSWORD,
                "CREATE TABLE SAMPLE(ID BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,"
                + " PAYLOAD VARCHAR(16));"
                + " INSERT INTO SAMPLE(PAYLOAD) VALUES('first');"
                + " INSERT INTO SAMPLE(PAYLOAD) VALUES('deleted');"
                + " SET AUTOCOMMIT FALSE;"
                + " INSERT INTO SAMPLE(PAYLOAD) VALUES('rollback');"
                + " ROLLBACK; SET AUTOCOMMIT TRUE;"
                + " DELETE FROM SAMPLE WHERE PAYLOAD='deleted'");
        assertTrue("H2 2.2.220 identity-gap setup must succeed: " + setup, setup.succeeded());
        Path exportDir = tmp.newFolder("h2220-export").toPath();
        H2MigrationProcess.Result exported = H2MigrationProcess.runExport(
                midH2Jar, source, exportDir, "2.2.220", JDBC_USER, JDBC_PASSWORD);
        assertTrue("Approved H2 2.2.220 export must succeed: " + exported, exported.succeeded());
        Properties manifest = loadProperties(exportDir.resolve(H2LegacyMigration.SOURCE_MANIFEST));
        assertEquals("4", manifest.getProperty("capture.seq.SAMPLE.ID"));
        assertEquals("1", manifest.getProperty("capture.seq.increment.SAMPLE.ID"));
        assertEquals("1", manifest.getProperty("capture.maxid.SAMPLE"));

        Path target = tmp.newFolder("h2220-target").toPath().resolve("identity.mv.db");
        H2MigrationProcess.Result imported = H2MigrationProcess.runImport(
                newH2Jar, exportDir, target, NEW_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertTrue("H2 2.2.220 conversion must preserve actual identity state: " + imported,
                imported.succeeded());
        H2MigrationProcess.Result allocated = H2MigrationProcess.runSql(newH2Jar, target,
                JDBC_USER, JDBC_PASSWORD, "INSERT INTO SAMPLE(PAYLOAD) VALUES('next')");
        assertTrue("Allocation after conversion must succeed: " + allocated, allocated.succeeded());
        H2MigrationProcess.Result query = H2MigrationProcess.runQuery(newH2Jar, target,
                NEW_VERSION, JDBC_USER, JDBC_PASSWORD,
                "SELECT ID FROM SAMPLE WHERE PAYLOAD='next'");
        assertTrue(query.succeeded());
        assertEquals("Next allocation must be exactly four, not MAX(id)+1",
                "4", query.stdout.trim());
    }

    @Test
    public void migrationPreservesAdvancedIdentityAfterRollbackAndDaoDelete() throws Exception {
        String originalHash = sha256(fixtureSource);
        H2MigrationProcess.Result sourceResult = H2MigrationProcess.runIdentitySourceFixture(
                oldH2Jar, fixtureSource, JDBC_PASSWORD);
        assertTrue("Real DAO identity setup must succeed: " + sourceResult, sourceResult.succeeded());
        Properties sourceState = new Properties();
        sourceState.load(new StringReader(sourceResult.stdout));
        long nextObjectId = Long.parseLong(sourceState.getProperty("source.next.object.id"));
        assertEquals("Rolled-back allocation must advance the old identity", 4L, nextObjectId);

        Path exportDir = tmp.newFolder("identity-gap-export").toPath();
        H2MigrationProcess.Result exportResult = H2MigrationProcess.runExport(
                oldH2Jar, fixtureSource, exportDir, OLD_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertTrue("Export must succeed: " + exportResult, exportResult.succeeded());
        Properties manifest = new Properties();
        try (InputStream in = Files.newInputStream(
                exportDir.resolve(H2LegacyMigration.SOURCE_MANIFEST))) {
            manifest.load(in);
        }
        assertEquals("Capture must record the source next allocation, not MAX(id)+1",
                Long.toString(nextObjectId), manifest.getProperty("capture.seq.RPOBJECT.OBJECT_ID"));
        assertEquals("1", manifest.getProperty("capture.maxid.RPOBJECT"));

        Path targetFile = tmp.newFolder("identity-gap-import").toPath().resolve("migrated.mv.db");
        H2MigrationProcess.Result importResult = H2MigrationProcess.runImport(
                newH2Jar, exportDir, targetFile, NEW_VERSION, JDBC_USER, JDBC_PASSWORD);
        assertTrue("Migration must preserve actual next allocation: " + importResult,
                importResult.succeeded());

        H2MigrationProcess.Result daoResult = H2MigrationProcess.runDaoExtend(
                newH2Jar, targetFile, NEW_VERSION, JDBC_USER, JDBC_PASSWORD, 4L, 1L);
        assertTrue("DAO extension must succeed: " + daoResult, daoResult.succeeded());
        Properties daoOut = new Properties();
        daoOut.load(new StringReader(daoResult.stdout));
        assertEquals("Next object ID must be exactly the old source allocation state",
                nextObjectId, Long.parseLong(daoOut.getProperty("extend.object.id")));

        URL original = H2LegacyMigrationTest.class.getResource(
                "/legacy-h2-1.4.198/marauroa.mv.db");
        try (InputStream in = original.openStream()) {
            assertEquals("Committed original fixture must remain byte-identical",
                    originalHash, H2LegacyMigration.sha256(in.readAllBytes()));
        }
    }

    // ---- utilities ----

    private static String sha256(Path file) throws Exception {
        byte[] bytes = Files.readAllBytes(file);
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] digest = md.digest(bytes);
        StringBuilder hex = new StringBuilder();
        for (byte b : digest) {
            hex.append(String.format("%02x", b & 0xff));
        }
        return hex.toString();
    }
}
