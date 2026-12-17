/***************************************************************************
 *                   (C) Copyright 2026 - Marauroa                         *
 ***************************************************************************/
package marauroa.server.game.db;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import org.junit.Test;

import marauroa.common.Configuration;
import marauroa.common.Log4J;
import marauroa.common.crypto.Hash;
import marauroa.common.game.RPObject;
import marauroa.common.net.OutputSerializer;
import marauroa.server.db.DBTransaction;
import marauroa.server.db.TransactionPool;
import marauroa.server.db.H2FileFixtureTransaction;

/** Creates the genuine pre-upgrade binary only when explicitly requested. */
public class LegacyH2FileCaptureTest {
	private static final String[] STATUSES = {"active", "inactive", "banned", "merged"};
	private static final String USER = "legacy-active";
	private static final String CHARACTER = "legacy-character";
	private static final String CHARACTER2 = "legacy-character-2";
	/** Deterministic ban reason that must be preserved verbatim including spaces. */
	private static final String BAN_REASON = "  ban reason with spaces  ";
	/** Deterministic meaningful timestamp for second fixtures (2001-09-09T01:46:40 UTC). */
	private static final Timestamp FIXTURE_TIMESTAMP = new Timestamp(1_000_000_000_000L);

	@Test
	public void captureRealH2198Database() throws Exception {
		String requested = System.getProperty("legacyH2CaptureDirectory");
		assumeTrue("Opt-in capture requires -DlegacyH2CaptureDirectory=<new-empty-directory>", requested != null);
		Path capture = newEmptyDirectory(Path.of(requested));
		Log4J.init("marauroa/server/log4j.properties");
		Path database = capture.resolve("work").resolve("marauroa.mv.db");
		Files.createDirectories(database.getParent());
		Configuration.setConfigurationFile(capture.resolve("synthetic-server.ini").toString());
		Configuration.setConfigurationPersitance(false);
		Configuration configuration = Configuration.getConfiguration();
		configuration.clear();
		configuration.set("database_adapter", "marauroa.server.db.adapter.H2DatabaseAdapter");
		configuration.set("jdbc_class", "org.h2.Driver");
		configuration.set("jdbc_url", "jdbc:h2:file:"
				+ database.toString().substring(0, database.toString().length() - 6));
		configuration.set("jdbc_user", "sa");
		configuration.set("jdbc_pwd", "");
		configuration.set("count", "1");
		configuration.set("password_hash", "md5");
		configuration.set("account_creation_status", "active");
		configuration.set("character_creation_status", "active");

		new DatabaseFactory().initializeDatabase();
		TransactionPool pool = TransactionPool.get();
		assertNotNull("DatabaseFactory must initialize its real global pool", pool);
		int accountId;
		int objectId;
		byte[] storedBytes;
		int protocolVersion;
		int largerObjectId;
		byte[] largerStoredBytes;
		int largerProtocolVersion;
		try {
			DBTransaction transaction = pool.beginWork();
			try {
				AccountDAO accounts = DAORegister.get().get(AccountDAO.class);
				CharacterDAO characters = DAORegister.get().get(CharacterDAO.class);
				// --- Existing fixture: four accounts, one character ---
				for (String status : STATUSES) {
					String username = "legacy-" + status;
					accounts.addPlayer(transaction, username, Hash.hash("legacy-password"),
							"", new Timestamp(0L));
					accounts.setAccountStatus(transaction, username, status);
				}
				RPObject player = new RPObject();
				player.put("one", "number one");
				player.put("two", 2);
				player.put("three", 3.0);
				characters.addCharacter(transaction, USER, CHARACTER, player, new Timestamp(0L));
				assertTrue(characters.hasCharacter(transaction, USER, CHARACTER));
				RPObject loaded = characters.loadCharacter(transaction, USER, CHARACTER);
				assertEquals(player, loaded);
				accountId = accounts.getDatabasePlayerId(transaction, USER);
				assertTrue(accountId > 0);
				objectId = player.getInt("#db_id");
				assertTrue(objectId > 0);
				Map<String, Object> params = new HashMap<>();
				params.put("objectid", objectId);
				try (ResultSet result = transaction.query(
						"SELECT data, protocol_version FROM rpobject WHERE object_id=[objectid]", params)) {
					assertTrue(result.next());
					storedBytes = result.getBytes("data");
					protocolVersion = result.getInt("protocol_version");
				}
				assertEquals(new OutputSerializer(new ByteArrayOutputStream()).getProtocolVersion(), protocolVersion);
				// Invariant: first RPObject must still compress to exactly 58 bytes
				assertEquals("First RPObject compressed bytes must equal the original 58", 58, storedBytes.length);

				// --- Reality checks ---

				// (a) Ban reason with leading/trailing spaces
				accounts.addBan(transaction, "legacy-banned", BAN_REASON, null);

				// (b) Empty-string vs absent: existing accounts have empty-string email
				//     so the email table should have no row (email.trim() == "" skips insert)
				Map<String, Object> emailCheck = new HashMap<>();
				emailCheck.put("username", USER);
				try (ResultSet emailResult = transaction.query(
						"SELECT count(*) FROM email e JOIN account a ON a.id=e.player_id"
						+ " WHERE a.username='[username]'", emailCheck)) {
					assertTrue(emailResult.next());
					assertEquals("Empty-string email must not create an email row", 0, emailResult.getInt(1));
				}

				// (c) Second RPObject: larger, deterministic lower-compressibility content
				//     Includes Unicode text, an explicit empty-string attribute, and
				//     non-patterned hex-chunk pairs to reduce compression ratio.
				RPObject larger = new RPObject();
				// Unicode: Japanese/Chinese and Latin accented
				larger.put("cn", "日本語-中文");
				larger.put("acc", "héllo-café-naïve");
				// Explicit empty string vs absent key
				larger.put("empty", "");
				// Deterministic hex-fragment pairs (each unique across all keys)
				larger.put("a1", "7f6b328b97c8863992050267bd937cc6");
				larger.put("a2", "c38e0a3e3250b743e76a3dd8415acf24");
				larger.put("a3", "8c331e4158547f1758d91839c29c1d65");
				larger.put("a4", "2fca7b8204f6186a5bbb8c7ab7c01cfe");
				larger.put("a5", "32dd6b149cb722aa4c2dd4d40a74a9cd");
				larger.put("a6", "41e32ac59a4e755a66e5753660d61d46");
				larger.put("a7", "6363a7fb895c6b6bcb78d8a0e3a09a18");
				larger.put("a8", "0ec0a5507ccae558e4ac8fd871b7d41a");
				larger.put("num1", Integer.toString(1748295610));
				larger.put("num2", Double.toString(3.14159265358979));
				larger.put("ts", Long.toString(1_000_000_000_000L));
				// Verify empty vs absent before storing
				assertTrue("Empty attribute must be present", larger.has("empty"));
				assertEquals("Empty attribute must be empty string", "", larger.get("empty"));
				assertFalse("Absent attribute must not be present", larger.has("absent-key"));
				characters.addCharacter(transaction, USER, CHARACTER2, larger, FIXTURE_TIMESTAMP);
				assertTrue(characters.hasCharacter(transaction, USER, CHARACTER2));
				largerObjectId = larger.getInt("#db_id");
				assertTrue("Second RPObject must have positive id", largerObjectId > 0);
				Map<String, Object> largerParams = new HashMap<>();
				largerParams.put("objectid", largerObjectId);
				try (ResultSet result = transaction.query(
						"SELECT data, protocol_version FROM rpobject WHERE object_id=[objectid]",
						largerParams)) {
					assertTrue(result.next());
					largerStoredBytes = result.getBytes("data");
					largerProtocolVersion = result.getInt("protocol_version");
				}
				assertEquals("Second RPObject protocol must match first", protocolVersion, largerProtocolVersion);
				assertTrue("Second RPObject must have more bytes than first (" + storedBytes.length + ")",
						largerStoredBytes.length > storedBytes.length);
				pool.commit(transaction);
			} catch (Exception e) {
				pool.rollback(transaction);
				throw e;
			}
		} finally {
			pool.close();
		}

		Path original = capture.resolve("marauroa.mv.db");
		Properties manifest = new Properties();
		try (H2FileFixtureTransaction transaction = H2FileFixtureTransaction.open(database)) {
			assertTrue(transaction.driverVersion(), transaction.driverVersion().startsWith("1.4.198"));
			assertTrue(transaction.productVersion(), transaction.productVersion().startsWith("1.4.198"));
			manifest.setProperty("driver.metadata.version", transaction.driverVersion());
			manifest.setProperty("product.metadata.version", transaction.productVersion());
			assertEquals("Capture writes must be absent before inspecting fixture", 0,
					transaction.querySingleCellInt("SELECT count(*) FROM statistics", null));
			manifest.setProperty("schema.signature", String.join("\n", transaction.schemaSignature()));
			manifest.setProperty("data.signature", String.join("\n", transaction.dataSignature()));
			// (d) Verify ban reason is preserved verbatim including leading/trailing spaces
			Map<String, Object> banParams = new HashMap<>();
			banParams.put("username", "legacy-banned");
			try (ResultSet banResult = transaction.query(
					"SELECT ab.reason FROM accountban ab JOIN account a ON a.id=ab.player_id"
					+ " WHERE a.username='[username]'", banParams)) {
				assertTrue("Ban row must exist for legacy-banned", banResult.next());
				String storedReason = banResult.getString("reason");
				assertEquals("Ban reason must preserve leading/trailing spaces", BAN_REASON, storedReason);
				assertFalse("Must have exactly one ban row", banResult.next());
			}
		}
		Files.copy(database, original);
		String jar = driverJar();
		manifest.setProperty("database.file", "marauroa.mv.db");
		manifest.setProperty("database.sha256", sha256(original));
		manifest.setProperty("database.bytes", Long.toString(Files.size(original)));
		manifest.setProperty("driver.groupId", "com.h2database");
		manifest.setProperty("driver.artifactId", "h2");
		manifest.setProperty("driver.version", "1.4.198");
		manifest.setProperty("driver.jar", jar);
		manifest.setProperty("driver.jar.sha256", sha256(Path.of(jar)));
		manifest.setProperty("capture.fork.base", "1dd59dd45f44dadd68fb7aeec834b17acb26ca7f");
		manifest.setProperty("capture.original.gitlink.tree", "bff1d78f00d39bf631bc8ece7f57d0a7f5ba1500");
		manifest.setProperty("java.version", System.getProperty("java.version"));
		manifest.setProperty("java.runtime", System.getProperty("java.runtime.name"));
		manifest.setProperty("capture.command", "mvn --batch-mode -Dtest=LegacyH2FileCaptureTest -DlegacyH2CaptureDirectory=<new-empty-directory> test");
		manifest.setProperty("initialization", "DatabaseFactory.initializeDatabase/JDBCSQLHelper/marauroa_init.sql/UpdateScript.update");
		manifest.setProperty("account.id", Integer.toString(accountId));
		manifest.setProperty("rpobject.id", Integer.toString(objectId));
		manifest.setProperty("rpobject.protocolVersion", Integer.toString(protocolVersion));
		manifest.setProperty("rpobject.sha256", sha256(storedBytes));
		manifest.setProperty("rpobject.bytes", Integer.toString(storedBytes.length));
		manifest.setProperty("rpobject2.id", Integer.toString(largerObjectId));
		manifest.setProperty("rpobject2.protocolVersion", Integer.toString(largerProtocolVersion));
		manifest.setProperty("rpobject2.sha256", sha256(largerStoredBytes));
		manifest.setProperty("rpobject2.bytes", Integer.toString(largerStoredBytes.length));
		manifest.setProperty("rpobject2.character", CHARACTER2);
		manifest.setProperty("fixture.account.prefix", "legacy-");
		manifest.setProperty("fixture.statuses", String.join(",", STATUSES));
		manifest.setProperty("fixture.character", CHARACTER);
		manifest.setProperty("fixture.attributes", "one=number one;two=2;three=3.0");
		manifest.setProperty("fixture.ban.reason", BAN_REASON);
		manifest.setProperty("fixture.rpobject2.unicode", "cn=日本語-中文;acc=héllo-café-naïve");
		manifest.setProperty("fixture.rpobject2.empty-attr", "empty");
		manifest.setProperty("fixture.rpobject2.timestamp", Long.toString(FIXTURE_TIMESTAMP.getTime()));
		try (OutputStream output = Files.newOutputStream(capture.resolve("capture.properties"))) {
			manifest.store(output, "Genuine H2 1.4.198 DAO-captured synthetic fixture");
		}
		assertTrue("Stored RPObject must have compressed content", storedBytes.length > 0);
		assertTrue("Second RPObject must have compressed content", largerStoredBytes.length > 0);
		assertArrayEquals("Original file must remain unchanged by manifest generation",
				Files.readAllBytes(original), Files.readAllBytes(database));
	}

	private static Path newEmptyDirectory(Path path) throws IOException {
		assertTrue("Capture directory must be absolute: " + path, path.isAbsolute());
		if (Files.exists(path)) {
			assertTrue("Capture path is not a directory: " + path, Files.isDirectory(path));
			try (java.util.stream.Stream<Path> entries = Files.list(path)) {
				assertTrue("Capture directory must be new and empty: " + path, entries.findFirst().isEmpty());
			}
		} else {
			Files.createDirectories(path);
		}
		return path;
	}

	static String sha256(Path path) throws Exception {
		return sha256(Files.readAllBytes(path));
	}

	static String sha256(byte[] bytes) throws Exception {
		StringBuilder result = new StringBuilder();
		for (byte value : MessageDigest.getInstance("SHA-256").digest(bytes)) {
			result.append(String.format("%02x", value & 0xff));
		}
		return result.toString();
	}

	private static String driverJar() throws URISyntaxException {
		return Path.of(org.h2.Driver.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
	}
}
