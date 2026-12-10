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
package org.apache.fineract.accounting.fiscal.exception;

import java.time.LocalDate;
import org.apache.fineract.infrastructure.core.exception.AbstractPlatformResourceNotFoundException;

/** A fiscal year or period that does not exist (row 30). */
public final class FiscalNotFoundException extends AbstractPlatformResourceNotFoundException {

    private FiscalNotFoundException(final String code, final String message, final Object... args) {
        super(code, message, args);
    }

    public static FiscalNotFoundException year(final Long id) {
        return new FiscalNotFoundException("error.msg.fiscalyear.id.invalid", "Fiscal year " + id + " does not exist", id);
    }

    public static FiscalNotFoundException period(final Long yearId, final Long number) {
        return new FiscalNotFoundException("error.msg.fiscalperiod.id.invalid", "Fiscal year " + yearId + " has no period " + number,
                yearId, number);
    }

    public static FiscalNotFoundException periodAt(final LocalDate date) {
        return new FiscalNotFoundException("error.msg.fiscalperiod.date.invalid", "No fiscal period contains " + date, date);
    }
}
