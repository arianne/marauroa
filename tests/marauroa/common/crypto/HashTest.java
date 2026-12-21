/***************************************************************************
 *                   (C) Copyright 2026 - Faiumoni e. V.                   *
 ***************************************************************************
 ***************************************************************************
 *                                                                         *
 *   This program is free software; you can redistribute it and/or modify  *
 *   it under the terms of the GNU General Public License as published by  *
 *   the Free Software Foundation; either version 2 of the License, or     *
 *   (at your option) any later version.                                   *
 *                                                                         *
 ***************************************************************************/
package marauroa.common.crypto;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Tests for constant-time comparisons in Hash.
 */
public class HashTest {


	@Test
	public void testConstantTimeStringEqualsIgnoreCase() {
		assertTrue(Hash.constantTimeEqualsIgnoreCaseNotNull("ABCDEF", "abcdef"));
		assertFalse(Hash.constantTimeEqualsIgnoreCaseNotNull("ABCDEF", "abcdeF1"));
		assertFalse(Hash.constantTimeEqualsIgnoreCaseNotNull("ABCDEF", "abcdeg"));
		assertFalse(Hash.constantTimeEqualsIgnoreCaseNotNull(null, "abc"));
		assertFalse(Hash.constantTimeEqualsIgnoreCaseNotNull("abc", null));
		assertFalse(Hash.constantTimeEqualsIgnoreCaseNotNull(null, null));
	}
}
