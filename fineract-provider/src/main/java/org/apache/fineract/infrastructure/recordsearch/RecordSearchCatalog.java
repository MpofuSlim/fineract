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
package org.apache.fineract.infrastructure.recordsearch;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Function;
import org.apache.fineract.accounting.journalentry.domain.JournalEntryType;
import org.apache.fineract.portfolio.PortfolioProductType;
import org.apache.fineract.portfolio.client.domain.ClientStatus;
import org.apache.fineract.portfolio.client.domain.LegalForm;
import org.apache.fineract.portfolio.loanaccount.domain.LoanStatus;
import org.apache.fineract.portfolio.loanaccount.domain.LoanTransactionType;
import org.apache.fineract.portfolio.savings.DepositAccountType;
import org.apache.fineract.portfolio.savings.SavingsAccountTransactionType;
import org.apache.fineract.portfolio.savings.domain.SavingsAccountStatusType;
import org.apache.fineract.portfolio.savings.domain.SavingsAccountSubStatusEnum;

/**
 * What can be searched: each kind of record, the table it is read from, the office its rows belong to (a user sees
 * their own office and those under it), the permission it needs, and its fields. A field is a name the caller uses, the
 * SQL it reads and its type, which decides the operators it takes; only the fields named here can be filtered, sorted
 * or returned, so no caller text ever reaches the SQL.
 */
public final class RecordSearchCatalog {

    public enum FieldType {
        TEXT, ID, INTEGER, NUMBER, DATE, DATETIME, BOOLEAN
    }

    /** A field; values names the codes of a coded field (a status, a type), read from the core's own enums. */
    public record Field(String name, String sql, FieldType type, boolean sortable, String description, Map<Integer, String> values) {
    }

    public record Entity(String name, String permission, String from, String id, List<Field> fields, String description) {

        public Optional<Field> field(final String name) {
            return this.fields.stream().filter(f -> f.name().equals(name)).findFirst();
        }
    }

    private static final String LOAN_OFFICE = " left join m_client lc on lc.id = l.client_id left join m_group lg on lg.id = l.group_id"
            + " join m_office o on o.id = coalesce(lc.office_id, lg.office_id)";
    private static final String SAVINGS_OFFICE = " left join m_client sc on sc.id = s.client_id left join m_group sg on sg.id = s.group_id"
            + " join m_office o on o.id = coalesce(sc.office_id, sg.office_id)";

    public static final Map<String, Entity> ENTITIES = entities();

    private RecordSearchCatalog() {}

    private static Map<String, Entity> entities() {
        final Map<String, Entity> all = new LinkedHashMap<>();
        all.put("clients", new Entity("clients", "CLIENT", "m_client c join m_office o on o.id = c.office_id", "c.id", List.of(
                f("id", "c.id", FieldType.ID, true, "Client id"), f("accountNo", "c.account_no", FieldType.TEXT, true, "Account number"),
                f("externalId", "c.external_id", FieldType.TEXT, true, "External id"),
                f("displayName", "c.display_name", FieldType.TEXT, true, "Name as shown"),
                f("firstname", "c.firstname", FieldType.TEXT, true, null), f("lastname", "c.lastname", FieldType.TEXT, true, null),
                f("fullname", "c.fullname", FieldType.TEXT, true, "An entity's name"),
                f("mobileNo", "c.mobile_no", FieldType.TEXT, true, "Mobile number as stored"),
                f("emailAddress", "c.email_address", FieldType.TEXT, true, null),
                coded("status", "c.status_enum", null, codes(ClientStatus.values(), ClientStatus::getValue, ClientStatus::getCode)),
                coded("legalForm", "c.legal_form_enum", null, codes(LegalForm.values(), LegalForm::getValue, LegalForm::getCode)),
                f("isStaff", "c.is_staff", FieldType.BOOLEAN, false, null), f("officeId", "c.office_id", FieldType.ID, true, null),
                f("officeName", "o.name", FieldType.TEXT, true, null), f("staffId", "c.staff_id", FieldType.ID, true, "Loan officer"),
                f("dateOfBirth", "c.date_of_birth", FieldType.DATE, true, null),
                f("submittedOnDate", "c.submittedon_date", FieldType.DATE, true, null),
                f("activationDate", "c.activation_date", FieldType.DATE, true, null),
                f("closedOnDate", "c.closedon_date", FieldType.DATE, true, null),
                f("createdAt", "c.created_on_utc", FieldType.DATETIME, true, "When the record was created (UTC)")),
                "Clients, people and entities."));
        all.put("loans", new Entity("loans", "LOAN", "m_loan l" + LOAN_OFFICE + " join m_product_loan p on p.id = l.product_id", "l.id",
                List.of(f("id", "l.id", FieldType.ID, true, "Loan id"), f("accountNo", "l.account_no", FieldType.TEXT, true, null),
                        f("externalId", "l.external_id", FieldType.TEXT, true, null),
                        f("clientId", "l.client_id", FieldType.ID, true, null), f("groupId", "l.group_id", FieldType.ID, true, null),
                        f("productId", "l.product_id", FieldType.ID, true, null),
                        f("productShortName", "p.short_name", FieldType.TEXT, true, null),
                        coded("status", "l.loan_status_id", null, codes(LoanStatus.values(), LoanStatus::getValue, LoanStatus::getCode)),
                        f("currency", "l.currency_code", FieldType.TEXT, true, null),
                        f("principal", "l.principal_amount", FieldType.NUMBER, true, null),
                        f("principalOutstanding", "l.principal_outstanding_derived", FieldType.NUMBER, true, null),
                        f("totalOutstanding", "l.total_outstanding_derived", FieldType.NUMBER, true, null),
                        f("loanOfficerId", "l.loan_officer_id", FieldType.ID, true, null),
                        f("submittedOnDate", "l.submittedon_date", FieldType.DATE, true, null),
                        f("approvedOnDate", "l.approvedon_date", FieldType.DATE, true, null),
                        f("disbursedOnDate", "l.disbursedon_date", FieldType.DATE, true, null),
                        f("expectedMaturityDate", "l.expected_maturedon_date", FieldType.DATE, true, null),
                        f("closedOnDate", "l.closedon_date", FieldType.DATE, true, null),
                        f("isNpa", "l.is_npa", FieldType.BOOLEAN, false, "Non-performing"),
                        f("isChargedOff", "l.is_charged_off", FieldType.BOOLEAN, false, null),
                        f("officeId", "o.id", FieldType.ID, true, "The client's or group's office"),
                        f("createdAt", "l.created_on_utc", FieldType.DATETIME, true, null)),
                "Loans of clients and groups."));
        all.put("savingsaccounts", new Entity("savingsaccounts", "SAVINGSACCOUNT",
                "m_savings_account s" + SAVINGS_OFFICE + " join m_savings_product sp on sp.id = s.product_id", "s.id",
                List.of(f("id", "s.id", FieldType.ID, true, "Account id"), f("accountNo", "s.account_no", FieldType.TEXT, true, null),
                        f("externalId", "s.external_id", FieldType.TEXT, true, null),
                        f("clientId", "s.client_id", FieldType.ID, true, null), f("groupId", "s.group_id", FieldType.ID, true, null),
                        f("productId", "s.product_id", FieldType.ID, true, null),
                        f("productShortName", "sp.short_name", FieldType.TEXT, true, null),
                        coded("depositType", "s.deposit_type_enum", null,
                                codes(DepositAccountType.values(), DepositAccountType::getValue, DepositAccountType::getCode)),
                        coded("status", "s.status_enum", null,
                                codes(SavingsAccountStatusType.values(), SavingsAccountStatusType::getValue,
                                        SavingsAccountStatusType::getCode)),
                        coded("subStatus", "s.sub_status_enum", null,
                                codes(SavingsAccountSubStatusEnum.values(), SavingsAccountSubStatusEnum::getValue,
                                        SavingsAccountSubStatusEnum::getCode)),
                        f("currency", "s.currency_code", FieldType.TEXT, true, null),
                        f("balance", "s.account_balance_derived", FieldType.NUMBER, true, null),
                        f("amountOnHold", "s.total_savings_amount_on_hold", FieldType.NUMBER, true, null),
                        f("fieldOfficerId", "s.field_officer_id", FieldType.ID, true, null),
                        f("submittedOnDate", "s.submittedon_date", FieldType.DATE, true, null),
                        f("activatedOnDate", "s.activatedon_date", FieldType.DATE, true, null),
                        f("closedOnDate", "s.closedon_date", FieldType.DATE, true, null),
                        f("officeId", "o.id", FieldType.ID, true, "The client's or group's office"),
                        f("createdAt", "s.created_on_utc", FieldType.DATETIME, true, null)),
                "Savings, fixed deposit and recurring deposit accounts."));
        all.put("loantransactions", new Entity("loantransactions", "LOAN",
                "m_loan_transaction t join m_loan l on l.id = t.loan_id join m_office o on o.id = t.office_id", "t.id",
                List.of(f("id", "t.id", FieldType.ID, true, "Transaction id"), f("loanId", "t.loan_id", FieldType.ID, true, null),
                        f("loanAccountNo", "l.account_no", FieldType.TEXT, true, null),
                        coded("type", "t.transaction_type_enum", null,
                                codes(LoanTransactionType.values(), LoanTransactionType::getValue, LoanTransactionType::getCode)),
                        f("date", "t.transaction_date", FieldType.DATE, true, null), f("amount", "t.amount", FieldType.NUMBER, true, null),
                        f("principalPortion", "t.principal_portion_derived", FieldType.NUMBER, true, null),
                        f("interestPortion", "t.interest_portion_derived", FieldType.NUMBER, true, null),
                        f("feePortion", "t.fee_charges_portion_derived", FieldType.NUMBER, true, null),
                        f("penaltyPortion", "t.penalty_charges_portion_derived", FieldType.NUMBER, true, null),
                        f("outstandingAfter", "t.outstanding_loan_balance_derived", FieldType.NUMBER, true, null),
                        f("currency", "l.currency_code", FieldType.TEXT, true, null),
                        f("reversed", "t.is_reversed", FieldType.BOOLEAN, false, null),
                        f("externalId", "t.external_id", FieldType.TEXT, true, null),
                        f("officeId", "t.office_id", FieldType.ID, true, null),
                        f("submittedOnDate", "t.submitted_on_date", FieldType.DATE, true, "The business date it was entered"),
                        f("createdAt", "t.created_on_utc", FieldType.DATETIME, true, null)),
                "Loan transactions."));
        all.put("savingstransactions", new Entity("savingstransactions", "SAVINGSACCOUNT",
                "m_savings_account_transaction t join m_savings_account s on s.id = t.savings_account_id join m_office o on o.id = "
                        + "t.office_id",
                "t.id",
                List.of(f("id", "t.id", FieldType.ID, true, "Transaction id"),
                        f("savingsAccountId", "t.savings_account_id", FieldType.ID, true, null),
                        f("savingsAccountNo", "s.account_no", FieldType.TEXT, true, null),
                        coded("type", "t.transaction_type_enum", null,
                                codes(SavingsAccountTransactionType.values(), SavingsAccountTransactionType::getValue,
                                        SavingsAccountTransactionType::getCode)),
                        f("date", "t.transaction_date", FieldType.DATE, true, null), f("amount", "t.amount", FieldType.NUMBER, true, null),
                        f("runningBalance", "t.running_balance_derived", FieldType.NUMBER, true, null),
                        f("currency", "s.currency_code", FieldType.TEXT, true, null),
                        f("reversed", "t.is_reversed", FieldType.BOOLEAN, false, null), f("refNo", "t.ref_no", FieldType.TEXT, true, null),
                        f("externalId", "t.external_id", FieldType.TEXT, true, null),
                        f("officeId", "t.office_id", FieldType.ID, true, null),
                        f("submittedOnDate", "t.submitted_on_date", FieldType.DATE, true, "The business date it was entered"),
                        f("createdAt", "t.created_on_utc", FieldType.DATETIME, true, null)),
                "Savings and deposit account transactions."));
        all.put("journalentries", new Entity("journalentries", "JOURNALENTRY",
                "acc_gl_journal_entry j join acc_gl_account a on a.id = j.account_id join m_office o on o.id = j.office_id", "j.id",
                List.of(f("id", "j.id", FieldType.ID, true, "Entry id"), f("accountId", "j.account_id", FieldType.ID, true, null),
                        f("glCode", "a.gl_code", FieldType.TEXT, true, null), f("glName", "a.name", FieldType.TEXT, true, null),
                        f("officeId", "j.office_id", FieldType.ID, true, null),
                        f("currency", "j.currency_code", FieldType.TEXT, true, null),
                        coded("type", "j.type_enum", null,
                                codes(JournalEntryType.values(), JournalEntryType::getValue, JournalEntryType::getCode)),
                        f("amount", "j.amount", FieldType.NUMBER, true, null), f("date", "j.entry_date", FieldType.DATE, true, null),
                        f("transactionId", "j.transaction_id", FieldType.TEXT, true, null),
                        f("reversed", "j.reversed", FieldType.BOOLEAN, false, null),
                        f("manualEntry", "j.manual_entry", FieldType.BOOLEAN, false, null),
                        coded("entityType", "j.entity_type_enum", "What the entry belongs to",
                                codes(PortfolioProductType.values(), PortfolioProductType::getValue, PortfolioProductType::getCode)),
                        f("entityId", "j.entity_id", FieldType.ID, true, null),
                        f("referenceNumber", "j.ref_num", FieldType.TEXT, true, null),
                        f("description", "j.description", FieldType.TEXT, false, null),
                        f("createdAt", "j.created_on_utc", FieldType.DATETIME, true, null)),
                "General ledger journal entries."));
        return all;
    }

    private static Field f(final String name, final String sql, final FieldType type, final boolean sortable, final String description) {
        return new Field(name, sql, type, sortable, description, null);
    }

    private static Field coded(final String name, final String sql, final String description, final Map<Integer, String> values) {
        return new Field(name, sql, FieldType.INTEGER, true, description, values);
    }

    /** value -> the code's last word ("active"), in value order, leaving out the "invalid" placeholder. */
    static <E extends Enum<E>> Map<Integer, String> codes(final E[] constants, final Function<E, Integer> value,
            final Function<E, String> code) {
        final Map<Integer, String> codes = new TreeMap<>();
        for (final E constant : constants) {
            final Integer v = value.apply(constant);
            final String c = code.apply(constant);
            if (v == null || c == null || c.toLowerCase(Locale.ROOT).endsWith("invalid")) {
                continue;
            }
            codes.putIfAbsent(v, c.substring(c.lastIndexOf('.') + 1));
        }
        return Collections.unmodifiableMap(codes);
    }
}
