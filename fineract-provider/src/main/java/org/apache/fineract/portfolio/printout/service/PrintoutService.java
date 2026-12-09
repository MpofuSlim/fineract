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
package org.apache.fineract.portfolio.printout.service;

import com.github.mustachejava.MustacheException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.security.service.OfficeScope;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.printout.exception.PrintRecordNotFoundException;
import org.apache.fineract.portfolio.printout.exception.PrintTemplateNotFoundException;
import org.apache.fineract.portfolio.printout.service.PrintoutStore.PrintTemplateData;
import org.apache.fineract.portfolio.printout.service.PrintoutStore.Printable;
import org.apache.fineract.useradministration.domain.AppUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Prints a record on the bank's layout (rows 84, 102, 105, 140, 142). Printing needs the right to read the record, and
 * the record must be in the user's office or an office under it. Every printout is registered: the first is the
 * original and each later one is a numbered copy, which the layout can show (duplicate, copy).
 */
@Service
@RequiredArgsConstructor
public class PrintoutService {

    private final PrintoutStore store;
    private final OfficeScope officeScope;
    private final PlatformSecurityContext context;

    @Transactional
    public String savingsReceipt(final Long transactionId, final Long templateId) {
        final AppUser user = this.context.authenticatedUser();
        user.validateHasReadPermission("SAVINGSACCOUNT");
        final Printable record = visible(this.store.savingsTransaction(transactionId), "savings transaction", transactionId);
        return print(PrintKind.SAVINGS_RECEIPT, String.valueOf(transactionId), record, templateId, user);
    }

    @Transactional
    public String loanReceipt(final Long transactionId, final Long templateId) {
        final AppUser user = this.context.authenticatedUser();
        user.validateHasReadPermission("LOAN");
        final Printable record = visible(this.store.loanTransaction(transactionId), "loan transaction", transactionId);
        return print(PrintKind.LOAN_RECEIPT, String.valueOf(transactionId), record, templateId, user);
    }

    @Transactional
    public String voucher(final String transactionId, final Long templateId) {
        final AppUser user = this.context.authenticatedUser();
        user.validateHasReadPermission("JOURNALENTRY");
        final Printable record = visible(this.store.voucher(transactionId), "journal posting", transactionId);
        return print(PrintKind.VOUCHER, transactionId, record, templateId, user);
    }

    @Transactional
    public String depositCertificate(final Long savingsId, final Long templateId) {
        final AppUser user = this.context.authenticatedUser();
        if (user.hasNotPermissionForAnyOf("ALL_FUNCTIONS", "ALL_FUNCTIONS_READ", "READ_FIXEDDEPOSITACCOUNT",
                "READ_RECURRINGDEPOSITACCOUNT")) {
            user.validateHasReadPermission("FIXEDDEPOSITACCOUNT");
        }
        final Printable record = visible(this.store.deposit(savingsId), "deposit account", savingsId);
        final Integer type = record.depositType();
        if (type == null || (type != PrintoutStore.FIXED_DEPOSIT && type != PrintoutStore.RECURRING_DEPOSIT)) {
            throw new GeneralPlatformDomainRuleException("error.msg.printout.not.a.time.deposit",
                    "Account " + savingsId + " is not a fixed or recurring deposit, so it has no certificate.", savingsId);
        }
        user.validateHasReadPermission(type == PrintoutStore.FIXED_DEPOSIT ? "FIXEDDEPOSITACCOUNT" : "RECURRINGDEPOSITACCOUNT");
        if (!record.active()) {
            throw new GeneralPlatformDomainRuleException("error.msg.printout.deposit.not.active",
                    "Deposit " + savingsId + " has not been activated, so there is nothing to certify yet.", savingsId);
        }
        return print(PrintKind.DEPOSIT_CERTIFICATE, String.valueOf(savingsId), record, templateId, user);
    }

    public List<PrintoutStore.PrintoutData> register(final String kind, final String recordRef, final int limit, final int offset) {
        this.context.authenticatedUser().validateHasReadPermission("PRINTOUT");
        return this.store.prints(kind, recordRef, limit, offset, this.officeScope.pattern());
    }

    private Printable visible(final Optional<Printable> found, final String what, final Object id) {
        final Printable record = found.orElseThrow(() -> new PrintRecordNotFoundException(what, id));
        if (!this.officeScope.sees(record.officeId())) {
            throw new PrintRecordNotFoundException(what, id);
        }
        return record;
    }

    private String print(final PrintKind kind, final String recordRef, final Printable record, final Long templateId, final AppUser user) {
        final PrintTemplateData template = template(kind, templateId);
        final String name = template == null ? "Built-in " + kind.name() : template.name();
        final String body = template == null ? kind.builtIn() : template.body();
        final int copy = this.store.registerPrint(kind, recordRef, record.officeId(), template == null ? null : template.id(), name,
                user.getId());
        final Map<String, Object> data = new LinkedHashMap<>(record.data());
        data.put("headOffice", Map.of("name", this.store.headOfficeName()));
        data.put("printedAt", PrintFormat.dateTime(PrintoutStore.now()));
        data.put("printedBy",
                Map.of("username", user.getUsername(), "name", (nz(user.getFirstname()) + " " + nz(user.getLastname())).trim()));
        data.put("copy", String.valueOf(copy));
        data.put("duplicate", copy > 1);
        data.put("template", Map.of("name", name));
        try {
            return SafeMustache.render(body, name, data);
        } catch (final MustacheException e) {
            throw new GeneralPlatformDomainRuleException("error.msg.printout.template.failed",
                    "The layout " + name + " could not be filled in: " + e.getMessage(), name);
        }
    }

    /** The template asked for (it must be of this kind), else the kind's default, else none (the built-in layout). */
    private PrintTemplateData template(final PrintKind kind, final Long templateId) {
        if (templateId == null) {
            return this.store.defaultTemplate(kind.name()).orElse(null);
        }
        final PrintTemplateData template = this.store.template(templateId)
                .orElseThrow(() -> new PrintTemplateNotFoundException(templateId));
        if (!kind.name().equals(template.kind())) {
            throw new PlatformApiDataValidationException(List.of(ApiParameterError.parameterError(
                    "validation.msg.printout.templateId.wrong.kind",
                    "Template " + templateId + " is for " + template.kind() + ", not " + kind.name() + ".",
                    "Template " + templateId + " is for " + template.kind() + ", not " + kind.name() + ".", "templateId", templateId)));
        }
        return template;
    }

    private static String nz(final String value) {
        return value == null ? "" : value;
    }
}
