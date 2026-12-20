/***************************************************************************
 *                   (C) Copyright 2003-2026 - Marauroa                    *
 ***************************************************************************
 ***************************************************************************
 *                                                                         *
 *   This program is free software; you can redistribute it and/or modify  *
 *   it under the terms of the GNU General Public License as published by  *
 *   the Free Software Foundation; either version 2 of the License, or     *
 *   (at your option) any later version.                                   *
 *                                                                         *
 ***************************************************************************/
package marauroa.common.net;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import java.io.IOException;
import java.util.List;
import java.util.Random;

import org.junit.BeforeClass;
import org.junit.Test;

import marauroa.common.Log4J;
import marauroa.common.TimeoutConf;
import marauroa.common.game.RPAction;
import marauroa.common.net.message.Message;
import marauroa.common.net.message.MessageC2SAction;

/**
 * Test the basic serialization schema.
 *
 * @author miguel
 *
 */
public class EncoderDecoderTest {

	/**
	 * Setup for class. It initialize the logger instance
	 *
	 * @throws Exception
	 */
	@BeforeClass
	public static void initialize() throws Exception {
		Log4J.init("marauroa/server/log4j.properties");
	}

	/**
	 * Test encoding and decoding works when we use the data as a single chunk.
	 *
	 * @throws IOException
	 * @throws InvalidVersionException
	 */
	@Test
	public void testEncoderDecoderSingle() throws IOException, InvalidVersionException {
		Encoder enc = Encoder.get();

		RPAction action = new RPAction();
		action.put("one", 1);
		action.put("two", "2");

		MessageC2SAction message = new MessageC2SAction(null, action);

		byte[] result = enc.encode(message);

		Decoder dec = Decoder.get();

		List<Message> decodedMsgs = dec.decode(null, result);
		for (Message decoded : decodedMsgs) {
			byte[] reencoded = enc.encode(decoded);

			assertEquals(result.length, reencoded.length);

			/**
			 * We verify the assertion by re encoding again the message.
			 * Message.equals(Object ) is NOT implemented.
			 */
			for (int i = 0; i < result.length; i++) {
				assertEquals(result[i], reencoded[i]);
			}
		}
	}

	/**
	 * Test that encoder and decoder works when we use several chunks of data.
	 *
	 * @throws IOException
	 * @throws InvalidVersionException
	 */
	@Test
	public void testEncoderDecoderMultiple() throws IOException, InvalidVersionException {
		Encoder enc = Encoder.get();

		RPAction action = new RPAction();
		action.put("one", 1);
		action.put("two", "2");

		MessageC2SAction message = new MessageC2SAction(null, action);

		byte[] result = enc.encode(message);

		Decoder dec = Decoder.get();

		int split = new Random().nextInt(result.length - 4) + 4;
		byte[] part1 = new byte[split];
		System.arraycopy(result, 0, part1, 0, split);

		byte[] part2 = new byte[result.length - split];
		System.arraycopy(result, split, part2, 0, result.length - split);

		assertEquals(result.length, part1.length + part2.length);

		List<Message> decodedMsgs = null;
		decodedMsgs = dec.decode(null, part1);
		assertNull(decodedMsgs);
		decodedMsgs = dec.decode(null, part2);
		assertNotNull(decodedMsgs);

		for (Message decoded : decodedMsgs) {
			byte[] reencoded = enc.encode(decoded);

			assertEquals(result.length, reencoded.length);

			/**
			 * We verify the assertion by re encoding again the message.
			 * Message.equals(Object ) is NOT implemented.
			 */
			for (int i = 0; i < result.length; i++) {
				assertEquals(result[i], reencoded[i]);
			}
		}
	}

	/**
	 * Test that encoder and decoder works when we use several chunks of data.
	 *
	 * @throws IOException
	 * @throws InvalidVersionException
	 */
	@Test
	public void testEncoderDecoderMultipleMessageInARead() throws IOException, InvalidVersionException {
		Encoder enc = Encoder.get();

		RPAction action = new RPAction();
		action.put("one", 1);
		action.put("two", "2");

		MessageC2SAction message = new MessageC2SAction(null, action);

		byte[] result1 = enc.encode(message);

		action = new RPAction();
		action.put("three", 31);
		action.put("four", "4");

		message = new MessageC2SAction(null, action);

		byte[] result2 = enc.encode(message);

		byte[] result=new byte[result1.length+result2.length];
		System.arraycopy(result1, 0, result, 0, result1.length);
		System.arraycopy(result2, 0, result, result1.length, result2.length);

		Decoder dec = Decoder.get();

		List<Message> decodedMsgs = dec.decode(null, result);
		assertNotNull(decodedMsgs);

		assertEquals(2, decodedMsgs.size());
	}

	/**
	 * Test that decoder works when the header of a message is split across two reads.
	 *
	 * @throws IOException
	 * @throws InvalidVersionException
	 */
	@Test
	public void testDecoderAllowsHeaderSplitAcrossReads() throws IOException, InvalidVersionException {
		byte[] message = Encoder.get().encode(new MessageC2SAction(null, new RPAction()));
		Decoder decoder = Decoder.get();
		Object channel = new Object();

		assertNull(decoder.decode(channel, new byte[] { message[0], message[1] }));
		List<Message> decoded = decoder.decode(channel,
				java.util.Arrays.copyOfRange(message, 2, message.length));

		assertNotNull(decoded);
		assertEquals(1, decoded.size());
	}

	/**
	 * Test that decoder rejects oversized messages and clears any partial data.
	 *
	 * @throws IOException
	 * @throws InvalidVersionException
	 */
	@Test
	public void testDecoderRejectsOversizedMessageAndClearsPartialData() throws IOException,
			InvalidVersionException {
		Decoder decoder = Decoder.get();
		Object channel = new Object();
		int size = TimeoutConf.MAX_MESSAGE_SIZE + 1;
		byte[] header = new byte[] { (byte) size, (byte) (size >>> 8),
				(byte) (size >>> 16), (byte) (size >>> 24) };

		assertNull(decoder.decode(channel, new byte[] { header[0], header[1] }));
		try {
			decoder.decode(channel, new byte[] { header[2], header[3] });
		} catch (IOException e) {
			assertEquals("Message size exceeds the maximum of " + TimeoutConf.MAX_MESSAGE_SIZE
					+ " bytes.", e.getMessage());
			List<Message> decoded = decoder.decode(channel,
					Encoder.get().encode(new MessageC2SAction(null, new RPAction())));
			assertNotNull(decoded);
			assertEquals(1, decoded.size());
			return;
		}
		throw new AssertionError("Oversized message was accepted");
	}
}
