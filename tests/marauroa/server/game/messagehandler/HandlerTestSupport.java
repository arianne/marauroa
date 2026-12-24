/***************************************************************************
 *                   (C) Copyright 2026 - Marauroa                         *
 ***************************************************************************
 ***************************************************************************
 *                                                                         *
 *   This program is free software; you can redistribute it and/or modify  *
 *   it under the terms of the GNU General Public License as published by  *
 *   the Free Software Foundation; either version 2 of the License, or     *
 *   (at your option) any later version.                                   *
 *                                                                         *
 ***************************************************************************/
package marauroa.server.game.messagehandler;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import java.lang.reflect.Field;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import marauroa.common.net.Channel;
import marauroa.common.net.message.Message;
import marauroa.server.RWLock;
import marauroa.server.net.IDisconnectedListener;
import marauroa.server.net.INetworkServerManager;
import marauroa.server.net.validator.ConnectionValidator;

/**
 * Shared test helpers for message handler tests.
 */
final class HandlerTestSupport {

	private HandlerTestSupport() {
		// utility class
	}

	static Channel createChannel() throws Exception {
		InetAddress address = InetAddress.getByName("127.0.0.1");
		return new Channel(null, new InetSocketAddress(address, 1), null);
	}

	static void assertWriteLockReleased(RWLock lock) throws Exception {
		Field field = RWLock.class.getDeclaredField("lock");
		field.setAccessible(true);
		try {
			ReentrantReadWriteLock delegate = (ReentrantReadWriteLock) field.get(lock);
			assertFalse("Write lock was not released", delegate.isWriteLocked());
			assertEquals("Write lock was not released", 0, delegate.getWriteHoldCount());
		} finally {
			field.setAccessible(false);
		}
	}

	static class RecordingNetworkServerManager implements INetworkServerManager {
		final List<Message> sentMessages = new ArrayList<Message>();
		final List<Channel> disconnectedChannels = new ArrayList<Channel>();

		public void registerDisconnectedListener(IDisconnectedListener listener) {
			// not needed by these tests
		}

		public ConnectionValidator getValidator() {
			return null;
		}

		public Message getMessage() {
			return null;
		}

		public void sendMessage(Message msg) {
			sentMessages.add(msg);
		}

		public void disconnectClient(Channel channel) {
			disconnectedChannels.add(channel);
		}

		public void start() {
			// not needed by these tests
		}

		public void finish() {
			// not needed by these tests
		}

		public Object getChannel(Object internalChannel) {
			return null;
		}
	}
}
