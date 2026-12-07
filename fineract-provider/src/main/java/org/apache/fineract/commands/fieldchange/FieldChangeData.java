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
package org.apache.fineract.commands.fieldchange;

import java.io.Serializable;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * One field a command changed, with its value before and after.
 */
@Getter
@RequiredArgsConstructor
public class FieldChangeData implements Serializable {

    private final Long id;
    /** The kind of record, e.g. Client. */
    private final String entityName;
    private final String entityId;
    /** The field, e.g. displayName; part.field for a field of an embedded part. */
    private final String fieldName;
    /** Null when the field had no value. "(hidden)" for a secret. */
    private final String oldValue;
    /** Null when the field has no value now. "(hidden)" for a secret. */
    private final String newValue;
}
