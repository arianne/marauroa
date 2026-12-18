/***************************************************************************
 *                   (C) Copyright 2026 - Marauroa                         *
 ***************************************************************************/
package marauroa.tools.h2;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Test-only helper that launches {@link H2LegacyMigration} in a child JVM with
 * exactly one specific H2 JAR on the classpath. The child uses Java 21 and runs
 * the tool class directly via argument lists (never a shell command).
 *
 * <p>The password is passed via the {@code H2_MIGRATION_PASSWORD} environment
 * variable, never printed or committed.
 */
public final class H2MigrationProcess {

    /** Timeout for child JVM processes in seconds. */
    private static final int TIMEOUT_SECONDS = 120;

    private H2MigrationProcess() {
    }

    /**
     * Result returned from a child JVM invocation.
     */
    public static final class Result {
        /** Exit code from the child process. */
        public final int exitCode;
        /** Standard output captured from the child. */
        public final String stdout;
        /** Standard error captured from the child. */
        public final String stderr;

        private Result(int exitCode, String stdout, String stderr) {
            this.exitCode = exitCode;
            this.stdout = stdout;
            this.stderr = stderr;
        }

        /** Returns true if the child exited with code 0. */
        public boolean succeeded() {
            return exitCode == 0;
        }

        @Override
        public String toString() {
            return "Result{exitCode=" + exitCode + ", stdout=" + stdout + ", stderr=" + stderr + "}";
        }
    }

    /**
     * Runs an {@code export} command in a child JVM using the specified H2 JAR.
     *
     * @param h2JarPath       path to the H2 JAR file to place on the child classpath
     * @param sourceFile      absolute path to the source {@code .mv.db} file
     * @param outputDir       new empty output directory
     * @param expectedVersion required old driver version (e.g. "1.4.198")
     * @param jdbcUser        JDBC user (e.g. "sa")
     * @param password        JDBC password (never logged)
     * @param extraFlags      optional extra flags (e.g. "--allow-card-non-keywords")
     * @return result with exit code and captured output
     */
    public static Result runExport(Path h2JarPath, Path sourceFile, Path outputDir,
            String expectedVersion, String jdbcUser, String password,
            String... extraFlags) throws IOException, InterruptedException {
        List<String> toolArgs = new ArrayList<>();
        toolArgs.add("export");
        toolArgs.add(sourceFile.toAbsolutePath().toString());
        toolArgs.add(outputDir.toAbsolutePath().toString());
        toolArgs.add(expectedVersion);
        toolArgs.add(jdbcUser);
        toolArgs.addAll(Arrays.asList(extraFlags));
        return invoke(h2JarPath, password, toolArgs);
    }

    /**
     * Runs an {@code import} command in a child JVM using the specified H2 JAR.
     *
     * @param h2JarPath       path to the H2 JAR file to place on the child classpath
     * @param exportDir       directory produced by a prior export
     * @param targetFile      absolute path for the new {@code .mv.db} target (must not exist)
     * @param expectedVersion required new driver version (e.g. "2.5.252")
     * @param jdbcUser        JDBC user (e.g. "sa")
     * @param password        JDBC password (never logged)
     * @param extraFlags      optional extra flags (e.g. "--allow-card-non-keywords")
     * @return result with exit code and captured output
     */
    public static Result runImport(Path h2JarPath, Path exportDir, Path targetFile,
            String expectedVersion, String jdbcUser, String password,
            String... extraFlags) throws IOException, InterruptedException {
        List<String> toolArgs = new ArrayList<>();
        toolArgs.add("import");
        toolArgs.add(exportDir.toAbsolutePath().toString());
        toolArgs.add(targetFile.toAbsolutePath().toString());
        toolArgs.add(expectedVersion);
        toolArgs.add(jdbcUser);
        toolArgs.addAll(Arrays.asList(extraFlags));
        return invoke(h2JarPath, password, toolArgs);
    }

    /**
     * Runs a read-only SQL query against an H2 database in a child JVM and returns
     * the tab-separated output lines in {@link Result#stdout}.
     *
     * @param h2JarPath       path to the H2 JAR for the target database
     * @param dbFile          absolute path to the {@code .mv.db} file
     * @param expectedVersion required driver version (e.g. "2.5.252")
     * @param jdbcUser        JDBC user
     * @param password        JDBC password (never logged)
     * @param sql             SQL query to execute
     */
    public static Result runQuery(Path h2JarPath, Path dbFile, String expectedVersion,
            String jdbcUser, String password, String sql) throws IOException, InterruptedException {
        List<String> toolArgs = new ArrayList<>();
        toolArgs.add("query");
        toolArgs.add(dbFile.toAbsolutePath().toString());
        toolArgs.add(expectedVersion);
        toolArgs.add(jdbcUser);
        toolArgs.add(sql);
        return invoke(h2JarPath, password, toolArgs);
    }

    /**
     * Runs the {@link H2DaoExtensionHelper} in a child JVM with the specified H2 JAR,
     * inserting a new account+character+RPObject and verifying IDs allocate above the
     * supplied minimums.
     *
     * @param h2JarPath    path to the H2 JAR for the migrated database
     * @param dbFile       absolute path to the migrated {@code .mv.db}
     * @param expectedVersion required driver version (e.g. "2.5.252")
     * @param jdbcUser     JDBC user
     * @param password     JDBC password (never logged)
     * @param minAccountId minimum expected account ID (new ID must exceed this)
     * @param minObjectId  minimum expected object ID (new ID must exceed this)
     */
    public static Result runDaoExtend(Path h2JarPath, Path dbFile, String expectedVersion,
            String jdbcUser, String password,
            long minAccountId, long minObjectId) throws IOException, InterruptedException {
        List<String> args = new ArrayList<>();
        args.add(dbFile.toAbsolutePath().toString());
        args.add(expectedVersion);
        args.add(jdbcUser);
        args.add(Long.toString(minAccountId));
        args.add(Long.toString(minObjectId));
        return invokeMain(h2JarPath, password, H2DaoExtensionHelper.class.getName(), args);
    }

    /** Executes explicit SQL against an isolated synthetic fixture using one H2 driver. */
    public static Result runSql(Path h2JarPath, Path dbFile, String jdbcUser,
            String password, String sql) throws IOException, InterruptedException {
        String base = dbFile.toAbsolutePath().toString();
        base = base.substring(0, base.length() - ".mv.db".length());
        return invokeMain(h2JarPath, password, "org.h2.tools.Shell", List.of(
                "-url", "jdbc:h2:file:" + base + ";DB_CLOSE_ON_EXIT=FALSE",
                "-user", jdbcUser,
                "-password", password == null ? "" : password,
                "-sql", sql));
    }

    /** Advances identity state in an isolated old fixture through real DAO operations. */
    public static Result runIdentitySourceFixture(Path h2JarPath, Path dbFile, String password)
            throws IOException, InterruptedException {
        return invokeMain(h2JarPath, password, H2IdentitySourceFixture.class.getName(),
                List.of(dbFile.toAbsolutePath().toString()));
    }

    private static Result invokeMain(Path h2JarPath, String password, String mainClass,
            List<String> args) throws IOException, InterruptedException {
        String javaExe = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = buildClasspath(h2JarPath.toAbsolutePath().toString());

        List<String> command = new ArrayList<>();
        command.add(javaExe);
        command.add("-cp");
        command.add(classpath);
        command.add(mainClass);
        command.addAll(args);

        ProcessBuilder pb = new ProcessBuilder(command);
        pb.environment().put("H2_MIGRATION_PASSWORD", password != null ? password : "");
        pb.redirectErrorStream(false);

        Process process = pb.start();
        ByteArrayOutputStream stdoutBuf = new ByteArrayOutputStream();
        ByteArrayOutputStream stderrBuf = new ByteArrayOutputStream();
        Thread stdoutReader = new Thread(() -> {
            try { process.getInputStream().transferTo(stdoutBuf); } catch (IOException ignored) {}
        });
        Thread stderrReader = new Thread(() -> {
            try { process.getErrorStream().transferTo(stderrBuf); } catch (IOException ignored) {}
        });
        stdoutReader.start();
        stderrReader.start();

        boolean finished = process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
            throw new IOException("DAO extend child JVM timed out after " + TIMEOUT_SECONDS + " seconds");
        }
        stdoutReader.join(5000);
        stderrReader.join(5000);

        return new Result(process.exitValue(),
                stdoutBuf.toString(StandardCharsets.UTF_8),
                stderrBuf.toString(StandardCharsets.UTF_8));
    }

    // ---- private ----

    private static Result invoke(Path h2JarPath, String password, List<String> toolArgs)
            throws IOException, InterruptedException {
        String javaExe = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = buildClasspath(h2JarPath.toAbsolutePath().toString());

        List<String> command = new ArrayList<>();
        command.add(javaExe);
        command.add("-cp");
        command.add(classpath);
        command.add(H2LegacyMigration.class.getName());
        command.addAll(toolArgs);

        ProcessBuilder pb = new ProcessBuilder(command);
        pb.environment().put("H2_MIGRATION_PASSWORD", password != null ? password : "");
        // Redirect stderr into a combined stream so we can capture both
        pb.redirectErrorStream(false);

        Process process = pb.start();

        // Capture stdout and stderr concurrently to avoid blocking
        ByteArrayOutputStream stdoutBuf = new ByteArrayOutputStream();
        ByteArrayOutputStream stderrBuf = new ByteArrayOutputStream();
        Thread stdoutReader = new Thread(() -> {
            try {
                process.getInputStream().transferTo(stdoutBuf);
            } catch (IOException ignored) {
            }
        });
        Thread stderrReader = new Thread(() -> {
            try {
                process.getErrorStream().transferTo(stderrBuf);
            } catch (IOException ignored) {
            }
        });
        stdoutReader.start();
        stderrReader.start();

        boolean finished = process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
            throw new IOException("Child JVM timed out after " + TIMEOUT_SECONDS + " seconds");
        }
        stdoutReader.join(5000);
        stderrReader.join(5000);

        int exitCode = process.exitValue();
        String stdout = stdoutBuf.toString(StandardCharsets.UTF_8);
        String stderr = stderrBuf.toString(StandardCharsets.UTF_8);
        return new Result(exitCode, stdout, stderr);
    }

    /**
     * Builds a classpath string with the specified H2 JAR first, the current
     * test classpath following, with any other H2 JARs removed to prevent
     * version conflicts.
     */
    private static String buildClasspath(String h2JarPath) {
        String current = System.getProperty("java.class.path", "");
        String[] entries = current.isEmpty() ? new String[0] : current.split(File.pathSeparator);
        StringBuilder sb = new StringBuilder(h2JarPath);
        for (String entry : entries) {
            if (isH2Jar(entry)) {
                // Skip: replaced by the explicit h2JarPath above
                continue;
            }
            sb.append(File.pathSeparator).append(entry);
        }
        return sb.toString();
    }

    private static boolean isH2Jar(String entry) {
        String name = Paths.get(entry).getFileName().toString().toLowerCase();
        return name.startsWith("h2") && name.endsWith(".jar");
    }
}
