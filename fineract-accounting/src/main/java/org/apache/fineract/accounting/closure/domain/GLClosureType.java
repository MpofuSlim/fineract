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
package org.apache.fineract.accounting.closure.domain;

import java.util.Arrays;
import org.apache.fineract.infrastructure.core.data.EnumOptionData;

/**
 * What a GL closure closes (BR comparison row 31).
 *
 * <ul>
 * <li>INTERIM: a month or quarter end. Nothing posts on or before its date; the latest one can be deleted to reopen the
 * period. Every closure made before closure types existed is one.</li>
 * <li>PRELIMINARY: a provisional year end. Nothing posts automatically, but a user holding POSTADJUSTMENT_JOURNALENTRY
 * may still post manual adjusting entries dated in the period it closes, until a final closure covers it. The latest
 * one can be deleted like an interim closure, and it can be made final.</li>
 * <li>FINAL: the year end as audited. Nothing posts on or before its date, by anyone, and it can never be deleted or
 * changed.</li>
 * </ul>
 */
public enum GLClosureType {

    INTERIM(100, "glClosureType.interim"), //
    PRELIMINARY(200, "glClosureType.preliminary"), //
    FINAL(300, "glClosureType.final");

    private final int value;
    private final String code;

    GLClosureType(final int value, final String code) {
        this.value = value;
        this.code = code;
    }

    public int getValue() {
        return this.value;
    }

    public String getCode() {
        return this.code;
    }

    /** @return the type with this value, or null for one that doesn't exist */
    public static GLClosureType fromInt(final Integer value) {
        if (value == null) {
            return null;
        }
        return Arrays.stream(values()).filter(type -> type.value == value).findFirst().orElse(null);
    }

    public EnumOptionData toEnumOptionData() {
        return new EnumOptionData((long) this.value, this.code, name());
    }
}
