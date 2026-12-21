/***************************************************************************
 *                   (C) Copyright 2026 - Faiumoni e. V.                  *
 ***************************************************************************
 ***************************************************************************
 *                                                                         *
 *   This program is free software; you can redistribute it and/or modify  *
 *   it under the terms of the GNU General Public License as published by  *
 *   the Free Software Foundation; either version 2 of the License, or     *
 *   (at your option) any later version.                                   *
 *                                                                         *
 ***************************************************************************/
package marauroa.server.net.validator;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.net.InetAddress;
import java.net.InetSocketAddress;

import org.junit.Test;

import marauroa.common.net.Channel;

/**
 * Tests for InetAddressMask and IPv4/IPv6 ban handling.
 */
public class InetAddressMaskTest {

	@Test
	public void testIPv4RangeMasksHostBits() throws Exception {
		InetAddressMask mask = new InetAddressMask("192.168.1.42", "255.255.255.0");

		assertEquals("192.168.1.0/255.255.255.0", mask.toString());
		assertTrue(mask.matches(InetAddress.getByName("192.168.1.0")));
		assertTrue(mask.matches(InetAddress.getByName("192.168.1.255")));
		assertFalse(mask.matches(InetAddress.getByName("192.168.2.1")));
		assertFalse(mask.matches(InetAddress.getByName("2001:db8::1")));
	}

	@Test
	public void testIPv6Range() throws Exception {
		InetAddressMask mask = new InetAddressMask("2001:db8::1", "ffff:ffff:ffff:ffff::");

		assertTrue(mask.matches(InetAddress.getByName("2001:db8:0:0:ffff::1")));
		assertFalse(mask.matches(InetAddress.getByName("2001:db8:0:1::1")));
		assertFalse(mask.matches(InetAddress.getByName("192.168.1.1")));
	}

	@Test
	public void testAddBanAcceptsIPv6Channel() throws Exception {
		ConnectionValidator validator = new ConnectionValidator();
		try {
			InetAddress address = InetAddress.getByName("2001:db8::1");
			Channel channel = new Channel(null, new InetSocketAddress(address, 0), null);

			validator.addBan(channel, 60000);

			assertTrue(validator.iterator().hasNext());
			InetAddressMask ban = validator.iterator().next();
			assertTrue(ban.matches(address));
			assertFalse(ban.matches(InetAddress.getByName("2001:db8::2")));
		} finally {
			validator.finish();
		}
	}
}
