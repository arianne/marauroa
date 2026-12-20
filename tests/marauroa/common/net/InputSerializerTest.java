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
package marauroa.common.net;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayInputStream;
import java.io.IOException;

import org.junit.Test;

import marauroa.common.TimeoutConf;

/**
 * Tests for InputSerializer.
 */
public class InputSerializerTest {

	private static class NestedObject implements Serializable {
		private final int remaining;

		NestedObject(int remaining) {
			this.remaining = remaining;
		}

		public void writeObject(OutputSerializer out) throws IOException {
			// not needed for read tests
		}

		public void readObject(InputSerializer in) throws IOException {
			if (remaining > 0) {
				in.readObject(new NestedObject(remaining - 1));
			}
		}
	}

	static class BranchingObject implements Serializable {
		public void writeObject(OutputSerializer out) throws IOException {
			// not needed for read tests
		}

		public void readObject(InputSerializer in) throws IOException {
			in.readObject(new NestedObject(TimeoutConf.MAX_NESTING_DEPTH - 2));
			in.readObject(new NestedObject(TimeoutConf.MAX_NESTING_DEPTH - 2));
		}
	}

	@Test
	public void testMaximumNestingDepthIsAccepted() throws IOException {
		InputSerializer in = new InputSerializer(new ByteArrayInputStream(new byte[0]));
		in.readObject(new NestedObject(TimeoutConf.MAX_NESTING_DEPTH - 1));
	}

	@Test
	public void testExcessiveNestingDepthIsRejected() {
		InputSerializer in = new InputSerializer(new ByteArrayInputStream(new byte[0]));
		try {
			in.readObject(new NestedObject(TimeoutConf.MAX_NESTING_DEPTH));
			fail("Expected an IOException for excessive nesting depth");
		} catch (IOException e) {
			assertTrue(e.getMessage().contains("nesting depth"));
		}
	}

	@Test
	public void testNestingDepthIsRestoredAfterNestedObject() throws IOException {
		InputSerializer in = new InputSerializer(new ByteArrayInputStream(new byte[0]));
		in.readObject(new BranchingObject());
	}
}
