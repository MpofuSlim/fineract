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
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

/** How a record is turned into the text that is sealed, and how seals chain. No database, no key handling. */
public final class AuditSealRules {

    public static final String COMMAND = "COMMAND";
    public static final String ACCESS = "ACCESS";
    public static final String FIELDCHANGE = "FIELDCHANGE";
    public static final List<String> SOURCES = List.of(COMMAND, ACCESS, FIELDCHANGE);

    /**
     * The findings a person may acknowledge. Never a broken chain or head: those mean the seals themselves were
     * touched.
     */
    public static final Set<String> ACKNOWLEDGEABLE = Set.of("CHANGED", "DELETED");
    /** The fingerprint of a record that is gone. */
    public static final String DELETED_FINGERPRINT = "DELETED";

    private AuditSealRules() {}

    /**
     * The sealed text of one record: its source, then every value length-prefixed (null as -1), so no value can be
     * shifted into another and a record cannot be passed off as another source's.
     */
    public static String canonical(final String source, final List<String> values) {
        final StringBuilder out = new StringBuilder(source).append('|');
        for (final String v : values) {
            if (v == null) {
                out.append("-1:");
            } else {
                out.append(v.getBytes(StandardCharsets.UTF_8).length).append(':').append(v);
            }
            out.append('|');
        }
        return out.toString();
    }

    /**
     * What an acknowledgement's own seal covers: every field of it, so none can be changed and it cannot be moved to
     * another finding or another state of the record.
     */
    public static String acknowledgementInput(final long sealId, final String kind, final String source, final long sourceId,
            final String fingerprint, final String reason, final long byId, final String by, final LocalDateTime at, final String keyId) {
        return canonical("ACK", Arrays.asList(Long.toString(sealId), kind, source, Long.toString(sourceId), fingerprint, reason,
                Long.toString(byId), by, at == null ? null : at.toString(), keyId));
    }

    /** What the chain is fed for one seal: the previous chain value, then this record's seal. */
    public static String chainInput(final String previousChain, final String rowHmac) {
        return (previousChain == null ? "" : previousChain) + "|" + rowHmac;
    }
}
