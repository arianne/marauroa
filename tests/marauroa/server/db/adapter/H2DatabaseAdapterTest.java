/***************************************************************************
 *                   (C) Copyright 2007-2010 - Marauroa                    *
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

import static org.hamcrest.CoreMatchers.equalTo;
import static org.hamcrest.CoreMatchers.not;
import static org.junit.Assert.assertThat;
import static org.junit.Assert.assertTrue;

import java.util.Properties;

import org.junit.Test;

/**
 * testsfor H2DatabaseAdapter
 *
 * @author hendrik
 */
public class H2DatabaseAdapterTest {

	/**
	 * tests for rewriteSql
	 */
	@Test
	public void testRewriteSql() {
		H2DatabaseAdapter adapter = new H2DatabaseAdapter();
		assertThat(adapter.rewriteSql(""), equalTo(""));
		assertThat(adapter.rewriteSql("AltEr TablE loginEvent ADD COlumN (service CHAR(10));"), equalTo("AltEr TablE loginEvent ADD service CHAR(10);"));
		assertThat(adapter.rewriteSql("AltEr TablE loginEvent ADD COlumN   (  service CHAR(10)  )   ;  "), equalTo("AltEr TablE loginEvent ADD   service CHAR(10)  ;"));
	}

	/**
	 * Returns connection properties for a named in-memory H2 database.
	 */
	private static Properties inMemoryConnInfo(String dbName) {
		Properties p = new Properties();
		p.setProperty("jdbc_class", "org.h2.Driver");
		p.setProperty("jdbc_url", "jdbc:h2:mem:" + dbName + ";DB_CLOSE_DELAY=-1");
		p.setProperty("jdbc_user", "sa");
		p.setProperty("jdbc_pwd", "");
		return p;
	}

	/**
	 * INSERT into a table with AUTO_INCREMENT produces a generated key > 0,
	 * and successive inserts each return a larger key.
	 */
	@Test
	public void testGeneratedKeyAdvancesOnInsert() throws Exception {
		H2DatabaseAdapter adapter = new H2DatabaseAdapter(inMemoryConnInfo("genkey_advance_" + System.nanoTime()));
		try {
			adapter.execute("CREATE TABLE t (id INT AUTO_INCREMENT PRIMARY KEY, v VARCHAR(10))");
			adapter.execute("INSERT INTO t (v) VALUES ('a')");
			int first = adapter.getLastInsertId("t", "id");
			assertTrue("first generated key must be > 0, was " + first, first > 0);

			adapter.execute("INSERT INTO t (v) VALUES ('b')");
			int second = adapter.getLastInsertId("t", "id");
			assertTrue("second key must be > first, was second=" + second + " first=" + first, second > first);

			adapter.commit();
		} finally {
			adapter.close();
		}
	}

	/**
	 * An UPDATE (non-generating statement) leaves the last captured key unchanged.
	 */
	@Test
	public void testUpdateDoesNotChangeLastKey() throws Exception {
		H2DatabaseAdapter adapter = new H2DatabaseAdapter(inMemoryConnInfo("genkey_update_" + System.nanoTime()));
		try {
			adapter.execute("CREATE TABLE t (id INT AUTO_INCREMENT PRIMARY KEY, v VARCHAR(10))");
			adapter.execute("INSERT INTO t (v) VALUES ('x')");
			int keyAfterInsert = adapter.getLastInsertId("t", "id");

			adapter.execute("UPDATE t SET v='y' WHERE v='x'");
			int keyAfterUpdate = adapter.getLastInsertId("t", "id");

			assertThat("UPDATE must not change the last captured key",
					keyAfterUpdate, equalTo(keyAfterInsert));
			adapter.commit();
		} finally {
			adapter.close();
		}
	}

	/**
	 * Two independent adapter instances never share generated keys.
	 */
	@Test
	public void testIndependentAdaptersDoNotShareKeys() throws Exception {
		String baseName = "genkey_indep_" + System.nanoTime();
		H2DatabaseAdapter a1 = new H2DatabaseAdapter(inMemoryConnInfo(baseName));
		H2DatabaseAdapter a2 = new H2DatabaseAdapter(inMemoryConnInfo(baseName));
		try {
			a1.execute("CREATE TABLE IF NOT EXISTS t (id INT AUTO_INCREMENT PRIMARY KEY, v VARCHAR(10))");
			a1.commit();

			a1.execute("INSERT INTO t (v) VALUES ('from-a1')");
			int key1 = a1.getLastInsertId("t", "id");

			a2.execute("INSERT INTO t (v) VALUES ('from-a2')");
			int key2 = a2.getLastInsertId("t", "id");

			assertThat("adapters must not share generated keys; a1=" + key1 + " a2=" + key2,
					key1, not(equalTo(key2)));
			a1.commit();
			a2.commit();
		} finally {
			a1.close();
			a2.close();
		}
	}

}
