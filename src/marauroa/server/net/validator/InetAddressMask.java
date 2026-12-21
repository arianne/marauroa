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
package marauroa.server.net.validator;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;

import marauroa.common.Utility;

/**
 * This class is a mask that determines if an IPv4 or IPv6 address matches
 * with the mask.
 */
public class InetAddressMask {

	private byte address[];

	private byte mask[];

	/**
	 * creates a new InetAddressMask object.
	 *
	 * @param address IPv4 or IPv6 address
	 * @param mask IPv4 or IPv6 network mask
	 */
	public InetAddressMask(String address, String mask) {
		this(string2bytes(address), string2bytes(mask));
	}

	/**
	 * creates a new InetAddressMask object.
	 *
	 * @param address address bytes (4 bytes for IPv4, 16 bytes for IPv6)
	 * @param mask network mask bytes matching the address type
	 */
	public InetAddressMask(byte address[], byte mask[]) {
		if (address == null || mask == null) {
			throw new IllegalArgumentException("Address and mask must not be null");
		}
		if (address.length != mask.length || (address.length != 4 && address.length != 16)) {
			throw new IllegalArgumentException("Address and mask must both be IPv4 (4 bytes) or IPv6 (16 bytes)");
		}
		this.address = Utility.copy(address);
		this.mask = Utility.copy(mask);
		for (int i = 0; i < this.address.length; i++) {
			this.address[i] = (byte) (this.address[i] & this.mask[i]);
		}
	}

	/**
	 * checks whether the provided InetAddress object is within the range
	 * specified in this object.
	 *
	 * @param anotherAddress address to check
	 * @return true if it is within this range, false otherwise
	 */
	public boolean matches(InetAddress anotherAddress) {
		if (anotherAddress == null) {
			return false;
		}
		byte[] candidate = anotherAddress.getAddress();
		if (candidate.length != mask.length) {
			return false;
		}
		for (int i = 0; i < candidate.length; i++) {
			if ((byte) (candidate[i] & mask[i]) != address[i]) {
				return false;
			}
		}
		return true;
	}

	@Override
	public int hashCode() {
		final int PRIME = 31;
		int result = 1;
		result = PRIME * result + Arrays.hashCode(address);
		result = PRIME * result + Arrays.hashCode(mask);
		return result;
	}

	@Override
	public boolean equals(Object object) {
		if (object instanceof InetAddressMask) {
			InetAddressMask other = (InetAddressMask) object;
			return Arrays.equals(address, other.address) && Arrays.equals(mask, other.mask);
		}
		return false;
	}

	@Override
	public String toString() {
		try {
			return (InetAddress.getByAddress(address).getHostAddress() + "/" + InetAddress
			        .getByAddress(mask).getHostAddress());
		} catch (UnknownHostException e) {
			return ("");
		}
	}

	/**
	 * converts an IPv4 or IPv6 literal into its byte array representation.
	 *
	 * @param ipAddress IPv4 or IPv6 address literal
	 * @return 4 bytes for IPv4 or 16 bytes for IPv6
	 */
	public static byte[] string2bytes(String ipAddress) {
		if (ipAddress == null) {
			throw new IllegalArgumentException("IP address must not be null");
		}
		String value = ipAddress.trim();
		if (value.startsWith("[") && value.endsWith("]") && value.length() > 2) {
			value = value.substring(1, value.length() - 1);
		}
		if (value.indexOf(':') >= 0) {
			for (int i = 0; i < value.length(); i++) {
				char c = value.charAt(i);
				boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
				if (!hex && c != ':' && c != '.') {
					throw new IllegalArgumentException("Invalid IPv6 address: " + ipAddress);
				}
			}
			try {
				return InetAddress.getByName(value).getAddress();
			} catch (UnknownHostException e) {
				throw new IllegalArgumentException("Invalid IPv6 address: " + ipAddress, e);
			}
		}
		return parseIPv4Address(value);
	}

	private static byte[] parseIPv4Address(String value) {
		String[] parts = value.split("\\.", -1);
		if (parts.length != 4) {
			throw new IllegalArgumentException("Invalid IPv4 address: " + value);
		}
		byte[] result = new byte[4];
		for (int i = 0; i < parts.length; i++) {
			String part = parts[i];
			if (part.length() == 0 || part.length() > 3) {
				throw new IllegalArgumentException("Invalid IPv4 address: " + value);
			}
			int octet = 0;
			for (int j = 0; j < part.length(); j++) {
				char c = part.charAt(j);
				if (c < '0' || c > '9') {
					throw new IllegalArgumentException("Invalid IPv4 address: " + value);
				}
				octet = octet * 10 + (c - '0');
			}
			if (octet > 255) {
				throw new IllegalArgumentException("Invalid IPv4 address: " + value);
			}
			result[i] = (byte) octet;
		}
		return result;
	}
}
