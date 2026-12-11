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
import java.util.List;

/** How a record is turned into the text that is sealed, and how seals chain. No database, no key handling. */
public final class AuditSealRules {

    public static final String COMMAND = "COMMAND";
    public static final String ACCESS = "ACCESS";
    public static final String FIELDCHANGE = "FIELDCHANGE";
    public static final List<String> SOURCES = List.of(COMMAND, ACCESS, FIELDCHANGE);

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

    /** What the chain is fed for one seal: the previous chain value, then this record's seal. */
    public static String chainInput(final String previousChain, final String rowHmac) {
        return (previousChain == null ? "" : previousChain) + "|" + rowHmac;
    }
}
