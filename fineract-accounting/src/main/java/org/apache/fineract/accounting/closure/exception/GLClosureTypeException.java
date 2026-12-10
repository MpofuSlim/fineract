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
package org.apache.fineract.accounting.closure.exception;

import java.time.LocalDate;
import org.apache.fineract.infrastructure.core.exception.AbstractPlatformDomainRuleException;

/** A closure type change or deletion the closure's type does not allow (row 31). */
public final class GLClosureTypeException extends AbstractPlatformDomainRuleException {

    private GLClosureTypeException(final String code, final String message, final Object... args) {
        super(code, message, args);
    }

    public static GLClosureTypeException invalidType(final Integer value) {
        return new GLClosureTypeException("error.msg.glclosure.type.invalid",
                "A closure type is 100 (interim), 200 (preliminary) or 300 (final), not " + value, value);
    }

    /** Only a preliminary closure changes type, and only to final. */
    public static GLClosureTypeException changeNotAllowed(final Long closureId, final String from, final String to) {
        return new GLClosureTypeException("error.msg.glclosure.type.change.not.allowed",
                "Closure " + closureId + " is " + from + " and cannot become " + to + ": only a preliminary closure is made final",
                closureId, from, to);
    }

    /** A closure a fiscal period or year made changes only through the fiscal year (row 30). */
    public static GLClosureTypeException fiscalOwned(final Long closureId, final LocalDate closingDate) {
        return new GLClosureTypeException("error.msg.glclosure.fiscal.owned", "Closure " + closureId + " up to " + closingDate
                + " was made by closing a fiscal period or year: reopen the period, or finish the year, through the fiscal year instead",
                closureId, closingDate);
    }

    public static GLClosureTypeException finalCannotBeDeleted(final Long closureId, final LocalDate closingDate) {
        return new GLClosureTypeException("error.msg.glclosure.final.cannot.be.deleted",
                "Closure " + closureId + " is final: the period up to " + closingDate + " stays closed", closureId, closingDate);
    }
}
