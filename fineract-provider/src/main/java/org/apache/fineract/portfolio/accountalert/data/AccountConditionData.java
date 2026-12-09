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
package org.apache.fineract.portfolio.accountalert.data;

/**
 * A special condition the system knows about without anyone writing an alert: an account blocked, dormant or not
 * active, funds on hold, an overdrawn balance, a client not active, a loan overdue or non-performing. Read live each
 * time; nothing is stored and nothing needs acknowledging.
 */
public record AccountConditionData(String code, String severity, String message, Long clientId, Long savingsAccountId, Long loanId) {

    public static AccountConditionData savings(final String code, final String severity, final String message, final Long savingsId) {
        return new AccountConditionData(code, severity, message, null, savingsId, null);
    }

    public static AccountConditionData client(final String code, final String message, final Long clientId) {
        return new AccountConditionData(code, AccountAlertData.WARNING, message, clientId, null, null);
    }

    public static AccountConditionData loan(final String code, final String message, final Long loanId) {
        return new AccountConditionData(code, AccountAlertData.WARNING, message, null, null, loanId);
    }
}
