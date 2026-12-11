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
package org.apache.fineract.infrastructure.security.seal;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * The secret that seals the audit records (FINERACT_AUDIT_SEAL_SECRET, at least 32 characters). Without it nothing is
 * sealed and the status says so. Whoever holds it can forge seals, so it lives only in the cell's environment, never in
 * the database it protects.
 *
 * <p>
 * After a rotation the old secrets go in FINERACT_AUDIT_SEAL_PREVIOUS_SECRETS (comma separated), so the seals they made
 * are still checked in full. A seal naming a key that is neither current nor listed there is reported, never skipped:
 * the key id is a column like any other, and skipping would let anyone who can write the database hide a change by
 * relabelling its seal.
 */
@Slf4j
@Component
public class AuditSealKey {

    public static final String PROPERTY = "innbucks.audit-seal.secret";
    public static final String PREVIOUS_PROPERTY = "innbucks.audit-seal.previous-secrets";
    static final int MIN_LENGTH = 32;

    private final String keyId;
    /** Every key this instance can check with, by key id; the current one first. */
    private final Map<String, byte[]> keys;

    @Autowired
    public AuditSealKey(final Environment environment) {
        this(environment.getProperty(PROPERTY, ""), environment.getProperty(PREVIOUS_PROPERTY, ""));
    }

    public AuditSealKey(final String value) {
        this(value, "");
    }

    public AuditSealKey(final String value, final String previous) {
        final String s = value == null ? "" : value.trim();
        final Map<String, byte[]> known = new LinkedHashMap<>();
        if (s.length() < MIN_LENGTH) {
            this.keyId = null;
            if (s.isEmpty()) {
                log.warn("Audit sealing is OFF: FINERACT_AUDIT_SEAL_SECRET is not set. Audit records are not sealed.");
            } else {
                log.error("Audit sealing is OFF: FINERACT_AUDIT_SEAL_SECRET is shorter than {} characters.", MIN_LENGTH);
            }
        } else {
            final byte[] secret = s.getBytes(StandardCharsets.UTF_8);
            this.keyId = idOf(secret);
            known.put(this.keyId, secret);
        }
        if (previous != null) {
            for (final String p : previous.split(",")) {
                final String t = p.trim();
                if (t.isEmpty()) {
                    continue;
                }
                if (t.length() < MIN_LENGTH) {
                    log.error("A previous audit seal secret is shorter than {} characters and is ignored.", MIN_LENGTH);
                    continue;
                }
                final byte[] secret = t.getBytes(StandardCharsets.UTF_8);
                known.putIfAbsent(idOf(secret), secret);
            }
        }
        this.keys = Collections.unmodifiableMap(known);
        if (this.keyId != null) {
            log.info("Audit sealing is on, key {}; {} previous key(s) known", this.keyId, this.keys.size() - 1);
        }
    }

    public boolean configured() {
        return this.keyId != null;
    }

    /** The first 8 hex characters of the secret's SHA-256: names the key on each seal without revealing it. */
    public String keyId() {
        return this.keyId;
    }

    /** Whether a seal made under this key id can be checked here (the current key or a listed previous one). */
    public boolean knows(final String id) {
        return id != null && this.keys.containsKey(id);
    }

    /** HMAC-SHA256 under the current key. */
    public String hmac(final String data) {
        if (this.keyId == null) {
            throw new IllegalStateException("Audit sealing is not configured");
        }
        return hmac(this.keyId, data);
    }

    /** HMAC-SHA256 under the key a seal names; that key must be {@link #knows known}. */
    public String hmac(final String id, final String data) {
        final byte[] secret = id == null ? null : this.keys.get(id);
        if (secret == null) {
            throw new IllegalStateException("Unknown audit seal key " + id);
        }
        try {
            final Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 is not available", e);
        }
    }

    private static String idOf(final byte[] secret) {
        return sha256(secret).substring(0, 8);
    }

    static String sha256(final byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
