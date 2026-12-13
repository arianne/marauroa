package marauroa.common;

import java.security.GeneralSecurityException;
import java.util.Arrays;

import org.junit.Assert;
import org.junit.Test;

import marauroa.common.crypto.Hash;
import marauroa.common.crypto.SymmetricKey;

/***
 * Tests for symmetric key crypto
 */
public class SymmetricKeyTest {

	/**
	 * Tests symmetric key crypto
	 *
	 * @throws GeneralSecurityException in case of a security error
	 */
	@Test
	public void testSymmetricKey() throws GeneralSecurityException {
		byte[] key = Hash.random(16);
		byte[] init = Hash.random(16);

		SymmetricKey symmetricKey = new SymmetricKey(key);
		byte[] data = new byte[] {4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4};

		byte[] encrypted = symmetricKey.encrypt(init, data);
		byte[] res = symmetricKey.decrypt(init, encrypted);
		Assert.assertArrayEquals(data, res);
	}

	/**
	 * ensures authentication failure rather than accepting altered token data
	 *
	 * @throws GeneralSecurityException when authentication fails
	 */
	@Test(expected = GeneralSecurityException.class)
	public void testTamperingIsRejected() throws GeneralSecurityException {
		byte[] key = Hash.random(16);
		byte[] init = Hash.random(16);
		SymmetricKey symmetricKey = new SymmetricKey(key);
		byte[] encrypted = symmetricKey.encrypt(init, new byte[] {1, 2, 3, 4, 5});

		byte[] modifiedInit = Arrays.copyOf(init, init.length);
		modifiedInit[0] ^= 1;
		symmetricKey.decrypt(modifiedInit, encrypted);
	}
}
