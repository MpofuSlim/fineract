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
package org.apache.fineract.portfolio.crm.service;

import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.data.DataValidatorBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.security.service.OfficeScope;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.crm.exception.CrmNotFoundException;
import org.apache.fineract.portfolio.crm.service.CrmStore.ActivityData;
import org.apache.fineract.portfolio.crm.service.CrmStore.ActivityFilter;
import org.apache.fineract.portfolio.crm.service.CrmStore.ClientMatch;
import org.apache.fineract.portfolio.crm.service.CrmStore.InteractionData;
import org.apache.fineract.portfolio.crm.service.CrmStore.LeadData;
import org.apache.fineract.portfolio.crm.service.CrmStore.LeadFilter;
import org.apache.fineract.portfolio.crm.service.CrmStore.PartyRef;
import org.apache.fineract.portfolio.crm.service.CrmStore.StaffRef;
import org.apache.fineract.portfolio.crm.service.CrmStore.StageChange;
import org.apache.fineract.useradministration.domain.AppUser;
import org.springframework.stereotype.Service;

/**
 * CRM (row 54): leads worked through a pipeline to a client, the contact history of a client or a lead, and the
 * follow-up activities owed to them. Everything belongs to an office; a user sees and changes what is in their offices.
 */
@Service
@RequiredArgsConstructor
public class CrmService {

    private static final Type MAP = new TypeToken<Map<String, Object>>() {}.getType();
    private static final Set<String> LEAD_PARAMS = Set.of("officeId", "firstname", "lastname", "companyName", "mobileNo", "emailAddress",
            "source", "interest", "expectedAmount", "currencyCode", "staffId", "stage", "lostReason", "note", "locale");
    private static final Set<String> CONVERT_PARAMS = Set.of("clientId", "note");
    private static final Set<String> INTERACTION_PARAMS = Set.of("clientId", "leadId", "channel", "direction", "occurredAt", "summary",
            "outcome", "staffId");
    private static final Set<String> ACTIVITY_PARAMS = Set.of("clientId", "leadId", "subject", "description", "dueDate", "staffId",
            "status", "closingNote", "locale", "dateFormat");
    private static final Pattern CURRENCY = Pattern.compile("[A-Z]{3}");
    private static final Pattern EMAIL = Pattern.compile("[^@\\s]+@[^@\\s]+\\.[^@\\s]+");
    /** How far ahead of the server's clock a contact may be dated, for clocks that disagree. */
    private static final long CLOCK_SKEW_MINUTES = 5;

    /** A lead with its stage history, latest contacts, activities and the clients it may already be. */
    public record LeadDetail(LeadData lead, List<StageChange> stageHistory, List<InteractionData> interactions,
            List<ActivityData> activities, List<ClientMatch> possibleClients) {
    }

    /** The pipeline of an office and the offices under it. */
    public record PipelineData(Long officeId, String officeName, Long staffId, List<CrmRules.StageSummary> stages, long openLeads,
            long wonLeads, long lostLeads, BigDecimal winRatePercent, long overdueActivities) {
    }

    /** Everything the CRM holds about a client: the leads converted to it, its contacts and its activities. */
    public record ClientTimeline(Long clientId, String clientName, List<LeadData> leads, List<InteractionData> interactions,
            List<ActivityData> activities) {
    }

    private final CrmStore store;
    private final OfficeScope officeScope;
    private final PlatformSecurityContext context;
    private final FromJsonHelper fromJsonHelper;

    // ---- leads

    public CommandProcessingResult createLead(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), LEAD_PARAMS);
        if (command.parameterExists("stage") || command.parameterExists("lostReason")) {
            throw invalid("stage", "a new lead starts at NEW; change its stage afterwards");
        }
        final AppUser user = this.context.authenticatedUser();
        final Long officeId = command.parameterExists("officeId") ? command.longValueOfParameterNamed("officeId")
                : user.getOffice().getId();
        final PartyRef office = visibleOffice(officeId);
        final LeadData lead = leadFrom(command, null, office.id());
        final LocalDateTime now = DateUtils.getLocalDateTimeOfTenant();
        final Long id = this.store.insertLead(lead.officeId(), lead.firstname(), lead.lastname(), lead.companyName(), lead.mobileNo(),
                lead.emailAddress(), lead.source(), lead.interest(), lead.expectedAmount(), lead.currencyCode(), lead.staffId(),
                user.getId(), now);
        this.store.insertStageChange(id, null, CrmRules.NEW, trimmed(command.stringValueOfParameterNamedAllowingNull("note")), user.getId(),
                now);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).withOfficeId(office.id()).build();
    }

    public CommandProcessingResult updateLead(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), LEAD_PARAMS);
        final AppUser user = this.context.authenticatedUser();
        final Long id = command.entityId();
        this.store.lockLead(id);
        final LeadData before = this.store.lead(id, this.officeScope.pattern()).orElseThrow(() -> CrmNotFoundException.lead(id));
        if (CrmRules.WON.equals(before.stage())) {
            throw new GeneralPlatformDomainRuleException("error.msg.crm.lead.won",
                    "Lead " + id + " was converted to client " + before.clientId() + ": change the client instead.", id);
        }
        final Long officeId = command.parameterExists("officeId") ? visibleOffice(command.longValueOfParameterNamed("officeId")).id()
                : before.officeId();
        final LeadData fields = leadFrom(command, before, officeId);
        final String stage = command.parameterExists("stage") ? upper(command.stringValueOfParameterNamedAllowingNull("stage"))
                : before.stage();
        final String lostReason = command.parameterExists("lostReason")
                ? trimmed(command.stringValueOfParameterNamedAllowingNull("lostReason"))
                : before.lostReason();
        final String note = trimmed(command.stringValueOfParameterNamedAllowingNull("note"));
        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder validator = new DataValidatorBuilder(errors).resource("crmlead");
        validator.reset().parameter("lostReason").value(lostReason).ignoreIfNull().notExceedingLengthOf(500);
        validator.reset().parameter("note").value(note).ignoreIfNull().notExceedingLengthOf(500);
        validator.throwValidationErrors();
        final String problem = CrmRules.stageChangeProblem(before.stage(), stage, lostReason);
        if (problem != null) {
            throw new GeneralPlatformDomainRuleException("error.msg.crm.lead.stage.invalid", problem, before.stage(), stage);
        }
        final boolean stageChanged = !before.stage().equals(stage);
        final LocalDateTime now = DateUtils.getLocalDateTimeOfTenant();
        final LeadData after = new LeadData(id, officeId, null, fields.firstname(), fields.lastname(), fields.companyName(),
                fields.mobileNo(), fields.emailAddress(), fields.source(), fields.interest(), fields.expectedAmount(),
                fields.currencyCode(), stage, fields.staffId(), null, null, null, CrmRules.LOST.equals(stage) ? lostReason : null,
                stageChanged ? now : before.stageChangedAt(), null, null, null);
        this.store.updateLead(after, now);
        if (stageChanged) {
            this.store.insertStageChange(id, before.stage(), stage, CrmRules.LOST.equals(stage) && note == null ? lostReason : note,
                    user.getId(), now);
        }
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).withOfficeId(officeId)
                .with(changes(before, after)).build();
    }

    public CommandProcessingResult convertLead(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), CONVERT_PARAMS);
        final AppUser user = this.context.authenticatedUser();
        final Long id = command.entityId();
        final Long clientId = command.longValueOfParameterNamed("clientId");
        final String note = trimmed(command.stringValueOfParameterNamedAllowingNull("note"));
        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder validator = new DataValidatorBuilder(errors).resource("crmlead");
        validator.reset().parameter("clientId").value(clientId).notNull();
        validator.reset().parameter("note").value(note).ignoreIfNull().notExceedingLengthOf(500);
        validator.throwValidationErrors();
        this.store.lockLead(id);
        final LeadData lead = this.store.lead(id, this.officeScope.pattern()).orElseThrow(() -> CrmNotFoundException.lead(id));
        final String problem = CrmRules.conversionProblem(lead.stage(), lead.clientId());
        if (problem != null) {
            throw new GeneralPlatformDomainRuleException("error.msg.crm.lead.already.converted", problem, id);
        }
        final PartyRef client = visibleClient(clientId);
        final LocalDateTime now = DateUtils.getLocalDateTimeOfTenant();
        this.store.updateLead(new LeadData(id, lead.officeId(), null, lead.firstname(), lead.lastname(), lead.companyName(),
                lead.mobileNo(), lead.emailAddress(), lead.source(), lead.interest(), lead.expectedAmount(), lead.currencyCode(),
                CrmRules.WON, lead.staffId(), null, client.id(), null, null, now, null, null, null), now);
        this.store.insertStageChange(id, lead.stage(), CrmRules.WON, note == null ? "Converted to client " + client.id() : note,
                user.getId(), now);
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("stage", CrmRules.WON);
        changes.put("clientId", client.id());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).withClientId(client.id())
                .withOfficeId(lead.officeId()).with(changes).build();
    }

    /** The lead's fields from the command, each falling back to what is stored. Validates them together. */
    private LeadData leadFrom(final JsonCommand command, final LeadData stored, final Long officeId) {
        final String firstname = text(command, "firstname", stored == null ? null : stored.firstname());
        final String lastname = text(command, "lastname", stored == null ? null : stored.lastname());
        final String companyName = text(command, "companyName", stored == null ? null : stored.companyName());
        final String mobileNo = text(command, "mobileNo", stored == null ? null : stored.mobileNo());
        final String emailAddress = text(command, "emailAddress", stored == null ? null : stored.emailAddress());
        final String source = command.parameterExists("source") ? upper(command.stringValueOfParameterNamedAllowingNull("source"))
                : stored == null ? null : stored.source();
        final String interest = text(command, "interest", stored == null ? null : stored.interest());
        final BigDecimal amount = command.parameterExists("expectedAmount") ? command.bigDecimalValueOfParameterNamed("expectedAmount")
                : stored == null ? null : stored.expectedAmount();
        final String currency = command.parameterExists("currencyCode")
                ? upper(command.stringValueOfParameterNamedAllowingNull("currencyCode"))
                : stored == null ? null : stored.currencyCode();
        final Long staffId = command.parameterExists("staffId") ? command.longValueOfParameterNamed("staffId")
                : stored == null ? null : stored.staffId();

        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder validator = new DataValidatorBuilder(errors).resource("crmlead");
        validator.reset().parameter("firstname").value(firstname).ignoreIfNull().notExceedingLengthOf(50);
        validator.reset().parameter("lastname").value(lastname).ignoreIfNull().notExceedingLengthOf(50);
        validator.reset().parameter("companyName").value(companyName).ignoreIfNull().notExceedingLengthOf(100);
        validator.reset().parameter("mobileNo").value(mobileNo).ignoreIfNull().notExceedingLengthOf(50);
        validator.reset().parameter("emailAddress").value(emailAddress).ignoreIfNull().notExceedingLengthOf(150);
        validator.reset().parameter("interest").value(interest).ignoreIfNull().notExceedingLengthOf(200);
        validator.reset().parameter("source").value(source).notBlank();
        validator.reset().parameter("expectedAmount").value(amount).ignoreIfNull().zeroOrPositiveAmount();
        if (companyName == null && (firstname == null || lastname == null)) {
            validator.reset().parameter("companyName").failWithCode("required", "a lead is a person (firstname and lastname) or a company");
        }
        if (mobileNo == null && emailAddress == null) {
            validator.reset().parameter("mobileNo").failWithCode("required", "a mobile number or an email address to reach the lead on");
        }
        if (emailAddress != null && !EMAIL.matcher(emailAddress).matches()) {
            validator.reset().parameter("emailAddress").failWithCode("invalid", "emailAddress: not an email address");
        }
        if (source != null && !CrmRules.SOURCES.contains(source)) {
            validator.reset().parameter("source").failWithCode("invalid", "source: one of " + String.join(", ", CrmRules.SOURCES));
        }
        if ((amount == null) != (currency == null)) {
            validator.reset().parameter("currencyCode").failWithCode("required", "expectedAmount and currencyCode go together");
        }
        if (currency != null && !CURRENCY.matcher(currency).matches()) {
            validator.reset().parameter("currencyCode").failWithCode("invalid", "currencyCode: a three-letter ISO code");
        }
        validator.throwValidationErrors();
        if (staffId != null && (stored == null || !staffId.equals(stored.staffId()))) {
            activeStaff(staffId);
        }
        return new LeadData(stored == null ? null : stored.id(), officeId, null, firstname, lastname, companyName, mobileNo, emailAddress,
                source, interest, amount, currency, stored == null ? CrmRules.NEW : stored.stage(), staffId, null, null, null, null, null,
                null, null, null);
    }

    private static Map<String, Object> changes(final LeadData before, final LeadData after) {
        final Map<String, Object> changes = new LinkedHashMap<>();
        change(changes, "officeId", before.officeId(), after.officeId());
        change(changes, "firstname", before.firstname(), after.firstname());
        change(changes, "lastname", before.lastname(), after.lastname());
        change(changes, "companyName", before.companyName(), after.companyName());
        change(changes, "mobileNo", before.mobileNo(), after.mobileNo());
        change(changes, "emailAddress", before.emailAddress(), after.emailAddress());
        change(changes, "source", before.source(), after.source());
        change(changes, "interest", before.interest(), after.interest());
        if (before.expectedAmount() == null ? after.expectedAmount() != null
                : after.expectedAmount() == null || before.expectedAmount().compareTo(after.expectedAmount()) != 0) {
            changes.put("expectedAmount", after.expectedAmount());
        }
        change(changes, "currencyCode", before.currencyCode(), after.currencyCode());
        change(changes, "staffId", before.staffId(), after.staffId());
        change(changes, "stage", before.stage(), after.stage());
        change(changes, "lostReason", before.lostReason(), after.lostReason());
        return changes;
    }

    private static void change(final Map<String, Object> changes, final String key, final Object before, final Object after) {
        if (!Objects.equals(before, after)) {
            changes.put(key, after);
        }
    }

    public List<LeadData> leads(final LeadFilter filter, final int limit, final int offset) {
        this.context.authenticatedUser().validateHasReadPermission("CRM");
        if (filter.stage() != null && !CrmRules.STAGES.contains(filter.stage())) {
            throw invalid("stage", "one of " + String.join(", ", CrmRules.STAGES));
        }
        return this.store.leads(filter, this.officeScope.pattern(), limit, offset);
    }

    public LeadDetail lead(final Long id) {
        this.context.authenticatedUser().validateHasReadPermission("CRM");
        final String pattern = this.officeScope.pattern();
        final LeadData lead = this.store.lead(id, pattern).orElseThrow(() -> CrmNotFoundException.lead(id));
        final LocalDate today = DateUtils.getBusinessLocalDate();
        return new LeadDetail(lead, this.store.stageHistory(id), this.store.interactions(null, id, pattern, 50, 0),
                this.store.activities(new ActivityFilter(null, null, null, false, null, id), pattern, today, 200, 0),
                lead.clientId() == null ? this.store.possibleClients(lead.mobileNo(), lead.emailAddress(), pattern) : List.of());
    }

    public PipelineData pipeline(final Long officeId, final Long staffId) {
        final AppUser user = this.context.authenticatedUser();
        user.validateHasReadPermission("CRM");
        final PartyRef office = visibleOffice(officeId == null ? user.getOffice().getId() : officeId);
        final CrmRules.Pipeline pipeline = CrmRules.pipeline(this.store.stageCounts(office.hierarchy(), staffId));
        return new PipelineData(office.id(), office.name(), staffId, pipeline.stages(), pipeline.openLeads(), pipeline.wonLeads(),
                pipeline.lostLeads(), pipeline.winRatePercent(),
                this.store.overdueActivities(office.hierarchy(), staffId, DateUtils.getBusinessLocalDate()));
    }

    // ---- interactions

    public CommandProcessingResult createInteraction(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), INTERACTION_PARAMS);
        final AppUser user = this.context.authenticatedUser();
        final Long clientId = command.longValueOfParameterNamed("clientId");
        final Long leadId = command.longValueOfParameterNamed("leadId");
        final String channel = upper(command.stringValueOfParameterNamedAllowingNull("channel"));
        final String direction = upper(command.stringValueOfParameterNamedAllowingNull("direction"));
        final String summary = trimmed(command.stringValueOfParameterNamedAllowingNull("summary"));
        final String outcome = trimmed(command.stringValueOfParameterNamedAllowingNull("outcome"));
        final Long staffId = command.longValueOfParameterNamed("staffId");
        final LocalDateTime now = DateUtils.getLocalDateTimeOfTenant();
        final LocalDateTime occurredAt = dateTime(command.stringValueOfParameterNamedAllowingNull("occurredAt"), now);

        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder validator = new DataValidatorBuilder(errors).resource("crminteraction");
        subjectOf(validator, clientId, leadId);
        validator.reset().parameter("channel").value(channel).notBlank();
        if (channel != null && !CrmRules.CHANNELS.contains(channel)) {
            validator.reset().parameter("channel").failWithCode("invalid", "channel: one of " + String.join(", ", CrmRules.CHANNELS));
        }
        validator.reset().parameter("direction").value(direction).notBlank();
        if (direction != null && !CrmRules.DIRECTIONS.contains(direction)) {
            validator.reset().parameter("direction").failWithCode("invalid", "direction: INBOUND or OUTBOUND");
        }
        validator.reset().parameter("summary").value(summary).notBlank().notExceedingLengthOf(1000);
        validator.reset().parameter("outcome").value(outcome).ignoreIfNull().notExceedingLengthOf(500);
        if (occurredAt.isAfter(now.plusMinutes(CLOCK_SKEW_MINUTES))) {
            validator.reset().parameter("occurredAt").failWithCode("in.future", "occurredAt: a contact that has happened, not a plan");
        }
        validator.throwValidationErrors();
        if (staffId != null) {
            activeStaff(staffId);
        }
        Long officeId;
        LeadData lead = null;
        if (clientId != null) {
            officeId = visibleClient(clientId).officeId();
        } else {
            this.store.lockLead(leadId);
            lead = this.store.lead(leadId, this.officeScope.pattern()).orElseThrow(() -> CrmNotFoundException.lead(leadId));
            officeId = lead.officeId();
        }
        final Long id = this.store.insertInteraction(officeId, clientId, leadId, channel, direction, occurredAt, summary, outcome, staffId,
                user.getId(), now);
        if (lead != null && CrmRules.NEW.equals(lead.stage())) {
            this.store.updateLead(
                    new LeadData(lead.id(), lead.officeId(), null, lead.firstname(), lead.lastname(), lead.companyName(), lead.mobileNo(),
                            lead.emailAddress(), lead.source(), lead.interest(), lead.expectedAmount(), lead.currencyCode(),
                            CrmRules.CONTACTED, lead.staffId(), null, lead.clientId(), null, lead.lostReason(), now, null, null, null),
                    now);
            this.store.insertStageChange(lead.id(), CrmRules.NEW, CrmRules.CONTACTED, "First contact recorded", user.getId(), now);
        }
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).withClientId(clientId)
                .withSubEntityId(leadId).withOfficeId(officeId).build();
    }

    public List<InteractionData> interactions(final Long clientId, final Long leadId, final int limit, final int offset) {
        this.context.authenticatedUser().validateHasReadPermission("CRM");
        final List<ApiParameterError> errors = new ArrayList<>();
        subjectOf(new DataValidatorBuilder(errors).resource("crminteraction"), clientId, leadId);
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
        if (clientId != null) {
            visibleClient(clientId);
        } else {
            this.store.lead(leadId, this.officeScope.pattern()).orElseThrow(() -> CrmNotFoundException.lead(leadId));
        }
        return this.store.interactions(clientId, leadId, this.officeScope.pattern(), limit, offset);
    }

    // ---- activities

    public CommandProcessingResult createActivity(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), ACTIVITY_PARAMS);
        final AppUser user = this.context.authenticatedUser();
        if (command.parameterExists("status") || command.parameterExists("closingNote")) {
            throw invalid("status", "a new activity is OPEN; close it afterwards");
        }
        final Long clientId = command.longValueOfParameterNamed("clientId");
        final Long leadId = command.longValueOfParameterNamed("leadId");
        final String subject = trimmed(command.stringValueOfParameterNamedAllowingNull("subject"));
        final String description = trimmed(command.stringValueOfParameterNamedAllowingNull("description"));
        final LocalDate dueDate = command.localDateValueOfParameterNamed("dueDate");
        final Long staffId = command.longValueOfParameterNamed("staffId");
        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder validator = new DataValidatorBuilder(errors).resource("crmactivity");
        subjectOf(validator, clientId, leadId);
        validator.reset().parameter("subject").value(subject).notBlank().notExceedingLengthOf(200);
        validator.reset().parameter("description").value(description).ignoreIfNull().notExceedingLengthOf(1000);
        validator.reset().parameter("dueDate").value(dueDate).notNull().validateDateAfter(DateUtils.getBusinessLocalDate().minusDays(1));
        validator.throwValidationErrors();
        if (staffId != null) {
            activeStaff(staffId);
        }
        final Long officeId = clientId != null ? visibleClient(clientId).officeId()
                : this.store.lead(leadId, this.officeScope.pattern()).orElseThrow(() -> CrmNotFoundException.lead(leadId)).officeId();
        final Long id = this.store.insertActivity(officeId, clientId, leadId, subject, description, dueDate, staffId, user.getId(),
                DateUtils.getLocalDateTimeOfTenant());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).withClientId(clientId)
                .withSubEntityId(leadId).withOfficeId(officeId).build();
    }

    public CommandProcessingResult updateActivity(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), ACTIVITY_PARAMS);
        if (command.parameterExists("clientId") || command.parameterExists("leadId")) {
            throw invalid("clientId", "an activity stays with its client or lead");
        }
        final AppUser user = this.context.authenticatedUser();
        final Long id = command.entityId();
        final LocalDate today = DateUtils.getBusinessLocalDate();
        final ActivityData before = this.store.activity(id, this.officeScope.pattern(), today)
                .orElseThrow(() -> CrmNotFoundException.activity(id));
        final String status = command.parameterExists("status") ? upper(command.stringValueOfParameterNamedAllowingNull("status"))
                : before.status();
        final String closingNote = trimmed(command.stringValueOfParameterNamedAllowingNull("closingNote"));
        final String problem = CrmRules.activityChangeProblem(before.status(), status, closingNote);
        if (problem != null) {
            throw new GeneralPlatformDomainRuleException("error.msg.crm.activity.change.invalid", problem, id);
        }
        final String subject = text(command, "subject", before.subject());
        final String description = text(command, "description", before.description());
        final LocalDate dueDate = command.parameterExists("dueDate") ? command.localDateValueOfParameterNamed("dueDate") : before.dueDate();
        final Long staffId = command.parameterExists("staffId") ? command.longValueOfParameterNamed("staffId") : before.staffId();
        final List<ApiParameterError> errors = new ArrayList<>();
        final DataValidatorBuilder validator = new DataValidatorBuilder(errors).resource("crmactivity");
        validator.reset().parameter("subject").value(subject).notBlank().notExceedingLengthOf(200);
        validator.reset().parameter("description").value(description).ignoreIfNull().notExceedingLengthOf(1000);
        validator.reset().parameter("closingNote").value(closingNote).ignoreIfNull().notExceedingLengthOf(500);
        validator.reset().parameter("dueDate").value(dueDate).notNull();
        if (command.parameterExists("dueDate") && dueDate != null && dueDate.isBefore(today)) {
            validator.reset().parameter("dueDate").failWithCode("in.past", "dueDate: today or later");
        }
        validator.throwValidationErrors();
        if (staffId != null && !staffId.equals(before.staffId())) {
            activeStaff(staffId);
        }
        final boolean closing = !CrmRules.OPEN.equals(status);
        final LocalDateTime now = DateUtils.getLocalDateTimeOfTenant();
        if (this.store.updateOpenActivity(id, subject, description, dueDate, staffId, status, closing ? closingNote : null,
                closing ? user.getId() : null, closing ? now : null, now) == 0) {
            throw new GeneralPlatformDomainRuleException("error.msg.crm.activity.change.invalid",
                    "The activity was closed by someone else just now.", id);
        }
        final Map<String, Object> changes = new LinkedHashMap<>();
        change(changes, "subject", before.subject(), subject);
        change(changes, "description", before.description(), description);
        change(changes, "dueDate", before.dueDate(), dueDate);
        change(changes, "staffId", before.staffId(), staffId);
        change(changes, "status", before.status(), status);
        if (closing) {
            changes.put("closingNote", closingNote);
        }
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).withOfficeId(before.officeId())
                .with(changes).build();
    }

    public List<ActivityData> activities(final ActivityFilter filter, final int limit, final int offset) {
        this.context.authenticatedUser().validateHasReadPermission("CRM");
        if (filter.status() != null && !Set.of(CrmRules.OPEN, CrmRules.DONE, CrmRules.CANCELLED).contains(filter.status())) {
            throw invalid("status", "OPEN, DONE or CANCELLED");
        }
        return this.store.activities(filter, this.officeScope.pattern(), DateUtils.getBusinessLocalDate(), limit, offset);
    }

    public ClientTimeline timeline(final Long clientId) {
        this.context.authenticatedUser().validateHasReadPermission("CRM");
        final PartyRef client = visibleClient(clientId);
        final String pattern = this.officeScope.pattern();
        return new ClientTimeline(client.id(), client.name(), this.store.leadsOfClient(clientId, pattern),
                this.store.interactions(clientId, null, pattern, 200, 0), this.store.activities(
                        new ActivityFilter(null, null, null, false, clientId, null), pattern, DateUtils.getBusinessLocalDate(), 200, 0));
    }

    // ---- helpers

    private PartyRef visibleOffice(final Long officeId) {
        return this.store.office(officeId).filter(office -> this.officeScope.sees(office.id()))
                .orElseThrow(() -> CrmNotFoundException.office(officeId));
    }

    private PartyRef visibleClient(final Long clientId) {
        return this.store.client(clientId).filter(client -> this.officeScope.sees(client.officeId()))
                .orElseThrow(() -> CrmNotFoundException.client(clientId));
    }

    private StaffRef activeStaff(final Long staffId) {
        final StaffRef staff = this.store.staff(staffId).filter(s -> this.officeScope.sees(s.officeId()))
                .orElseThrow(() -> CrmNotFoundException.staff(staffId));
        if (!staff.active()) {
            throw new GeneralPlatformDomainRuleException("error.msg.crm.staff.inactive", staff.name() + " is not an active staff member.",
                    staffId);
        }
        return staff;
    }

    private static void subjectOf(final DataValidatorBuilder validator, final Long clientId, final Long leadId) {
        if ((clientId == null) == (leadId == null)) {
            validator.reset().parameter("clientId").failWithCode("one.of", "clientId or leadId: exactly one");
        }
    }

    private static LocalDateTime dateTime(final String value, final LocalDateTime fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return LocalDateTime.parse(value.trim());
        } catch (final DateTimeParseException e) {
            throw new PlatformApiDataValidationException(
                    List.of(ApiParameterError.parameterError("validation.msg.crminteraction.occurredAt.invalid",
                            "occurredAt: yyyy-MM-ddTHH:mm in the bank's time zone", "occurredAt", value)),
                    e);
        }
    }

    private static String text(final JsonCommand command, final String name, final String stored) {
        return command.parameterExists(name) ? trimmed(command.stringValueOfParameterNamedAllowingNull(name)) : stored;
    }

    private static PlatformApiDataValidationException invalid(final String parameter, final String message) {
        return new PlatformApiDataValidationException(List.of(
                ApiParameterError.parameterError("validation.msg.crm." + parameter + ".invalid", parameter + ": " + message, parameter)));
    }

    private static String upper(final String value) {
        return value == null || value.isBlank() ? null : value.trim().toUpperCase(Locale.ROOT);
    }

    private static String trimmed(final String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
