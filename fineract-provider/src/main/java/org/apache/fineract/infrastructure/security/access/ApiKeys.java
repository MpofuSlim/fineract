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

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.regex.Pattern;

/**
 * API keys: "fk_" and 43 characters of base64url carrying 256 random bits. Only the SHA-256 of a key is stored (a bare
 * hash is right for a secret of that entropy); its first 11 characters are kept to name it on screens and in logs.
 */
public final class ApiKeys {

    public static final String HEADER = "Fineract-Api-Key";
    static final String MARK = "fk_";
    static final int PREFIX_LENGTH = 11;
    private static final Pattern FORMAT = Pattern.compile("^fk_[A-Za-z0-9_-]{43}$");
    private static final Pattern HASH = Pattern.compile("^[0-9a-f]{64}$");
    private static final Pattern PREFIX = Pattern.compile("^fk_[A-Za-z0-9_-]{8}$");
    private static final SecureRandom RANDOM = new SecureRandom();

    private ApiKeys() {}

    public static String generate() {
        final byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return MARK + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static boolean wellFormed(final String key) {
        return key != null && FORMAT.matcher(key).matches();
    }

    public static String hash(final String key) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The part of a key that names it: never enough to use it. Anything malformed names nothing. */
    public static String prefixOf(final String key) {
        return wellFormed(key) ? key.substring(0, PREFIX_LENGTH) : "?";
    }

    static boolean isHash(final String value) {
        return value != null && HASH.matcher(value).matches();
    }

    static boolean isPrefix(final String value) {
        return value != null && PREFIX.matcher(value).matches();
    }
}
