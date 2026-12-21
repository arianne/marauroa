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

import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.Map;

import jakarta.websocket.CloseReason;
import jakarta.websocket.CloseReason.CloseCodes;
import jakarta.websocket.EndpointConfig;
import jakarta.websocket.OnClose;
import jakarta.websocket.OnError;
import jakarta.websocket.OnMessage;
import jakarta.websocket.OnOpen;
import jakarta.websocket.RemoteEndpoint.Basic;
import jakarta.websocket.Session;
import jakarta.websocket.server.ServerEndpoint;
import marauroa.common.Configuration;
import marauroa.common.Log4J;
import marauroa.common.Logger;
import marauroa.common.TimeoutConf;
import marauroa.server.game.rp.DebugInterface;

/**
 * a websocket connection to a client
 *
 * @author hendrik
 */
@ServerEndpoint(value = "/wsinternal")
public class WebSocketChannel {
	private static Logger logger = Log4J.getLogger(WebSocketChannel.class);

	private static WebSocketConnectionManager webSocketServerManager = WebSocketConnectionManager.get();
	private Session socketSession;

	private String username;
	private String useragent;
	private InetSocketAddress address;

	@OnOpen
	public void onOpen(Session session, EndpointConfig config) {
		this.socketSession = session;
		session.setMaxTextMessageBufferSize(TimeoutConf.MAX_MESSAGE_SIZE);

		try {
			Map<String, List<String>> params = session.getRequestParameterMap();
			if (!WebSocketRequestWrapper.SECRET.equals(getFirstParameter(params, "secret"))) {
				logger.warn("Direct request to /wsinternal");
				close();
				return;
			}

			String addressString = getFirstParameter(params, "address");
			if (addressString == null) {
				logger.warn("WebSocket request without address");
				close();
				return;
			}
			address = new InetSocketAddress(addressString, 0);
			if (address.isUnresolved() || (address.getAddress() == null)) {
				logger.warn("WebSocket request with invalid address: " + addressString);
				close();
				return;
			}
			useragent = getFirstParameter(params, "useragent");
			String origin = getFirstParameter(params, "origin");
			try {
				if (!validateOrigin(origin)) {
					logger.warn("Origin " + origin + " from client " + address + " is not trusted. Define http_origin in server.ini");
					close();
					return;
				}
			} catch (IOException e) {
				logger.error(e, e);
				close();
				return;
			}
			username = getFirstParameter(params, "marauroa_authenticated_username");
			if (username == null) {
				logger.debug("No username in request by " + address);
			}
			if (!webSocketServerManager.onConnect(this)) {
				return;
			}
			logger.debug("Socket Connected: " + session);
		} catch (RuntimeException e) {
			logger.warn("Invalid WebSocket request", e);
			close();
		}
		username = params.get("marauroa_authenticated_usernam").get(0);
		if (username == null) {
			logger.debug("No username in request by" + address);
		}
	}

	private String getFirstParameter(Map<String, List<String>> params, String name) {
		List<String> values = params.get(name);
		if ((values == null) || values.isEmpty()) {
			return null;
		}
		return values.get(0);
	}

<<<<<<< HEAD
	private boolean validateOrigin(String origin, String expectedOrigin) {
=======

	/**
	 * Checks if the origin is valid. If the http_origin parameter is not set in the configuration, it will default to local
	 * @param origin
	 *
	 * @return true, if the origin is valid, false otherwise
	 * @throws IOException in case the configuration cannot be read
	 */
	private boolean validateOrigin(String origin) throws IOException {
		String originToCheck = origin;
		Configuration conf = Configuration.getConfiguration();
		String expectedOrigin = conf.get("http_origin");
		if (expectedOrigin == null) {
			expectedOrigin = "http://localhost,https://localhost,http://127.0.0.1,https://127.0.0.1,http://[::1],https://[::1],http://::1,https://::1";
			String port = conf.get("http_port");
			if (origin.endsWith(":" + port)) {
				originToCheck = origin.substring(0, origin.lastIndexOf(":"));
			}
		}

>>>>>>> bcea38f8 (default origin includes ports)
		String[] expectedOrigins = expectedOrigin.split(",");
		for (String exp : expectedOrigins) {
			if (exp.equals(originToCheck)) {
				return true;
			}
		}
		return false;
	}


	@OnMessage
	public void onWebSocketText(String message) {
		String msg = DebugInterface.get().onMessage(useragent, message);
		webSocketServerManager.onMessage(this, msg);
	}

	@OnClose
	public void onClose(Session session, CloseReason closeReason) {
		webSocketServerManager.onDisconnect(this);
		logger.debug("WebSocket Closed");
	}


	@OnError
	public void onError(Session session, Throwable cause) {
		if (cause instanceof SocketTimeoutException || cause instanceof EOFException) {
			onClose(session, new CloseReason(CloseCodes.UNEXPECTED_CONDITION, "Timeout"));
			return;
		}
		logger.error(cause, cause);
	}

	/**
	 * gets the ip-address and port
	 *
	 * @return address
	 */
	public InetSocketAddress getAddress() {
		return address;
	}

	/**
	 * gets the username
	 *
	 * @return username
	 */
	public String getUsername() {
		return username;
	}

	/**
	 * sends a message to the client
	 *
	 * @param json json string to send
	 */
	public synchronized void sendMessage(String json) {
		try {
			Basic remote = socketSession.getBasicRemote();
			if (remote != null) {
				remote.sendText(json);
			}
		} catch (IOException e) {
			logger.error(e, e);
		} catch (IllegalStateException e) {
			logger.warn(e);
		}
	}

	/**
	 * closes the websocket channel
	 */
	public void close() {
		try {
			socketSession.close();
		} catch (IOException e) {
			logger.error(e, e);
		}
	}

}
