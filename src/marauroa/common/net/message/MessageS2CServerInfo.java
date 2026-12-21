/***************************************************************************
 *                   (C) Copyright 2003-2010 - Marauroa                    *
 ***************************************************************************
 ***************************************************************************
 *                                                                         *
 *   This program is free software; you can redistribute it and/or modify  *
 *   it under the terms of the GNU General Public License as published by  *
 *   the Free Software Foundation; either version 2 of the License, or     *
 *   (at your option) any later version.                                   *
 *                                                                         *
 ***************************************************************************/
package marauroa.common.net.message;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;
import java.util.zip.DeflaterOutputStream;

import marauroa.common.TimeoutConf;
import marauroa.common.Utility;
import marauroa.common.game.RPClass;
import marauroa.common.net.Channel;
import marauroa.common.net.InputSerializer;
import marauroa.common.net.OutputSerializer;

/**
 * The ServerInfo message is sent from server to client to inform client about
 * any relevant info the server has to transmit. They are in the form of
 * <attribute>=<value>
 *
 * This message also sent to client the list of RPClass that are contained at
 * server at the time the message was sent.
 * It is because of that, that RPClass definition must be load previously to game start.
 */
public class MessageS2CServerInfo extends Message {

	/**
	 * An array of the server string that want to be sent to client.
	 */
	private String[] contents;

	/** Constructor for allowing creation of an empty message */
	public MessageS2CServerInfo() {
		super(MessageType.S2C_SERVERINFO, null);
	}

	/**
	 * Constructor with a TCP/IP source/destination of the message and the
	 * content.
	 *
	 * @param source
	 *            The TCP/IP address associated to this message
	 * @param contents
	 *            the list of strings to describe the server.
	 */
	public MessageS2CServerInfo(Channel source, String[] contents) {
		super(MessageType.S2C_SERVERINFO, source);
		this.contents = Utility.copy(contents);
	}

	/**
	 * This method returns the list of string that describe the server
	 *
	 * @return the list of strings to describe the server
	 */
	public String[] getContents() {
		return Utility.copy(contents);

	}

	/**
	 * This method returns a String that represent the object
	 *
	 * @return a string representing the object.
	 */
	@Override
	public String toString() {
		StringBuilder text = new StringBuilder(" ");

		for (int i = 0; i < contents.length; ++i) {
			text.append("[" + contents[i] + "],");
		}
		return "Message (S2C Server Info) from (" + getAddress() + ") CONTENTS: ("
		        + text.substring(0, text.length() - 1) + ")";
	}

	@Override
	public void writeObject(OutputSerializer out) throws IOException {
		super.writeObject(out);

		ByteArrayOutputStream array = new ByteArrayOutputStream();
		DeflaterOutputStream out_stream = new DeflaterOutputStream(array);
		OutputSerializer serializer = new OutputSerializer(out_stream);
		serializer.setProtocolVersion(out.getProtocolVersion());

		serializer.write(contents);
		int size = RPClass.size();

		// sort out the default rp class if it is there
		for (Iterator<RPClass> it = RPClass.iterator(); it.hasNext();) {
			RPClass rp_class = it.next();
			if ("".equals(rp_class.getName())) {
				size--;
				break;
			}
		}

		serializer.write(size);
		for (Iterator<RPClass> it = RPClass.iterator(); it.hasNext();) {
			RPClass rp_class = it.next();
			if (!"".equals(rp_class.getName())) // sort out default class if it
			// is there
			{
				serializer.write(rp_class);
			}
		}

		out_stream.close();

		out.write(array.toByteArray());
	}

	@Override
	public void readObject(InputSerializer in) throws IOException {
		super.readObject(in);

		ByteArrayInputStream array = new ByteArrayInputStream(in.readByteArray());
		java.util.zip.InflaterInputStream szlib = new java.util.zip.InflaterInputStream(array,
		        new java.util.zip.Inflater());
		InputSerializer serializer = new InputSerializer(szlib);
		serializer.setProtocolVersion(protocolVersion);

		contents = serializer.readStringArray();

		int size = serializer.readInt();
		if (size < 0 || size > TimeoutConf.MAX_ARRAY_ELEMENTS) {
			throw new IOException("Illegal request of an list of " + String.valueOf(size) + " size");
		}
		for (int i = 0; i < size; ++i) {
			serializer.readObject(new RPClass());
		}

		if (type != MessageType.S2C_SERVERINFO) {
			throw new IOException();
		}
	}

	@Override
	public void writeToJson(StringBuilder out) {
		super.writeToJson(out);
		out.append(",\"contents\":[");
		boolean first = true;
		for (String line : contents) {
			if (first) {
				first = false;
			} else {
				out.append(",");
			}
			OutputSerializer.writeJson(out, line);
		}
		out.append("]");
	}

}
