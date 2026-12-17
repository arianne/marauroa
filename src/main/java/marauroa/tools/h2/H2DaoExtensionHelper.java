/***************************************************************************
 *                   (C) Copyright 2026 - Marauroa                         *
 ***************************************************************************/
package marauroa.tools.h2;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Timestamp;
import java.util.Properties;

import marauroa.common.Configuration;
import marauroa.common.Log4J;
import marauroa.common.crypto.Hash;
import marauroa.common.game.RPObject;
import marauroa.server.db.DBTransaction;
import marauroa.server.db.TransactionPool;
import marauroa.server.game.db.AccountDAO;
import marauroa.server.game.db.CharacterDAO;
import marauroa.server.game.db.DAORegister;
import marauroa.server.game.db.DatabaseFactory;

/**
 * Verifies DAO-layer ID allocation after migration by opening a migrated H2 file
 * through the real application DAOs and inserting a new account and character.
 *
 * <p>This helper is designed to run in a child JVM (see {@code H2MigrationProcess})
 * with exactly one H2 JAR (the new 2.5.252 driver) on the classpath.
 *
 * <p>Usage:
 * <pre>
 *   java H2DaoExtensionHelper &lt;db.mv.db&gt; &lt;expected-version&gt; &lt;user&gt; &lt;min-account-id&gt; &lt;min-object-id&gt;
 * </pre>
 *
 * <p>Outputs a properties file on stdout with {@code extend.account.id} and
 * {@code extend.object.id}. Exits 0 on success, 1 on failure.
 *
 * <p>The JDBC password comes from {@code H2_MIGRATION_PASSWORD} env var.
 */
public final class H2DaoExtensionHelper {

    private H2DaoExtensionHelper() {
    }

    /**
     * Entry point. Args: {@code <db.mv.db> <expected-version> <user> <min-account-id> <min-object-id>}
     */
    public static void main(String[] args) {
        if (args.length < 5) {
            System.err.println("Usage: H2DaoExtensionHelper <db.mv.db> <expected-version> <user> <min-account-id> <min-object-id>");
            System.exit(2);
        }
        try {
            int rc = run(args);
            System.exit(rc);
        } catch (Exception e) {
            System.err.println("FATAL: " + e.getMessage());
            e.printStackTrace(System.err);
            System.exit(1);
        }
    }

    private static int run(String[] args) throws Exception {
        Path dbFile = Paths.get(args[0]).toAbsolutePath().normalize();
        String expectedVersion = args[1];
        String user = args[2];
        long minAccountId = Long.parseLong(args[3]);
        long minObjectId = Long.parseLong(args[4]);

        if (!dbFile.toString().endsWith(".mv.db")) {
            System.err.println("ERROR: DB file must be a .mv.db file: " + dbFile);
            return 1;
        }
        if (!Files.isRegularFile(dbFile)) {
            System.err.println("ERROR: DB file does not exist: " + dbFile);
            return 1;
        }

        String password = System.getenv("H2_MIGRATION_PASSWORD");
        if (password == null) {
            password = System.getProperty("h2.migration.password", "");
        }

        // Verify driver version via JDBC before handing off to DatabaseFactory
        Class.forName("org.h2.Driver");
        String urlBase = dbFile.toString().substring(0, dbFile.toString().length() - 6);
        try (java.sql.Connection probe = java.sql.DriverManager.getConnection(
                "jdbc:h2:file:" + urlBase + ";DB_CLOSE_ON_EXIT=FALSE", user, password)) {
            String actualVersion = H2MigrationManifest.detectNumericVersion(probe);
            if (!actualVersion.equals(expectedVersion)) {
                System.err.println("ERROR: Driver version mismatch: expected=" + expectedVersion
                        + " actual=" + actualVersion);
                return 1;
            }
        }

        // Set up Configuration for DatabaseFactory
        Path configFile = dbFile.getParent().resolve("dao-ext-server.ini");
        Configuration.setConfigurationFile(configFile.toString());
        Configuration.setConfigurationPersitance(false);
        Configuration configuration = Configuration.getConfiguration();
        configuration.clear();
        configuration.set("database_adapter", "marauroa.server.db.adapter.H2DatabaseAdapter");
        configuration.set("jdbc_class", "org.h2.Driver");
        configuration.set("jdbc_url", "jdbc:h2:file:" + urlBase);
        configuration.set("jdbc_user", user);
        configuration.set("jdbc_pwd", password);
        configuration.set("count", "1");
        configuration.set("password_hash", "md5");
        configuration.set("account_creation_status", "active");
        configuration.set("character_creation_status", "active");

        // Initialize through real DAO path (no-op for existing schema)
        new DatabaseFactory().initializeDatabase();
        TransactionPool pool = TransactionPool.get();
        if (pool == null) {
            System.err.println("ERROR: DatabaseFactory did not initialize pool");
            return 1;
        }

        long allocatedAccountId;
        long allocatedObjectId;
        DBTransaction transaction = pool.beginWork();
        try {
            AccountDAO accounts = DAORegister.get().get(AccountDAO.class);
            CharacterDAO characters = DAORegister.get().get(CharacterDAO.class);

            String newUser = "dao-ext-verify-" + System.nanoTime();
            accounts.addPlayer(transaction, newUser, Hash.hash("ext-pwd"), "", new Timestamp(0L));
            allocatedAccountId = accounts.getDatabasePlayerId(transaction, newUser);

            RPObject obj = new RPObject();
            obj.put("ext-verify", "true");
            characters.addCharacter(transaction, newUser, "ext-char", obj, new Timestamp(0L));
            allocatedObjectId = obj.getInt("#db_id");

            pool.commit(transaction);
        } catch (Exception e) {
            pool.rollback(transaction);
            throw e;
        } finally {
            pool.close();
        }

        if (allocatedAccountId <= minAccountId) {
            System.err.println("ERROR: Allocated account id=" + allocatedAccountId
                    + " is not > min=" + minAccountId + " — sequence may have been reset");
            return 1;
        }
        if (allocatedObjectId <= minObjectId) {
            System.err.println("ERROR: Allocated object id=" + allocatedObjectId
                    + " is not > min=" + minObjectId + " — sequence may have been reset");
            return 1;
        }

        // Output results as properties
        Properties out = new Properties();
        out.setProperty("extend.account.id", Long.toString(allocatedAccountId));
        out.setProperty("extend.object.id", Long.toString(allocatedObjectId));
        out.setProperty("extend.min.account.id", Long.toString(minAccountId));
        out.setProperty("extend.min.object.id", Long.toString(minObjectId));
        out.setProperty("extend.success", "true");
        out.store(System.out, "H2 DAO extension verification");
        return 0;
    }
}
