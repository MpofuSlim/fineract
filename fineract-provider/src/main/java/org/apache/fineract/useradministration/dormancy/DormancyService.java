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
package org.apache.fineract.useradministration.dormancy;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.fineract.infrastructure.configuration.domain.GlobalConfigurationProperty;
import org.apache.fineract.infrastructure.configuration.service.GlobalConfigurationChangeCheck;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.security.access.AccessLogStore;
import org.apache.fineract.infrastructure.security.access.ClientAddress;
import org.apache.fineract.infrastructure.security.service.OfficeScope;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.useradministration.domain.AppUser;
import org.apache.fineract.useradministration.dormancy.UserActivityStore.Activity;
import org.apache.fineract.useradministration.dormancy.UserActivityStore.Candidate;
import org.apache.fineract.useradministration.dormancy.UserActivityStore.ReviewRow;
import org.apache.fineract.useradministration.dormancy.UserActivityStore.RoleRef;
import org.apache.fineract.useradministration.dormancy.UserActivityStore.Signoff;
import org.apache.fineract.useradministration.dormancy.UserActivityStore.UserRef;
import org.apache.fineract.useradministration.exception.UserNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Dormant staff accounts: the daily run that switches off accounts unused for the configured number of days, the
 * commands that reactivate one or exempt it, and the access review a manager signs off.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DormancyService implements GlobalConfigurationChangeCheck {

    private static final Type MAP = new TypeToken<Map<String, Object>>() {}.getType();
    private static final Set<String> NOTE = Set.of("note");
    private static final Set<String> REASON = Set.of("reason");
    private static final Set<String> SIGNOFF = Set.of("officeId", "note");
    private static final int SIGNOFF_LIST_LIMIT = 100;

    private final UserActivityStore store;
    private final DormantUsers dormantUsers;
    private final AccessLogStore accessLog;
    private final OfficeScope officeScope;
    private final PlatformSecurityContext context;
    private final FromJsonHelper fromJsonHelper;

    public static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    // ----- the daily run

    public record RunResult(int startedCounting, int switchedOff, int keptAsLastAdministrator) {
    }

    /**
     * Start counting for accounts seen for the first time, then, when dormancy is on, switch off every account unused
     * for the configured days, except one whose loss would leave nobody able to administer the system. No transaction:
     * each account is one guarded update.
     */
    public RunResult switchOffDormant(final LocalDateTime now) {
        final int started = this.store.startCounting(now);
        final UserActivityStore.Setting raw = this.store.setting();
        final DormancyRules.Setting setting = DormancyRules.setting(raw.enabled(), raw.value());
        if (!setting.enabled()) {
            return new RunResult(started, 0, 0);
        }
        final LocalDateTime cutoff = now.minusDays(setting.days());
        int switchedOff = 0;
        int kept = 0;
        for (final Candidate c : this.store.candidates(cutoff)) {
            final boolean administrator = this.store.holds(c.userId(), DormancyRules.ADMINISTRATOR);
            if (administrator
                    && DormancyRules.lastAdministrator(true, this.store.otherWorkingHolders(c.userId(), DormancyRules.ADMINISTRATOR))) {
                kept++;
                log.warn("Dormancy: {} is unused for {} days but is the last working administrator, so it stays on. Exempt it, or "
                        + "give another active account an administrator role.", c.username(), setting.days());
                continue;
            }
            if (this.store.markDormant(c.userId(), now, setting.days(), cutoff)) {
                switchedOff++;
                this.accessLog.record(AccessLogStore.USER_DORMANT, c.userId(), c.username(), null, null, "USER", String.valueOf(c.userId()),
                        "switched off after " + setting.days() + " days without use; last used "
                                + (c.lastUsedAt() == null ? "never (counted from " + c.countedFrom() + ")" : c.lastUsedAt().toString()));
            }
        }
        if (switchedOff > 0) {
            this.dormantUsers.invalidate();
        }
        return new RunResult(started, switchedOff, kept);
    }

    // ----- one account

    public record ActivityView(Long userId, String username, LocalDateTime lastUsedAt, String lastUsedIp, LocalDateTime lastSignInAt,
            LocalDateTime countedFrom, Long daysSinceUse, boolean dormant, LocalDateTime dormantSince, Integer dormantAfterDays,
            boolean exempt, String exemptReason, LocalDateTime exemptAt, LocalDateTime reactivatedAt, boolean dormancyEnabled,
            int dormancyDays, LocalDateTime switchesOffAfter) {
    }

    public ActivityView activity(final Long userId) {
        this.context.authenticatedUser().validateHasReadPermission("USER");
        final UserRef user = visibleUser(userId);
        final Activity a = this.store.activity(userId).orElse(null);
        final UserActivityStore.Setting raw = this.store.setting();
        final DormancyRules.Setting setting = DormancyRules.setting(raw.enabled(), raw.value());
        final LocalDateTime now = now();
        if (a == null) {
            return new ActivityView(user.id(), user.username(), null, null, null, null, null, false, null, null, false, null, null, null,
                    setting.enabled(), setting.days(), null);
        }
        final LocalDateTime from = latest(a.lastUsedAt(), a.countedFrom());
        final boolean counting = setting.enabled() && !a.exempt() && a.dormantSince() == null && from != null;
        return new ActivityView(user.id(), user.username(), a.lastUsedAt(), a.lastUsedIp(), a.lastSignInAt(), a.countedFrom(),
                DormancyRules.daysSince(a.lastUsedAt(), now), a.dormantSince() != null, a.dormantSince(), a.dormantAfterDays(), a.exempt(),
                a.exemptReason(), a.exemptAt(), a.reactivatedAt(), setting.enabled(), setting.days(),
                counting ? from.plusDays(setting.days()) : null);
    }

    /**
     * Switch a dormant account back on. Its count starts again now. Reactivating one that is not dormant changes
     * nothing.
     */
    public CommandProcessingResult reactivate(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), NOTE);
        final String note = limited(command, "note", 500, false);
        final UserRef user = visibleUser(command.entityId());
        final AppUser by = this.context.authenticatedUser();
        final LocalDateTime now = now();
        final Map<String, Object> changes = new LinkedHashMap<>();
        if (this.store.reactivate(user.id(), now, by.getId())) {
            changes.put("dormant", false);
            changes.put("countedFrom", now.toString());
            this.accessLog.record(AccessLogStore.USER_REACTIVATED, user.id(), user.username(), ClientAddress.ip(), null, "USER",
                    String.valueOf(user.id()), "reactivated by " + by.getUsername() + (note == null ? "" : ": " + note));
            invalidateAfterCommit();
        }
        return result(command, user, changes);
    }

    /** Keep an account out of dormancy, for a reason: a break-glass administrator, say. Never one's own. */
    public CommandProcessingResult exempt(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), REASON);
        final String reason = limited(command, "reason", 500, true);
        final UserRef user = visibleUser(command.entityId());
        final AppUser by = this.context.authenticatedUser();
        if (by.getId().equals(user.id())) {
            throw new GeneralPlatformDomainRuleException("error.msg.user.dormancy.exempt.self",
                    "Another administrator must exempt your account from dormancy.", user.id());
        }
        final LocalDateTime now = now();
        this.store.ensureRow(user.id(), now);
        final Activity before = this.store.activity(user.id()).orElseThrow();
        final Map<String, Object> changes = new LinkedHashMap<>();
        this.store.exempt(user.id(), reason, by.getId(), now);
        if (!before.exempt() || !reason.equals(before.exemptReason())) {
            changes.put("exempt", true);
            changes.put("exemptReason", reason);
        }
        if (before.dormantSince() != null) {
            // exempting stops future switch-offs; it does not undo one. Reactivate the account as well.
            changes.put("stillDormant", true);
        }
        return result(command, user, changes);
    }

    /** End an exemption. The count starts again now. Ending one that is not there changes nothing. */
    public CommandProcessingResult endExemption(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), NOTE);
        limited(command, "note", 500, false);
        final UserRef user = visibleUser(command.entityId());
        final Map<String, Object> changes = new LinkedHashMap<>();
        if (this.store.endExemption(user.id(), now())) {
            changes.put("exempt", false);
        }
        return result(command, user, changes);
    }

    // ----- the access review

    public record ReviewUser(Long id, String username, String firstname, String lastname, Long officeId, String officeName,
            List<String> roles, List<String> disabledRoles, long permissionCount, List<String> powerfulPermissions, boolean enabled,
            boolean locked, boolean dormant, LocalDateTime dormantSince, boolean dormancyExempt, String exemptReason,
            LocalDateTime lastUsedAt, LocalDateTime lastSignInAt, Long daysSinceUse, LocalDateTime countedFrom,
            LocalDate passwordLastChanged, boolean passwordNeverExpires, boolean addressRestricted, long liveApiKeys,
            List<String> attention) {
    }

    public record Summary(int users, int needingAttention, int superusers, int dormant, int locked, int disabled, int unused,
            int noRecordedUse, int dormancyExempt) {
    }

    public record Review(LocalDateTime asOf, Long officeId, String officeName, boolean dormancyEnabled, int unusedDays, String fingerprint,
            Summary summary, List<ReviewUser> users, Signoff lastSignoff) {
    }

    /** Every live account in the user's office or under it (or under officeId), with what a reviewer should look at. */
    public Review review(final Long officeId, final Long roleId, final boolean attentionOnly) {
        this.context.authenticatedUser().validateHasReadPermission("ACCESSREVIEW");
        return build(officeId, roleId, attentionOnly);
    }

    public List<Signoff> signoffs() {
        this.context.authenticatedUser().validateHasReadPermission("ACCESSREVIEW");
        return this.store.signoffs(this.officeScope.pattern(), SIGNOFF_LIST_LIMIT);
    }

    /** Record that the review of an office (the user's own when none is named) was checked, with its fingerprint. */
    public CommandProcessingResult signoff(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), SIGNOFF);
        final JsonObject o = command.parsedJson().getAsJsonObject();
        final List<ApiParameterError> errors = new ArrayList<>();
        Long officeId = null;
        if (o.has("officeId") && !o.get("officeId").isJsonNull()) {
            officeId = whole(o.get("officeId"));
            if (officeId == null) {
                errors.add(error("officeId", "invalid", "officeId: an office id.", null));
            }
        }
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
        final String note = limited(command, "note", 1000, false);
        final AppUser by = this.context.authenticatedUser();
        final Long office = officeId == null ? by.getOffice().getId() : officeId;
        if (!this.officeScope.sees(office)) {
            throw new GeneralPlatformDomainRuleException("error.msg.office.id.invalid",
                    "Office with identifier " + office + " does not exist", office);
        }
        final Review review = build(office, null, false);
        final Long id = this.store.insertSignoff(new Signoff(null, now(), by.getId(), by.getUsername(), office, review.officeName(),
                review.summary().users(), review.summary().needingAttention(), review.summary().superusers(), review.summary().dormant(),
                review.fingerprint(), note));
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("officeId", office);
        changes.put("fingerprint", review.fingerprint());
        changes.put("userCount", review.summary().users());
        changes.put("needingAttention", review.summary().needingAttention());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).withOfficeId(office).with(changes)
                .build();
    }

    private Review build(final Long officeId, final Long roleId, final boolean attentionOnly) {
        final String pattern = this.officeScope.pattern();
        if (officeId != null && !this.officeScope.sees(officeId)) {
            throw new GeneralPlatformDomainRuleException("error.msg.office.id.invalid",
                    "Office with identifier " + officeId + " does not exist", officeId);
        }
        final LocalDateTime now = now();
        final UserActivityStore.Setting raw = this.store.setting();
        final DormancyRules.Setting setting = DormancyRules.setting(raw.enabled(), raw.value());
        final Map<Long, List<RoleRef>> roles = this.store.roles(pattern);
        final Map<Long, Long> counts = this.store.permissionCounts(pattern);
        final Map<Long, List<String>> powerful = this.store.powerful(pattern, DormancyRules.POWERFUL);
        final List<ReviewUser> users = new ArrayList<>();
        final List<String> lines = new ArrayList<>();
        int attention = 0;
        int superusers = 0;
        int dormant = 0;
        int locked = 0;
        int disabled = 0;
        int unused = 0;
        int noUse = 0;
        int exempt = 0;
        for (final ReviewRow r : this.store.reviewRows(pattern, officeId, roleId, now)) {
            final List<RoleRef> held = roles.getOrDefault(r.id(), List.of());
            final List<String> active = held.stream().filter(x -> !x.disabled()).map(RoleRef::name).toList();
            final List<String> off = held.stream().filter(RoleRef::disabled).map(RoleRef::name).toList();
            final List<String> strong = DormancyRules.POWERFUL.stream().filter(powerful.getOrDefault(r.id(), List.of())::contains).toList();
            final Long days = DormancyRules.daysSince(r.lastUsedAt(), now);
            final List<String> flags = DormancyRules.attention(new DormancyRules.Facts(r.enabled(), r.locked(), r.dormantSince() != null,
                    r.exempt(), r.passwordNeverExpires(), strong, days, r.lastUsedAt() != null), setting.days());
            final long permissionCount = counts.getOrDefault(r.id(), 0L);
            lines.add(r.id() + "|" + r.username() + "|" + r.officeId() + "|" + r.enabled() + "|" + r.locked() + "|"
                    + (r.dormantSince() != null) + "|" + r.exempt() + "|" + String.join(",", active.stream().sorted().toList()) + "|"
                    + String.join(",", off.stream().sorted().toList()) + "|" + String.join(",", strong) + "|" + permissionCount + "|"
                    + r.addressRules() + "|" + r.liveApiKeys());
            if (!flags.isEmpty()) {
                attention++;
            }
            superusers += flags.contains(DormancyRules.SUPERUSER) ? 1 : 0;
            dormant += flags.contains(DormancyRules.DORMANT) ? 1 : 0;
            locked += flags.contains(DormancyRules.LOCKED) ? 1 : 0;
            disabled += flags.contains(DormancyRules.DISABLED) ? 1 : 0;
            unused += flags.contains(DormancyRules.UNUSED) ? 1 : 0;
            noUse += flags.contains(DormancyRules.NO_RECORDED_USE) ? 1 : 0;
            exempt += flags.contains(DormancyRules.DORMANCY_EXEMPT) ? 1 : 0;
            if (attentionOnly && flags.isEmpty()) {
                continue;
            }
            users.add(new ReviewUser(r.id(), r.username(), r.firstname(), r.lastname(), r.officeId(), r.officeName(), active, off,
                    permissionCount, strong, r.enabled(), r.locked(), r.dormantSince() != null, r.dormantSince(), r.exempt(),
                    r.exemptReason(), r.lastUsedAt(), r.lastSignInAt(), days, r.countedFrom(), r.passwordLastChanged(),
                    r.passwordNeverExpires(), r.addressRules() > 0, r.liveApiKeys(), flags));
        }
        final Long office = officeId == null ? this.context.authenticatedUser().getOffice().getId() : officeId;
        final String name = this.store.officeName(office).orElse(null);
        final Signoff last = this.store.signoffs(pattern, SIGNOFF_LIST_LIMIT).stream().filter(s -> s.officeId().equals(office)).findFirst()
                .orElse(null);
        final int total = lines.size();
        return new Review(now, office, name, setting.enabled(), setting.days(), DormancyRules.fingerprint(lines),
                new Summary(total, attention, superusers, dormant, locked, disabled, unused, noUse, exempt), users, last);
    }

    /** The review as CSV, one row per account, for a spreadsheet. */
    public String reviewCsv(final Long officeId, final Long roleId, final boolean attentionOnly) {
        final Review review = review(officeId, roleId, attentionOnly);
        final StringBuilder out = new StringBuilder("id,username,firstname,lastname,office,roles,disabledRoles,permissionCount,"
                + "powerfulPermissions,enabled,locked,dormant,dormancyExempt,lastUsedAt,lastSignInAt,daysSinceUse,passwordLastChanged,"
                + "passwordNeverExpires,addressRestricted,liveApiKeys,attention\n");
        for (final ReviewUser u : review.users()) {
            out.append(u.id()).append(',').append(csv(u.username())).append(',').append(csv(u.firstname())).append(',')
                    .append(csv(u.lastname())).append(',').append(csv(u.officeName())).append(',').append(csv(String.join("; ", u.roles())))
                    .append(',').append(csv(String.join("; ", u.disabledRoles()))).append(',').append(u.permissionCount()).append(',')
                    .append(csv(String.join("; ", u.powerfulPermissions()))).append(',').append(u.enabled()).append(',').append(u.locked())
                    .append(',').append(u.dormant()).append(',').append(u.dormancyExempt()).append(',').append(text(u.lastUsedAt()))
                    .append(',').append(text(u.lastSignInAt())).append(',').append(u.daysSinceUse() == null ? "" : u.daysSinceUse())
                    .append(',').append(u.passwordLastChanged() == null ? "" : u.passwordLastChanged()).append(',')
                    .append(u.passwordNeverExpires()).append(',').append(u.addressRestricted()).append(',').append(u.liveApiKeys())
                    .append(',').append(csv(String.join("; ", u.attention()))).append('\n');
        }
        return out.toString();
    }

    // ----- the configuration

    @Override
    public void check(final GlobalConfigurationProperty property) {
        if (!DormancyRules.CONFIG.equals(property.getName())) {
            return;
        }
        if (property.isEnabled()) {
            final String problem = DormancyRules.valueProblem(property.getValue());
            if (problem != null) {
                throw new GeneralPlatformDomainRuleException("error.msg.user.dormancy.days.invalid", problem, property.getValue());
            }
        }
    }

    // -----

    private UserRef visibleUser(final Long userId) {
        final UserRef user = this.store.user(userId).orElseThrow(() -> new UserNotFoundException(userId));
        if (user.deleted() || !this.officeScope.sees(user.officeId())) {
            throw new UserNotFoundException(userId);
        }
        return user;
    }

    private String limited(final JsonCommand command, final String name, final int max, final boolean required) {
        final JsonObject o = command.parsedJson() == null || !command.parsedJson().isJsonObject() ? new JsonObject()
                : command.parsedJson().getAsJsonObject();
        final JsonElement e = o.get(name);
        final String value = e == null || e.isJsonNull() || !e.isJsonPrimitive() ? null : e.getAsString().trim();
        final List<ApiParameterError> errors = new ArrayList<>();
        if (required && (value == null || value.isEmpty())) {
            errors.add(error(name, "required", name + ": why, at most " + max + " characters.", null));
        } else if (value != null && value.length() > max) {
            errors.add(error(name, "too.long", name + ": at most " + max + " characters.", null));
        }
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
        return value == null || value.isEmpty() ? null : value;
    }

    private void invalidateAfterCommit() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {

                @Override
                public void afterCommit() {
                    DormancyService.this.dormantUsers.invalidate();
                }
            });
        } else {
            this.dormantUsers.invalidate();
        }
    }

    private static CommandProcessingResult result(final JsonCommand command, final UserRef user, final Map<String, Object> changes) {
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(user.id()).withOfficeId(user.officeId())
                .with(changes).build();
    }

    private static ApiParameterError error(final String parameter, final String reason, final String message, final Object value) {
        return ApiParameterError.parameterError("validation.msg.user.dormancy." + parameter + "." + reason, message, parameter, value);
    }

    private static Long whole(final JsonElement e) {
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) {
            return null;
        }
        try {
            return Long.valueOf(e.getAsString().trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static LocalDateTime latest(final LocalDateTime a, final LocalDateTime b) {
        if (a == null) {
            return b;
        }
        return b == null || a.isAfter(b) ? a : b;
    }

    private static String text(final Object value) {
        return value == null ? "" : value.toString();
    }

    private static String csv(final String value) {
        if (value == null) {
            return "";
        }
        final String v = value.startsWith("=") || value.startsWith("+") || value.startsWith("-") || value.startsWith("@") ? "'" + value
                : value;
        return v.contains(",") || v.contains("\"") || v.contains("\n") ? "\"" + v.replace("\"", "\"\"") + "\"" : v;
    }
}
