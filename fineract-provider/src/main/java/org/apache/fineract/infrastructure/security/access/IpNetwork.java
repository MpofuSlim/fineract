/**
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership. The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.fineract.infrastructure.security.access;

import com.google.common.net.InetAddresses;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;

/**
 * An IP address or a CIDR range of them, IPv4 or IPv6. Parsed as a literal only: a host name is refused, never looked
 * up. An IPv4 address written as IPv6 (::ffff:a.b.c.d) is read as the IPv4 address it is.
 */
public record IpNetwork(byte[] network, int prefix, String text) {

    /** The range a text names: an address (a single-address range) or address/prefix. */
    public static IpNetwork parse(final String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("An address or a range is required");
        }
        final String trimmed = value.trim();
        final int slash = trimmed.indexOf('/');
        final InetAddress address = literal(slash < 0 ? trimmed : trimmed.substring(0, slash));
        if (address == null) {
            throw new IllegalArgumentException("Not an IP address: " + trimmed);
        }
        final byte[] bytes = address.getAddress();
        final int bits = bytes.length * 8;
        int prefix = bits;
        if (slash >= 0) {
            try {
                prefix = Integer.parseInt(trimmed.substring(slash + 1));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Not a prefix length: " + trimmed, e);
            }
            if (prefix < 0 || prefix > bits) {
                throw new IllegalArgumentException("Prefix length out of range: " + trimmed);
            }
        }
        final byte[] network = mask(bytes, prefix);
        return new IpNetwork(network, prefix, InetAddresses.toAddrString(toAddress(network)) + "/" + prefix);
    }

    /** The address a text holds, or null when it holds none. Never a DNS lookup. */
    public static InetAddress literal(final String value) {
        if (value == null) {
            return null;
        }
        String text = value.trim();
        if (text.startsWith("[") && text.endsWith("]")) {
            text = text.substring(1, text.length() - 1);
        }
        final int zone = text.indexOf('%');
        if (zone >= 0) {
            text = text.substring(0, zone);
        }
        if (text.isEmpty() || !InetAddresses.isInetAddress(text)) {
            return null;
        }
        // an IPv4-mapped IPv6 literal comes back as the IPv4 address (InetAddress.getByAddress does that)
        return InetAddresses.forString(text);
    }

    /** The canonical text of an address: what is stored and compared. */
    public static String canonical(final InetAddress address) {
        return InetAddresses.toAddrString(address);
    }

    public boolean contains(final InetAddress address) {
        if (address == null) {
            return false;
        }
        final byte[] bytes = address.getAddress();
        if (bytes.length != this.network.length) {
            return false;
        }
        final byte[] masked = mask(bytes, this.prefix);
        for (int i = 0; i < masked.length; i++) {
            if (masked[i] != this.network[i]) {
                return false;
            }
        }
        return true;
    }

    public boolean isIpv4() {
        return this.network.length == 4;
    }

    /** How many addresses the range holds, capped: a /0 is the whole internet. */
    public boolean wholeInternet() {
        return this.prefix == 0;
    }

    private static byte[] mask(final byte[] bytes, final int prefix) {
        final byte[] out = bytes.clone();
        for (int i = 0; i < out.length; i++) {
            final int keep = Math.max(0, Math.min(8, prefix - i * 8));
            final int mask = keep == 0 ? 0 : (0xFF << (8 - keep)) & 0xFF;
            out[i] = (byte) (out[i] & mask);
        }
        return out;
    }

    private static InetAddress toAddress(final byte[] bytes) {
        try {
            return bytes.length == 4 ? Inet4Address.getByAddress(bytes) : Inet6Address.getByAddress(bytes);
        } catch (java.net.UnknownHostException e) {
            throw new IllegalArgumentException(e);
        }
    }

    @Override
    public boolean equals(final Object other) {
        return other instanceof IpNetwork that && this.text.equals(that.text);
    }

    @Override
    public int hashCode() {
        return this.text.hashCode();
    }

    @Override
    public String toString() {
        return this.text;
    }
}
