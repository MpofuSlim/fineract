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
import java.util.HexFormat;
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
 */
@Slf4j
@Component
public class AuditSealKey {

    public static final String PROPERTY = "innbucks.audit-seal.secret";
    static final int MIN_LENGTH = 32;

    private final byte[] secret;
    private final String keyId;

    @Autowired
    public AuditSealKey(final Environment environment) {
        this(environment.getProperty(PROPERTY, ""));
    }

    public AuditSealKey(final String value) {
        final String s = value == null ? "" : value.trim();
        if (s.length() < MIN_LENGTH) {
            this.secret = null;
            this.keyId = null;
            if (s.isEmpty()) {
                log.warn("Audit sealing is OFF: FINERACT_AUDIT_SEAL_SECRET is not set. Audit records are not sealed.");
            } else {
                log.error("Audit sealing is OFF: FINERACT_AUDIT_SEAL_SECRET is shorter than {} characters.", MIN_LENGTH);
            }
            return;
        }
        this.secret = s.getBytes(StandardCharsets.UTF_8);
        this.keyId = sha256(this.secret).substring(0, 8);
        log.info("Audit sealing is on, key {}", this.keyId);
    }

    public boolean configured() {
        return this.secret != null;
    }

    /** The first 8 hex characters of the secret's SHA-256: names the key on each seal without revealing it. */
    public String keyId() {
        return this.keyId;
    }

    public String hmac(final String data) {
        if (this.secret == null) {
            throw new IllegalStateException("Audit sealing is not configured");
        }
        try {
            final Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(this.secret, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 is not available", e);
        }
    }

    static String sha256(final byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
