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
package org.apache.fineract.commands.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotNull;
import java.time.OffsetDateTime;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.domain.AbstractPersistableCustom;
import org.apache.fineract.infrastructure.core.domain.ExternalId;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.core.service.IpAddressUtils;
import org.apache.fineract.useradministration.domain.AppUser;

@Entity
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Table(name = "m_portfolio_command_source")
public class CommandSource extends AbstractPersistableCustom<Long> {

    @Column(name = "action_name", nullable = true, length = 100)
    private String actionName;

    @Column(name = "entity_name", nullable = true, length = 100)
    private String entityName;

    @Column(name = "office_id")
    private Long officeId;

    @Column(name = "group_id")
    private Long groupId;

    @Column(name = "client_id")
    private Long clientId;

    @Column(name = "loan_id")
    private Long loanId;

    @Column(name = "savings_account_id")
    private Long savingsId;

    @Column(name = "api_get_url", length = 100)
    private String resourceGetUrl;

    @Column(name = "resource_id")
    private Long resourceId;

    @Column(name = "subresource_id")
    private Long subResourceId;

    @Column(name = "command_as_json", length = 1000)
    private String commandAsJson;

    @ManyToOne
    @JoinColumn(name = "maker_id", nullable = false)
    private AppUser maker;

    /*
     * Deprecated: Columns and data left untouched to help migration.
     *
     * @Column(name = "made_on_date", nullable = false) private LocalDateTime madeOnDate;
     *
     * @Column(name = "checked_on_date", nullable = true) private LocalDateTime checkedOnDate;
     */

    @Column(name = "made_on_date_utc", nullable = false)
    private OffsetDateTime madeOnDate;

    @Column(name = "checked_on_date_utc")
    private OffsetDateTime checkedOnDate;

    @ManyToOne
    @JoinColumn(name = "checker_id", nullable = true)
    private AppUser checker;

    @Column(name = "status", nullable = false)
    private Integer status;

    @Column(name = "product_id")
    private Long productId;

    @Column(name = "transaction_id", length = 100)
    private String transactionId;

    @Column(name = "creditbureau_id")
    private Long creditBureauId;

    @Column(name = "organisation_creditbureau_id")
    private Long organisationCreditBureauId;

    @Column(name = "job_name")
    private String jobName;

    @Column(name = "idempotency_key", length = 50)
    private String idempotencyKey;

    @Column(name = "resource_external_id")
    private ExternalId resourceExternalId;

    @Column(name = "subresource_external_id")
    private ExternalId subResourceExternalId;

    @Column(name = "result")
    private String result;

    @Column(name = "result_status_code")
    private Integer resultStatusCode;

    @Column(name = "loan_external_id", length = 100)
    private ExternalId loanExternalId;

    @Column(name = "client_ip", nullable = true)
    private String clientIp;

    @Column(name = "is_sanitized", nullable = false)
    private boolean sanitized;

    /**
     * When the row was last written. A command's row is written again after it is processed: the idempotency filter
     * stores the response actually sent, which can differ from the result saved during processing. The audit seal waits
     * until a row has not been written for a while before sealing it.
     */
    @Column(name = "last_written_on_utc")
    private OffsetDateTime lastWrittenOn;

    public static CommandSource fullEntryFrom(final CommandWrapper wrapper, final JsonCommand command, final AppUser maker,
            String idempotencyKey, Integer status, boolean sanitized) {
        final OffsetDateTime now = DateUtils.getAuditOffsetDateTime();
        return CommandSource.builder() //
                .actionName(wrapper.actionName()) //
                .entityName(wrapper.entityName()) //
                .resourceGetUrl(wrapper.getHref()) //
                .resourceId(command.entityId()) //
                .subResourceId(command.subentityId()) //
                .commandAsJson(command.json()) //
                .maker(maker) //
                .madeOnDate(now) //
                .lastWrittenOn(now) //
                .status(status) //
                .idempotencyKey(idempotencyKey) //
                .officeId(wrapper.getOfficeId()) //
                .groupId(command.getGroupId()) //
                .clientId(command.getClientId()) //
                .loanId(command.getLoanId()) //
                .savingsId(command.getSavingsId()) //
                .productId(command.getProductId()) //
                .transactionId(command.getTransactionId()) //
                .creditBureauId(command.getCreditBureauId()) //
                .organisationCreditBureauId(command.getOrganisationCreditBureauId()) //
                .clientIp(IpAddressUtils.getClientIp()) //
                .loanExternalId(command.getLoanExternalId()).sanitized(sanitized).build(); //
    }

    public String getPermissionCode() {
        return this.actionName + "_" + this.entityName;
    }

    @NotNull
    public CommandProcessingResultType getStatusEnum() {
        return CommandProcessingResultType.fromInt(status);
    }

    public void setStatus(@NotNull CommandProcessingResultType status) {
        this.status = status.getValue();
    }

    public void markAsAwaitingApproval() {
        setStatus(CommandProcessingResultType.AWAITING_APPROVAL);
    }

    public boolean isAwaitingApproval() {
        return getStatusEnum().isAwaitingApproval();
    }

    public boolean isProcessed() {
        return getStatusEnum().isProcessed();
    }

    public void markAsChecked(final AppUser checker) {
        this.checker = checker;
        this.checkedOnDate = DateUtils.getAuditOffsetDateTime();
        setStatus(CommandProcessingResultType.PROCESSED);
    }

    public boolean isChecked() {
        return checker != null && isProcessed();
    }

    public void markAsRejected(final AppUser checker) {
        this.checker = checker;
        this.checkedOnDate = DateUtils.getAuditOffsetDateTime();
        this.lastWrittenOn = this.checkedOnDate;
        setStatus(CommandProcessingResultType.REJECTED);
    }

    /** Stamps the row as written now; every save of a command's result goes through it. */
    public void markWritten() {
        this.lastWrittenOn = DateUtils.getAuditOffsetDateTime();
    }

    public boolean isRejected() {
        return checker != null && isRejected();
    }

    /**
     * Stamps a command parked for checker approval with the office its (rolled back) execution was scoped to. office_id
     * is what the audit and Checker Inbox queries scope on, so a parked row without it is visible to head office only.
     * <p>
     * Only the office, unlike {@link #updateForAudit(CommandProcessingResult)}: every other id on this row is read back
     * by approveEntry as the input of the re-executed command, and the rolled back result can name entities that no
     * longer exist (e.g. the new transaction of a loan transaction adjustment, whose re-execution reads the transaction
     * to adjust from resource_id). The office id is only ever an audit stamp.
     */
    public void updateOfficeForAudit(final CommandProcessingResult result) {
        if (result != null && result.getOfficeId() != null) {
            this.officeId = result.getOfficeId();
        }
    }

    /**
     * Drops the office {@link #updateOfficeForAudit(CommandProcessingResult)} stamped on a parked command, when its
     * approval fails. A parked row is created without one (CommandWrapperBuilder never sets an office), so this returns
     * the failed row to exactly what a failed command always carried.
     */
    public void clearOfficeForAudit() {
        this.officeId = null;
    }

    public void updateForAudit(final CommandProcessingResult result) {
        this.officeId = result.getOfficeId();
        this.groupId = result.getGroupId();
        this.clientId = result.getClientId();
        this.loanId = result.getLoanId();
        this.savingsId = result.getSavingsId();
        this.productId = result.getProductId();
        this.transactionId = result.getTransactionId();
        this.resourceId = result.getResourceId();
        this.resourceExternalId = result.getResourceExternalId();
        this.subResourceId = result.getSubResourceId();
        this.subResourceExternalId = result.getSubResourceExternalId();
        this.loanExternalId = result.getLoanExternalId();
    }
}
