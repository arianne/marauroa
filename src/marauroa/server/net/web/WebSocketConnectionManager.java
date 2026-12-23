/***************************************************************************
 *                   (C) Copyright 2010-2026 - Marauroa                    *
 ***************************************************************************
 ***************************************************************************
 *                                                                         *
 *   This program is free software; you can redistribute it and/or modify  *
 *   it under the terms of the GNU General Public License as published by  *
 *   the Free Software Foundation; either version 2 of the License, or     *
 *   (at your option) any later version.                                   *
 *                                                                         *
 ***************************************************************************/
package marauroa.server.net.web;

import java.io.IOException;
import java.net.InetAddress;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import org.json.simple.JSONValue;

import marauroa.common.Configuration;
import marauroa.common.Log4J;
import marauroa.common.Logger;
import marauroa.common.TimeoutConf;
import marauroa.common.net.Channel;
import marauroa.common.net.ConnectionManager;
import marauroa.common.net.MessageFactory;
import marauroa.common.net.message.Message;
import marauroa.common.net.message.MessageC2SLoginRequestKey;
import marauroa.common.net.message.MessageS2CLoginNACK;
import marauroa.server.marauroad;
import marauroa.server.db.command.DBCommand;
import marauroa.server.db.command.DBCommandPriority;
import marauroa.server.db.command.DBCommandQueue;
import marauroa.server.game.container.ClientState;
import marauroa.server.game.container.PlayerEntry;
import marauroa.server.game.container.PlayerEntryContainer;
import marauroa.server.game.dbcommand.LoadAllActiveCharactersCommand;
import marauroa.server.game.messagehandler.SendCharacterListHandler;
import marauroa.server.net.INetworkServerManager;
import marauroa.server.net.IServerManager;
import marauroa.server.net.flood.FloodMeasure;
import marauroa.server.net.flood.IFloodCheck;
import marauroa.server.net.nio.FloodCheck;

/**
 * a network manager implementation that uses a websocket server for web based clients.
 *
 * @author hendrik
 */
public class WebSocketConnectionManager implements ConnectionManager {

	private static Logger logger = Log4J.getLogger(WebSocketConnectionManager.class);

	private final IServerManager serverManager;
	private final Set<WebSocketChannel> channels = Collections.synchronizedSet(new HashSet<WebSocketChannel>());
	private final Map<WebSocketChannel, FloodMeasure> floodMeasures = Collections.synchronizedMap(new HashMap<WebSocketChannel, FloodMeasure>());
	private final IFloodCheck floodCheck;
	private final int maxNumberOfPlayers;
	private final int parallelConnectionLimit;
	private final String ipWhiteList;
	private static WebSocketConnectionManager instance;

	synchronized static WebSocketConnectionManager get() {
		if (instance == null) {
			instance = new WebSocketConnectionManager((IServerManager)  marauroad.getMarauroa().getNetMan());
		}
		return instance;
	}

	/**
	 * creates a new WebSocketServerManager
	 *
	 * @param netMan classic network server manager.
	 */
	WebSocketConnectionManager(IServerManager netMan) {
		this.serverManager = netMan;
		this.floodCheck = new FloodCheck((INetworkServerManager) netMan);

		int maxPlayers = 128;
		int parallelLimit = TimeoutConf.PARALLEL_CONNECTION_LIMIT;
		String whiteList = "127.0.0.1";
		try {
			Configuration conf = Configuration.getConfiguration();
			maxPlayers = conf.getInt("max_number_of_players", maxPlayers);
			parallelLimit = conf.getInt("parallel_connection_limit", parallelLimit);
			whiteList = conf.get("ip_whitelist", whiteList);
		} catch (IOException e) {
			logger.error("Cannot read configuration", e);
		}
		this.maxNumberOfPlayers = maxPlayers;
		this.parallelConnectionLimit = parallelLimit;
		this.ipWhiteList = whiteList;
	}

	/**
	 * a client connected
	 *
	 * @param webSocketChannel channel to the client
	 * @return true if the connection was accepted
	 */
	boolean onConnect(WebSocketChannel webSocketChannel) {
		Channel channel = serverManager.onConnect(this, webSocketChannel.getAddress(), webSocketChannel);
		if (channel == null) {
			logger.debug("Rejected WebSocket connection from banned address: " + webSocketChannel.getAddress());
			webSocketChannel.close();
			return false;
		}

		try {
			if (!acceptConnection(webSocketChannel, channel)) {
				rejectConnection(webSocketChannel, channel, MessageS2CLoginNACK.Reasons.SERVER_IS_FULL);
				return false;
			}
		} catch (RuntimeException e) {
			logger.error("Error while accepting WebSocket connection from " + webSocketChannel.getAddress(), e);
			serverManager.onDisconnect(this, webSocketChannel);
			webSocketChannel.close();
			return false;
		}

		channels.add(webSocketChannel);
		floodMeasures.put(webSocketChannel, new FloodMeasure(channel));
		PlayerEntry entry = PlayerEntryContainer.getContainer().add(channel);

		// If the user is already authenticated, we must skip the login process (ban-check, last login logging, etc.)
		if (webSocketChannel.getUsername() != null) {
			entry.state = ClientState.LOGIN_COMPLETE;
			entry.username = webSocketChannel.getUsername();
			entry.disableTimeout();

			// greet the client with a character list (which allows the client to learn its clientid)
			DBCommand command = new LoadAllActiveCharactersCommand(entry.username,
					new SendCharacterListHandler((INetworkServerManager) serverManager, 0),
					entry.clientid, channel, 0);
			DBCommandQueue.get().enqueue(command, DBCommandPriority.CRITICAL);
		} else {
			entry.state = ClientState.CONNECTION_ACCEPTED;
			entry.disableTimeout();
			Message msg = new MessageC2SLoginRequestKey(channel, true);
			msg.setClientID(entry.clientid);
			serverManager.onMessage(this, webSocketChannel, msg);
		}
		return true;
	}

	private boolean acceptConnection(WebSocketChannel webSocketChannel, Channel channel) {
		PlayerEntryContainer container = PlayerEntryContainer.getContainer();
		if (container.size() >= maxNumberOfPlayers) {
			PlayerEntry candidate = container.getIdleEntry();
			if (candidate != null) {
				logger.info("Server is full, removing idle player entry " + candidate.clientid);
				candidate.channel.getConnectionManager().close(candidate.channel.getInternalChannel());
				container.remove(candidate.clientid);
			}
		}
		if (container.size() >= maxNumberOfPlayers) {
			logger.warn("Server is full, rejecting WebSocket client at " + webSocketChannel.getAddress());
			return false;
		}

		InetAddress address = channel.getInetAddress();
		if ((address != null) && !isWhiteListed(address.getHostAddress())) {
			int count = countConnectionsFromAddress(address);
			if (count >= parallelConnectionLimit) {
				logger.warn("Too many parallel connections from " + address + ", rejecting WebSocket client");
				return false;
			}
		}
		return true;
	}

	private boolean isWhiteListed(String address) {
		if (ipWhiteList == null) {
			return false;
		}
		for (String entry : ipWhiteList.split(",")) {
			if (entry.trim().equals(address)) {
				return true;
			}
		}
		return false;
	}

	private int countConnectionsFromAddress(InetAddress address) {
		int count = 0;
		for (PlayerEntry entry : PlayerEntryContainer.getContainer()) {
			try {
				InetAddress entryAddress = entry.getAddress();
				if ((entryAddress != null) && address.getHostAddress().equals(entryAddress.getHostAddress())) {
					count++;
				}
			} catch (RuntimeException e) {
				logger.debug("Cannot determine address of player entry", e);
			}
		}
		return count;
	}

	private void rejectConnection(WebSocketChannel webSocketChannel, Channel channel, MessageS2CLoginNACK.Reasons reason) {
		try {
			send(webSocketChannel, new MessageS2CLoginNACK(channel, reason), true);
		} catch (RuntimeException e) {
			logger.error("Cannot send login NACK to WebSocket client", e);
		}
		serverManager.onDisconnect(this, webSocketChannel);
		webSocketChannel.close();
	}

	/**
	 * a client disconnected
	 *
	 * @param webSocketChannel channel to the client
	 */
	public void onDisconnect(WebSocketChannel webSocketChannel) {
		floodMeasures.remove(webSocketChannel);
		if (channels.remove(webSocketChannel)) {
			serverManager.onDisconnect(this, webSocketChannel);
		}
	}

	/**
	 * a client sent a message
	 *
	 * @param webSocketChannel channel to the client
	 * @param message message
	 */
	@SuppressWarnings("unchecked")
	public void onMessage(WebSocketChannel webSocketChannel, String message) {
		if (message == null) {
			return;
		}
		FloodMeasure measure = floodMeasures.get(webSocketChannel);
		if (measure != null) {
			measure.addMessage(message.length());
			if (floodCheck.isFlooding(measure)) {
				logger.warn("WebSocket client at " + webSocketChannel.getAddress() + " is flooding: " + measure);
				floodCheck.onFlood(measure);
				return;
			}
		}

		logger.debug(" message: " + message);
		try {
			Object parsed = JSONValue.parse(message);
			if (!(parsed instanceof Map)) {
				logger.warn("Invalid WebSocket message from " + webSocketChannel.getAddress());
				return;
			}
			Map<String, Object> map = (Map<String, Object>) parsed;
			Message msg = MessageFactory.getServerFactory().getMessage(map);
			serverManager.onMessage(this, webSocketChannel, msg);
		} catch (IOException e) {
			logger.error("Error parsing WebSocket message", e);
		} catch (RuntimeException e) {
			logger.error("Error parsing WebSocket message", e);
		} catch (StackOverflowError e) {
			logger.warn("WebSocket message nesting too deep", e);
		}
	}

	public void finish() {
		// empty
	}

	public boolean isFinished() {
		return true;
	}

	public void send(Object internalChannel, Message msg, boolean isPerceptionRequired) {
		if (!isPerceptionRequired && msg.isSkippable()) {
			return;
		}
		StringBuilder out = new StringBuilder();
		out.append("{");
		msg.writeToJson(out);
		out.append("}");
		if (out.length() > 2) {
			((WebSocketChannel) internalChannel).sendMessage(out.toString());
		}
	}

	public void close(Object internalChannel) {
		((WebSocketChannel) internalChannel).close();
	}

}
