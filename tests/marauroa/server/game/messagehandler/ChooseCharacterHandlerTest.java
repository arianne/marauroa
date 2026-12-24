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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import marauroa.common.game.RPObject;
import marauroa.common.net.Channel;
import marauroa.common.net.message.MessageC2SChooseCharacter;
import marauroa.common.net.message.MessageS2CChooseCharacterNACK;
import marauroa.server.game.Statistics;
import marauroa.server.game.container.ClientState;
import marauroa.server.game.container.PlayerEntry;
import marauroa.server.game.container.PlayerEntryContainer;
import marauroa.server.game.dbcommand.LoadCharacterCommand;

/**
 * Tests state cleanup and lock handling in ChooseCharacterHandler.
 */
public class ChooseCharacterHandlerTest {

	private PlayerEntryContainer container;
	private HandlerTestSupport.RecordingNetworkServerManager netMan;
	private ChooseCharacterHandler handler;
	private Channel channel;
	private PlayerEntry entry;

	@Before
	public void setUp() throws Exception {
		container = PlayerEntryContainer.getContainer();
		netMan = new HandlerTestSupport.RecordingNetworkServerManager();
		handler = new ChooseCharacterHandler();
		handler.init(netMan, null, container, Statistics.getStatistics(), null);
		channel = HandlerTestSupport.createChannel();
	}

	@After
	public void tearDown() {
		if (entry != null && container.has(entry.clientid)) {
			container.remove(entry.clientid);
		}
		for (PlayerEntry candidate : container) {
			if (candidate.channel == channel) {
				container.remove(candidate.clientid);
			}
		}
	}

	@Test
	public void testNullCharacterIsRejectedAndClearsState() throws Exception {
		entry = container.add(channel);
		entry.state = ClientState.LOGIN_COMPLETE;
		entry.username = "user";
		entry.character = "oldchar";
		entry.object = new RPObject();

		MessageC2SChooseCharacter msg = new MessageC2SChooseCharacter(channel, null);
		msg.setClientID(entry.clientid);
		handler.process(msg);

		assertEquals(ClientState.LOGIN_COMPLETE, entry.state);
		assertNull(entry.character);
		assertNull(entry.object);
		assertEquals(1, netMan.sentMessages.size());
		assertTrue(netMan.sentMessages.get(0) instanceof MessageS2CChooseCharacterNACK);
		HandlerTestSupport.assertWriteLockReleased(container.getLock());
	}

	@Test
	public void testFailedCharacterLoadClearsCharacterAndObject() throws Exception {
		entry = container.add(channel);
		entry.state = ClientState.LOGIN_COMPLETE;
		entry.username = "user";
		entry.character = "char1";
		entry.object = new RPObject();

		LoadCharacterCommand cmd = new LoadCharacterCommand("user", "char1",
				handler, entry.clientid, channel, 0);
		handler.handleDelayedEvent(null, cmd);

		assertEquals(ClientState.LOGIN_COMPLETE, entry.state);
		assertNull(entry.character);
		assertNull(entry.object);
		assertEquals(1, netMan.sentMessages.size());
		assertTrue(netMan.sentMessages.get(0) instanceof MessageS2CChooseCharacterNACK);
		HandlerTestSupport.assertWriteLockReleased(container.getLock());
	}

	@Test
	public void testStaleCharacterLoadResultIsIgnored() throws Exception {
		entry = container.add(channel);
		entry.state = ClientState.LOGIN_COMPLETE;
		entry.username = "user";
		entry.character = "current";
		RPObject currentObject = new RPObject();
		entry.object = currentObject;

		LoadCharacterCommand cmd = new LoadCharacterCommand("user", "stale",
				handler, entry.clientid, channel, 0) {
			@Override
			public RPObject getObject() {
				return new RPObject();
			}
		};
		handler.handleDelayedEvent(null, cmd);

		assertEquals(ClientState.LOGIN_COMPLETE, entry.state);
		assertEquals("current", entry.character);
		assertEquals(currentObject, entry.object);
		assertTrue(netMan.sentMessages.isEmpty());
		HandlerTestSupport.assertWriteLockReleased(container.getLock());
	}

	@Test
	public void testOldEntryPathReleasesLock() throws Exception {
		entry = container.add(channel);
		entry.state = ClientState.LOGIN_COMPLETE;
		entry.username = "user";
		entry.character = "char1";
		entry.object = new RPObject();

		Channel otherChannel = HandlerTestSupport.createChannel();
		PlayerEntry oldEntry = container.add(otherChannel);
		oldEntry.character = "char1";
		oldEntry.username = "other";

		LoadCharacterCommand cmd = new LoadCharacterCommand("user", "char1",
				handler, entry.clientid, channel, 0) {
			@Override
			public RPObject getObject() {
				return new RPObject();
			}
		};
		handler.handleDelayedEvent(null, cmd);

		assertNull(container.get(entry.clientid));
		assertEquals(1, netMan.disconnectedChannels.size());
		assertEquals(channel, netMan.disconnectedChannels.get(0));
		HandlerTestSupport.assertWriteLockReleased(container.getLock());
		container.remove(oldEntry.clientid);
	}
}
