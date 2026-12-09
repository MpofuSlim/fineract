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
package org.apache.fineract.infrastructure.hooks.delivery;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * The signature on a web hook delivery: {@code t=<unix seconds>,v1=<hex HMAC-SHA256 of "<t>.<body>">}, keyed by the
 * hook's signing secret. A receiver recomputes it over the exact bytes it received, compares in constant time, and
 * refuses a timestamp outside its tolerance, so a captured delivery cannot be replayed later.
 */
public final class HookSignature {

    public static final String HEADER = "X-Fineract-Signature";
    static final int MIN_SECRET = 32;
    static final int MAX_SECRET = 200;

    private HookSignature() {}

    public static String header(final String secret, final long unixSeconds, final byte[] body) {
        return "t=" + unixSeconds + ",v1=" + hex(secret, unixSeconds, body);
    }

    static String hex(final String secret, final long unixSeconds, final byte[] body) {
        try {
            final Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update((unixSeconds + ".").getBytes(StandardCharsets.UTF_8));
            mac.update(body);
            return HexFormat.of().formatHex(mac.doFinal());
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException("HmacSHA256 is not available", e);
        }
    }

    /** What a receiver does: true only for this secret, this body, and a timestamp within the tolerance of now. */
    public static boolean verify(final String secret, final String header, final byte[] body, final long nowUnixSeconds,
            final Duration tolerance) {
        if (header == null || secret == null) {
            return false;
        }
        Long t = null;
        String v1 = null;
        for (final String part : header.split(",")) {
            final int eq = part.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            final String key = part.substring(0, eq).trim();
            final String value = part.substring(eq + 1).trim();
            if ("t".equals(key)) {
                try {
                    t = Long.parseLong(value);
                } catch (NumberFormatException e) {
                    return false;
                }
            } else if ("v1".equals(key)) {
                v1 = value;
            }
        }
        if (t == null || v1 == null || Math.abs(nowUnixSeconds - t) > tolerance.getSeconds()) {
            return false;
        }
        return java.security.MessageDigest.isEqual(hex(secret, t, body).getBytes(StandardCharsets.US_ASCII),
                v1.getBytes(StandardCharsets.US_ASCII));
    }

    /** A secret is 32 to 200 printable ASCII characters, no spaces. */
    static boolean acceptable(final String secret) {
        if (secret == null || secret.length() < MIN_SECRET || secret.length() > MAX_SECRET) {
            return false;
        }
        return secret.chars().allMatch(c -> c > 32 && c < 127);
    }
}
