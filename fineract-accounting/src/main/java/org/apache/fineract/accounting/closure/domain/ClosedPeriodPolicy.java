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

/**
 * Whether a manual journal entry may be posted on a date some GL closure has already closed (row 31). Only an adjusting
 * entry by a user allowed to post one, into a period a preliminary closure closed and no final closure has closed
 * since.
 */
public final class ClosedPeriodPolicy {

    private ClosedPeriodPolicy() {}

    /**
     * @param covering
     *            the closure that closed the date: the earliest one on or after it, in the entry's office
     * @param finalOnOrAfter
     *            whether a final closure on or after the date exists in that office
     * @param mayPostAdjustments
     *            whether the user holds POSTADJUSTMENT_JOURNALENTRY (or every permission)
     */
    public static boolean allowsAdjustment(final GLClosureType covering, final boolean finalOnOrAfter, final boolean mayPostAdjustments) {
        return covering == GLClosureType.PRELIMINARY && !finalOnOrAfter && mayPostAdjustments;
    }
}
