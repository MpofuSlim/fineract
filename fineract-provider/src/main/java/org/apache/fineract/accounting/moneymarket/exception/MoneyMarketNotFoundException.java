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
package org.apache.fineract.accounting.moneymarket.exception;

import org.apache.fineract.infrastructure.core.exception.AbstractPlatformResourceNotFoundException;

/** A counterparty, book, deal or office that does not exist, or that lies outside the user's offices. */
public final class MoneyMarketNotFoundException extends AbstractPlatformResourceNotFoundException {

    private MoneyMarketNotFoundException(final String code, final String message, final Object... args) {
        super(code, message, args);
    }

    public static MoneyMarketNotFoundException counterparty(final Long id) {
        return new MoneyMarketNotFoundException("error.msg.mmcounterparty.id.invalid", "Counterparty " + id + " does not exist", id);
    }

    public static MoneyMarketNotFoundException book(final Long id) {
        return new MoneyMarketNotFoundException("error.msg.mmbook.id.invalid", "Money market book " + id + " does not exist", id);
    }

    public static MoneyMarketNotFoundException deal(final Long id) {
        return new MoneyMarketNotFoundException("error.msg.mmdeal.id.invalid", "Money market deal " + id + " does not exist", id);
    }

    public static MoneyMarketNotFoundException office(final Long id) {
        return new MoneyMarketNotFoundException("error.msg.office.id.invalid", "Office with identifier " + id + " does not exist", id);
    }
}
