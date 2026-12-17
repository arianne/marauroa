/***************************************************************************
 *                   (C) Copyright 2026 - Marauroa                         *
 ***************************************************************************/
package marauroa.server.db;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

import marauroa.server.db.adapter.H2DatabaseAdapter;

/**
 * Test-only transaction around a real file-backed H2 adapter. It deliberately
 * does not install itself in TransactionPool, DAORegister, or Configuration.
 */
public final class H2FileFixtureTransaction extends DBTransaction implements AutoCloseable {
	private final FixtureH2DatabaseAdapter adapter;

	private H2FileFixtureTransaction(FixtureH2DatabaseAdapter adapter) {
		super(adapter);
		this.adapter = adapter;
		setThread(Thread.currentThread());
	}

	public static H2FileFixtureTransaction open(Path databaseFile) throws IOException, SQLException {
		Path file = databaseFile.toAbsolutePath().normalize();
		if (!Files.isRegularFile(file) || Files.size(file) == 0L) {
			throw new IOException("Genuine non-empty legacy H2 file is required: " + file);
		}
		String base = file.toString();
		if (!base.endsWith(".mv.db")) {
			throw new IOException("Expected an H2 MVStore file: " + file);
		}
		Properties properties = new Properties();
		properties.setProperty("jdbc_class", "org.h2.Driver");
		properties.setProperty("database_adapter", H2DatabaseAdapter.class.getName());
		properties.setProperty("jdbc_url", "jdbc:h2:file:" + base.substring(0, base.length() - 6));
		properties.setProperty("jdbc_user", "sa");
		properties.setProperty("jdbc_pwd", "");
		try {
			return new H2FileFixtureTransaction(new FixtureH2DatabaseAdapter(properties));
		} catch (DatabaseConnectionException e) {
			throw new SQLException("Unable to open legacy H2 file copy " + file, e);
		}
	}

	/** Create a new isolated fixture and run the real canonical schema path. */
	public static H2FileFixtureTransaction initialize(Path databaseFile) throws Exception {
		Path file = databaseFile.toAbsolutePath().normalize();
		if (Files.exists(file)) {
			throw new IOException("Refusing to initialize an existing database: " + file);
		}
		Files.createDirectories(file.getParent());
		H2FileFixtureTransaction transaction = openNew(file);
		boolean complete = false;
		try {
			if (!new JDBCSQLHelper(transaction).runDBScript("marauroa/server/marauroa_init.sql")) {
				throw new SQLException("Canonical marauroa_init.sql did not complete");
			}
			new UpdateScript().update(transaction);
			transaction.commitWork();
			complete = true;
			return transaction;
		} finally {
			if (!complete) {
				transaction.rollbackWork();
				transaction.closeWork();
			}
		}
	}

	private static H2FileFixtureTransaction openNew(Path file) throws Exception {
		Properties properties = new Properties();
		properties.setProperty("jdbc_class", "org.h2.Driver");
		properties.setProperty("database_adapter", H2DatabaseAdapter.class.getName());
		properties.setProperty("jdbc_url", "jdbc:h2:file:"
				+ file.toString().substring(0, file.toString().length() - 6));
		properties.setProperty("jdbc_user", "sa");
		properties.setProperty("jdbc_pwd", "");
		return new H2FileFixtureTransaction(new FixtureH2DatabaseAdapter(properties));
	}

	public void commitWork() throws SQLException {
		commit();
	}

	public void rollbackWork() {
		try {
			rollback();
		} catch (SQLException e) {
			throw new IllegalStateException("Unable to roll back test transaction", e);
		}
	}

	public void closeWork() {
		close();
	}

	@Override
	public void close() {
		super.close();
	}

	public String driverVersion() throws SQLException {
		return connection().getMetaData().getDriverVersion();
	}

	public String productVersion() throws SQLException {
		return connection().getMetaData().getDatabaseProductVersion();
	}

	public List<String> schemaSignature() throws SQLException {
		Connection connection = connection();
		List<String> tables = new ArrayList<>();
		try (ResultSet result = connection.getMetaData().getTables(null, "PUBLIC", null, null)) {
			while (result.next()) {
				String type = result.getString("TABLE_TYPE");
				if ("TABLE".equals(type) || "BASE TABLE".equals(type)) {
					tables.add(result.getString("TABLE_NAME").toUpperCase(Locale.ROOT));
				}
			}
		}
		Collections.sort(tables);
		List<String> signature = new ArrayList<>();
		for (String table : tables) {
			try (ResultSet result = connection.getMetaData().getColumns(null, "PUBLIC", table, null)) {
				while (result.next()) {
					signature.add("COLUMN:" + table + ":" + result.getString("COLUMN_NAME")
							+ ":" + result.getInt("ORDINAL_POSITION") + ":type=" + result.getInt("DATA_TYPE")
							+ ":size=" + result.getInt("COLUMN_SIZE") + ":nullable=" + result.getInt("NULLABLE"));
				}
			}
			try (ResultSet result = connection.getMetaData().getPrimaryKeys(null, "PUBLIC", table)) {
				while (result.next()) {
					signature.add("PK:" + table + ":" + result.getString("COLUMN_NAME")
							+ ":" + result.getShort("KEY_SEQ"));
				}
			}
			try (ResultSet result = connection.getMetaData().getImportedKeys(null, "PUBLIC", table)) {
				while (result.next()) {
					signature.add("FK:" + table + ":" + result.getString("FKCOLUMN_NAME") + "->"
							+ result.getString("PKTABLE_NAME") + "." + result.getString("PKCOLUMN_NAME")
							+ ":" + result.getShort("KEY_SEQ"));
				}
			}
			try (ResultSet result = connection.getMetaData().getIndexInfo(null, "PUBLIC", table, false, false)) {
				while (result.next()) {
					if (result.getString("COLUMN_NAME") != null) {
						signature.add("INDEX:" + table + ":" + result.getString("COLUMN_NAME")
								+ ":nonUnique=" + result.getBoolean("NON_UNIQUE")
								+ ":position=" + result.getShort("ORDINAL_POSITION")
								+ ":order=" + result.getString("ASC_OR_DESC"));
					}
				}
			}
		}
		Collections.sort(signature);
		return signature;
	}

	public List<String> dataSignature() throws SQLException {
		List<String> tables = new ArrayList<>();
		try (ResultSet result = connection().getMetaData().getTables(null, "PUBLIC", null, null)) {
			while (result.next()) {
				String type = result.getString("TABLE_TYPE");
				if ("TABLE".equals(type) || "BASE TABLE".equals(type)) {
					tables.add(result.getString("TABLE_NAME").toUpperCase(Locale.ROOT));
				}
			}
		}
		Collections.sort(tables);
		List<String> rows = new ArrayList<>();
		for (String table : tables) {
			List<String> columns = new ArrayList<>();
			try (ResultSet result = connection().getMetaData().getColumns(null, "PUBLIC", table, null)) {
				while (result.next()) {
					columns.add(result.getInt("ORDINAL_POSITION") + ":" + result.getString("COLUMN_NAME"));
				}
			}
			Collections.sort(columns);
			StringBuilder sql = new StringBuilder("SELECT * FROM \"").append(table).append("\"");
			try (java.sql.PreparedStatement statement = connection().prepareStatement(sql.toString());
					ResultSet result = statement.executeQuery()) {
				ResultSetMetaData metadata = result.getMetaData();
				while (result.next()) {
					StringBuilder row = new StringBuilder(table);
					for (int index = 1; index <= metadata.getColumnCount(); index++) {
						row.append('|').append(metadata.getColumnName(index)).append('=')
								.append(canonical(result.getObject(index)));
					}
					rows.add(row.toString());
				}
			}
		}
		Collections.sort(rows);
		return rows;
	}

	private static String canonical(Object value) throws SQLException {
		if (value == null) {
			return "null";
		}
		if (value instanceof byte[]) {
			return "bytes:" + Base64.getEncoder().encodeToString((byte[]) value);
		}
		if (value instanceof Blob) {
			Blob blob = (Blob) value;
			try {
				return "bytes:" + Base64.getEncoder().encodeToString(blob.getBytes(1L, (int) blob.length()));
			} finally {
				blob.free();
			}
		}
		if (value instanceof Clob) {
			Clob clob = (Clob) value;
			try {
				return "text:" + clob.getSubString(1L, (int) clob.length());
			} finally {
				clob.free();
			}
		}
		if (value instanceof Timestamp) {
			return "timestamp:" + ((Timestamp) value).toLocalDateTime();
		}
		return value.getClass().getName() + ':' + value;
	}

	private Connection connection() {
		return adapter.jdbcConnection();
	}

	private static final class FixtureH2DatabaseAdapter extends H2DatabaseAdapter {
		private FixtureH2DatabaseAdapter(Properties properties) throws DatabaseConnectionException {
			super(properties);
		}

		private Connection jdbcConnection() {
			return connection;
		}
	}
}
