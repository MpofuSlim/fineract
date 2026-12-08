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
package org.apache.fineract.portfolio.creditappraisal.domain;

/**
 * The heads a client's financial statement is captured under (BR comparison row 233): the lines of a balance sheet, an
 * income statement and a cash flow statement, at the level a credit appraisal reads them. Fixed in code, so every ratio
 * knows where its figures come from.
 */
public enum StatementHead {

    CASH(Statement.BALANCE_SHEET, Group.CURRENT_ASSETS, "Cash and bank balances", false), //
    RECEIVABLES(Statement.BALANCE_SHEET, Group.CURRENT_ASSETS, "Trade and other receivables", false), //
    INVENTORY(Statement.BALANCE_SHEET, Group.CURRENT_ASSETS, "Inventory", false), //
    OTHER_CURRENT_ASSETS(Statement.BALANCE_SHEET, Group.CURRENT_ASSETS, "Other current assets", false), //
    FIXED_ASSETS(Statement.BALANCE_SHEET, Group.NON_CURRENT_ASSETS, "Property, plant and equipment, net", false), //
    OTHER_NON_CURRENT_ASSETS(Statement.BALANCE_SHEET, Group.NON_CURRENT_ASSETS, "Other non-current assets", false), //
    PAYABLES(Statement.BALANCE_SHEET, Group.CURRENT_LIABILITIES, "Trade and other payables", false), //
    SHORT_TERM_DEBT(Statement.BALANCE_SHEET, Group.CURRENT_LIABILITIES,
            "Short-term borrowings, overdrafts and the current part of long-term debt", false), //
    OTHER_CURRENT_LIABILITIES(Statement.BALANCE_SHEET, Group.CURRENT_LIABILITIES, "Other current liabilities", false), //
    LONG_TERM_DEBT(Statement.BALANCE_SHEET, Group.NON_CURRENT_LIABILITIES, "Long-term borrowings", false), //
    OTHER_NON_CURRENT_LIABILITIES(Statement.BALANCE_SHEET, Group.NON_CURRENT_LIABILITIES, "Other non-current liabilities", false), //
    EQUITY(Statement.BALANCE_SHEET, Group.EQUITY, "Total equity", true), //
    REVENUE(Statement.INCOME_STATEMENT, Group.INCOME, "Revenue", false), //
    COST_OF_SALES(Statement.INCOME_STATEMENT, Group.INCOME, "Cost of sales", false), //
    OPERATING_EXPENSES(Statement.INCOME_STATEMENT, Group.INCOME, "Operating expenses, before depreciation", false), //
    OTHER_INCOME(Statement.INCOME_STATEMENT, Group.INCOME, "Other income (a loss is negative)", true), //
    DEPRECIATION(Statement.INCOME_STATEMENT, Group.INCOME, "Depreciation and amortisation", false), //
    INTEREST_EXPENSE(Statement.INCOME_STATEMENT, Group.INCOME, "Interest expense", false), //
    TAX(Statement.INCOME_STATEMENT, Group.INCOME, "Income tax", true), //
    OPERATING_CASH_FLOW(Statement.CASH_FLOW, Group.CASH_FLOW, "Net cash from operating activities", true), //
    INVESTING_CASH_FLOW(Statement.CASH_FLOW, Group.CASH_FLOW, "Net cash from investing activities", true), //
    FINANCING_CASH_FLOW(Statement.CASH_FLOW, Group.CASH_FLOW, "Net cash from financing activities", true), //
    CAPITAL_EXPENDITURE(Statement.CASH_FLOW, Group.CASH_FLOW, "Capital expenditure", false), //
    DEBT_REPAYMENTS(Statement.CASH_FLOW, Group.CASH_FLOW, "Principal repaid on borrowings", false);

    public enum Statement {
        BALANCE_SHEET, INCOME_STATEMENT, CASH_FLOW
    }

    public enum Group {
        CURRENT_ASSETS, NON_CURRENT_ASSETS, CURRENT_LIABILITIES, NON_CURRENT_LIABILITIES, EQUITY, INCOME, CASH_FLOW
    }

    private final Statement statement;
    private final Group group;
    private final String label;
    private final boolean negativeAllowed;

    StatementHead(final Statement statement, final Group group, final String label, final boolean negativeAllowed) {
        this.statement = statement;
        this.group = group;
        this.label = label;
        this.negativeAllowed = negativeAllowed;
    }

    public Statement statement() {
        return this.statement;
    }

    public Group group() {
        return this.group;
    }

    public String label() {
        return this.label;
    }

    /** Equity, other income, tax (a credit) and the net cash flows can be negative; every other head cannot. */
    public boolean negativeAllowed() {
        return this.negativeAllowed;
    }

    public static StatementHead fromCode(final String code) {
        for (final StatementHead head : values()) {
            if (head.name().equals(code)) {
                return head;
            }
        }
        return null;
    }
}
