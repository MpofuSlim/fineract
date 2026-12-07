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
package org.apache.fineract.portfolio.account.checkdigit;

import org.apache.fineract.infrastructure.core.exception.AbstractPlatformDomainRuleException;

/**
 * The check digit setting is on, and the account number format already fills the account number column. The format has
 * to be shortened by one character (the custom account number length, or the prefix) before another account can be
 * opened.
 */
public class AccountNumberCheckDigitDoesNotFitException extends AbstractPlatformDomainRuleException {

    public AccountNumberCheckDigitDoesNotFitException(final int length, final int maxLength) {
        super("error.msg.account.number.check.digit.does.not.fit",
                "The account number format is " + length + " characters long and leaves no room for a check digit (the limit is "
                        + maxLength + "). Shorten the account number length or its prefix by one character.",
                length, maxLength);
    }
}
