/***************************************************************************
 *                   (C) Copyright 2007-2011 - Marauroa                    *
 ***************************************************************************
 ***************************************************************************
 *                                                                         *
 *   This program is free software; you can redistribute it and/or modify  *
 *   it under the terms of the GNU General Public License as published by  *
 *   the Free Software Foundation; either version 2 of the License, or     *
 *   (at your option) any later version.                                   *
 *                                                                         *
 ***************************************************************************/
package marauroa.server.db.adapter;

import java.io.IOException;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import java.util.Properties;

import marauroa.common.Log4J;
import marauroa.common.Logger;
import marauroa.server.db.DatabaseConnectionException;

/**
 * abstracts from H2 specifications
 *
 * @author hendrik
 */
public class H2DatabaseAdapter extends AbstractDatabaseAdapter {
	private static Logger logger = Log4J.getLogger(H2DatabaseAdapter.class);

	/** last generated key captured by an INSERT on this adapter instance */
	private int lastInsertId = 0;

	/**
	 * creates a new H2Adapter
	 *
	 * @param connInfo parameters specifying the connection
	 * @throws DatabaseConnectionException if the connection cannot be established.
	 */
	public H2DatabaseAdapter(Properties connInfo) throws DatabaseConnectionException {
		super(connInfo);
	}

	/**
	 * creates a new H2Adapter for test purposes, without connection to the DB
	 *
	 * @throws DatabaseConnectionException if the connection cannot be established.
	 */
	protected H2DatabaseAdapter() throws DatabaseConnectionException {
		super();
	}

	@Override
	protected Connection createConnection(Properties connInfo) throws SQLException, DatabaseConnectionException {
		Properties ownedConnectionInfo = new Properties();
		ownedConnectionInfo.putAll(connInfo);
		String jdbcUrl = connInfo.getProperty("jdbc_url", "");
		// H2 forbids disabling its automatic close in AUTO_SERVER mode.
		if (!jdbcUrl.toUpperCase(Locale.ENGLISH).contains(";AUTO_SERVER=TRUE")) {
			// The queue worker closes the pool after draining, before the JVM terminates.
			ownedConnectionInfo.setProperty("jdbc_url", jdbcUrl + ";DB_CLOSE_ON_EXIT=FALSE");
		}
		Connection con = super.createConnection(ownedConnectionInfo);
		DatabaseMetaData meta = con.getMetaData();
		String name = meta.getDatabaseProductName();
		if (name.toLowerCase(Locale.ENGLISH).indexOf("h2") < 0) {
			logger.warn("Using H2DatabaseAdapter to connect to " + name, new Throwable());
		}
		if (connInfo.getProperty("jdbc_url", "").toLowerCase(Locale.ENGLISH).indexOf(";mode=") > -1) {
			logger.warn("The configuration parameter jdbc_url configures H2 for compatibility mode. This is likely to cause trouble.");
		}
		return con;
	}

	/**
	 * rewrites ALTER TABLE statements to remove the "COLUMNS (" part
	 *
	 * @param sql original SQL statement
	 * @return modified SQL statement
	 */
	@Override
	protected String rewriteSql(String sql) {
		String mySql = sql.trim();
		String mySqlLower = mySql.toLowerCase(Locale.ENGLISH);
		if (mySqlLower.startsWith("alter table")) {
			int posColumn = mySqlLower.indexOf(" column");
			if (posColumn > -1) {
				int posBracket = mySql.indexOf("(", posColumn);
				int posClose = mySql.lastIndexOf(")");
				mySql = mySql.substring(0, posColumn + 1)
						+ mySql.substring(posBracket + 1, posClose) + ";";
				mySql = mySql.replace(", PRIMARY KEY(id)", "");
			}
		}
		return mySql;
	}

	/**
	 * Executes an SQL statement and captures any generated row key.
	 *
	 * <p>H2 2.x removed {@code LAST_INSERT_ID()}; this override uses
	 * {@link Statement#RETURN_GENERATED_KEYS} to capture the key instead,
	 * storing it per adapter instance so callers can retrieve it via
	 * {@link #getLastInsertId(String, String)}.
	 */
	@Override
	public int execute(String sql) throws SQLException {
		String mySql = rewriteSql(sql);
		if ((mySql == null) || mySql.equals("")) {
			return -3;
		}
		int res = -2;
		Statement statement = connection.createStatement();
		try {
			boolean resultType = statement.execute(mySql, Statement.RETURN_GENERATED_KEYS);
			if (!resultType) {
				res = statement.getUpdateCount();
			}
			ResultSet generatedKeys = statement.getGeneratedKeys();
			try {
				if (generatedKeys.next()) {
					Object key = generatedKeys.getObject(1);
					if (key instanceof Number) {
						lastInsertId = ((Number) key).intValue();
					}
				}
			} finally {
				generatedKeys.close();
			}
		} finally {
			statement.close();
		}
		return res;
	}

	/**
	 * Executes a parameterised SQL statement and captures any generated row key.
	 *
	 * <p>Mirrors {@link #execute(String)} but prepares the statement with stream
	 * parameters bound via {@link PreparedStatement#setBinaryStream}.
	 */
	@Override
	public int execute(String sql, InputStream... inputStreams) throws SQLException, IOException {
		String mySql = rewriteSql(sql);
		int res = -2;
		PreparedStatement statement = connection.prepareStatement(mySql, Statement.RETURN_GENERATED_KEYS);
		try {
			int i = 1; // yes, jdbc starts counting at 1.
			for (InputStream inputStream : inputStreams) {
				statement.setBinaryStream(i, inputStream, inputStream.available());
				i++;
			}
			res = statement.executeUpdate();
			ResultSet generatedKeys = statement.getGeneratedKeys();
			try {
				if (generatedKeys.next()) {
					Object key = generatedKeys.getObject(1);
					if (key instanceof Number) {
						lastInsertId = ((Number) key).intValue();
					}
				}
			} finally {
				generatedKeys.close();
			}
		} finally {
			statement.close();
		}
		return res;
	}

	/**
	 * Returns the last generated key captured by the most recent INSERT on this adapter.
	 *
	 * <p>The value is stored per adapter instance and is never shared across
	 * independent adapter objects. It remains unchanged after non-generating
	 * statements such as updates.
	 */
	@Override
	public int getLastInsertId(String table, String idcolumn) throws SQLException {
		return lastInsertId;
	}

	@Override
	public boolean doesTableExist(String table) throws SQLException {
		DatabaseMetaData meta = connection.getMetaData();
		ResultSet result = meta.getTables(null, null, table.toUpperCase(Locale.ENGLISH), null);
		boolean res = result.next();
		result.close();
		return res;
	}

	@Override
	public boolean doesColumnExist(String table, String column) throws SQLException {
		DatabaseMetaData meta = connection.getMetaData();
		ResultSet result = meta.getColumns(null, null, table.toUpperCase(Locale.ENGLISH),
				column.toUpperCase(Locale.ENGLISH));
		boolean res = result.next();
		result.close();
		return res;
	}

	@Override
	public int getColumnLength(String table, String column) throws SQLException {
		DatabaseMetaData meta = connection.getMetaData();
		ResultSet result = meta.getColumns(null, null, table.toUpperCase(Locale.ENGLISH),
				column.toUpperCase(Locale.ENGLISH));
		if (result.next()) {
			return result.getInt("COLUMN_SIZE");
		}
		return -1;
	}

}
