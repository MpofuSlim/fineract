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
package org.apache.fineract.accounting.budget.exception;

import org.apache.fineract.infrastructure.core.exception.AbstractPlatformResourceNotFoundException;

/** A budget, or the fiscal year a budget names, that does not exist (row 41). */
public final class BudgetNotFoundException extends AbstractPlatformResourceNotFoundException {

    private BudgetNotFoundException(final String code, final String message, final Object... args) {
        super(code, message, args);
    }

    public static BudgetNotFoundException budget(final Long id) {
        return new BudgetNotFoundException("error.msg.budget.id.invalid", "Budget " + id + " does not exist", id);
    }

    public static BudgetNotFoundException fiscalYear(final Long id) {
        return new BudgetNotFoundException("error.msg.fiscalyear.id.invalid", "Fiscal year " + id + " does not exist", id);
    }
}
