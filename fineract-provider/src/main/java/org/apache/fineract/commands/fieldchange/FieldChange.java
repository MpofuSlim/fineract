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

/**
 * One field of one record, as a command changed it.
 *
 * @param entityName
 *            the kind of record, e.g. Client
 * @param entityId
 *            its id
 * @param fieldName
 *            the field, e.g. displayName, or summary.accountBalance for a field of an embedded part
 * @param oldValue
 *            the value before the command, null when there was none
 * @param newValue
 *            the value after it, null when there is none
 */
public record FieldChange(String entityName, String entityId, String fieldName, String oldValue, String newValue) {
}
