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
package org.apache.fineract.infrastructure.security.alert;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;
import jakarta.annotation.PreDestroy;
import java.lang.reflect.Type;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.extern.slf4j.Slf4j;
import org.apache.fineract.infrastructure.configuration.domain.GlobalConfigurationProperty;
import org.apache.fineract.infrastructure.configuration.service.GlobalConfigurationChangeCheck;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.domain.EmailDetail;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.core.service.PlatformEmailService;
import org.apache.fineract.infrastructure.security.alert.SecurityAlertRules.AccessFact;
import org.apache.fineract.infrastructure.security.alert.SecurityAlertRules.Alert;
import org.apache.fineract.infrastructure.security.alert.SecurityAlertRules.CommandFact;
import org.apache.fineract.infrastructure.security.alert.SecurityAlertRules.WorkingHours;
import org.apache.fineract.infrastructure.security.alert.SecurityAlertStore.Recipient;
import org.apache.fineract.infrastructure.security.alert.SecurityAlertStore.SealCheck;
import org.apache.fineract.infrastructure.security.alert.SecurityAlertStore.Stored;
import org.apache.fineract.infrastructure.security.seal.AuditSource;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.useradministration.domain.AppUser;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Raises security alerts from what Fineract already records, keeps them until someone acknowledges them, and emails the
 * HIGH and MEDIUM ones to the users whose roles grant RECEIVE_SECURITYALERT.
 *
 * <p>
 * Each source is read from a watermark, a batch per transaction holding that source's watermark row, so two instances
 * never read the same rows at once; an alert is kept once per (source, row, kind) whatever happens. A watermark never
 * moves past a row that may still change (a command waiting for approval) nor one made in the last two minutes (a lower
 * id may still be committing); rows above it are read again and raise nothing new.
 */
@Slf4j
@Service
public class SecurityAlertService implements GlobalConfigurationChangeCheck {

    static final int BATCH = 500;
    static final Duration RUN_BUDGET = Duration.ofSeconds(50);
    static final int MAX_ATTEMPTS = 5;
    static final Duration NOTIFY_WINDOW = Duration.ofDays(2);
    static final Duration SCANNER_STALE = Duration.ofMinutes(10);
    private static final int EMAIL_MAX = 50;
    private static final int LIST_MAX = 200;
    private static final Type MAP = new TypeToken<Map<String, Object>>() {}.getType();
    private static final Set<String> NOTE = Set.of("note");
    /**
     * Fineract's mail sender sets no timeouts: a send that takes longer is abandoned, and no other starts until it
     * ends.
     */
    static final Duration SEND_TIMEOUT = Duration.ofSeconds(30);

    private final AtomicInteger sending = new AtomicInteger();
    private final ExecutorService sender = Executors.newCachedThreadPool(r -> {
        final Thread t = new Thread(r, "security-alert-mail");
        t.setDaemon(true);
        return t;
    });

    private final SecurityAlertStore store;
    private final JdbcTemplate jdbcTemplate;
    private final PlatformTransactionManager transactionManager;
    private final PlatformSecurityContext context;
    private final FromJsonHelper fromJsonHelper;
    private final ObjectProvider<PlatformEmailService> email;
    private final SecurityAlertMetrics metrics;

    public SecurityAlertService(final SecurityAlertStore store, final JdbcTemplate jdbcTemplate,
            final PlatformTransactionManager transactionManager, final PlatformSecurityContext context, final FromJsonHelper fromJsonHelper,
            final ObjectProvider<PlatformEmailService> email, final SecurityAlertMetrics metrics) {
        this.store = store;
        this.jdbcTemplate = jdbcTemplate;
        this.transactionManager = transactionManager;
        this.context = context;
        this.fromJsonHelper = fromJsonHelper;
        this.email = email;
        this.metrics = metrics;
    }

    public static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    // ----- scanning

    /** Read every source as far as it is safe to, for at most the run budget. Returns how many alerts were raised. */
    public int scan(final LocalDateTime start) {
        final TransactionTemplate tx = new TransactionTemplate(this.transactionManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        final WorkingHours hours = workingHours();
        final ZoneId zone = zone();
        int raised = 0;
        for (final String source : List.of(SecurityAlertRules.COMMAND, SecurityAlertRules.ACCESS, SecurityAlertRules.SEALCHECK)) {
            while (true) {
                final Batch b = tx.execute(status -> scanBatch(source, now(), hours, zone));
                if (b == null) {
                    break;
                }
                raised += b.raised();
                // a full batch held back by recent rows would only be read again: wait for the next run
                if (b.read() < BATCH || !b.moved() || Duration.between(start, now()).compareTo(RUN_BUDGET) > 0) {
                    break;
                }
            }
        }
        return raised;
    }

    record Batch(int read, int raised, boolean moved) {
    }

    Batch scanBatch(final String source, final LocalDateTime now, final WorkingHours hours, final ZoneId zone) {
        final long from = this.store.lockWatermark(source);
        int raised = 0;
        long next = from;
        int read;
        switch (source) {
            case SecurityAlertRules.COMMAND -> {
                final List<CommandFact> rows = this.store.commands(from, now, BATCH);
                read = rows.size();
                for (final CommandFact c : rows) {
                    final Optional<Alert> alert = SecurityAlertRules.forCommand(c, hours, zone);
                    if (alert.isPresent() && keep(alert.get(), source, c.id(), SecurityAlertStore.utc(c.madeAt()), c.makerId(), c.maker(),
                            c.officeId(), now)) {
                        raised++;
                    }
                }
                next = rows.isEmpty() ? from : rows.get(rows.size() - 1).id() + 1;
                next = capped(next, this.store.lowestPendingCommand(from, now));
                next = capped(next, this.store.lowestRecent(AuditSource.COMMAND, from, now));
            }
            case SecurityAlertRules.ACCESS -> {
                final LocalDateTime cutoff = (LocalDateTime) AuditSource.ACCESS.finalCutoff(now);
                final List<AccessFact> rows = this.store.access(from, cutoff, BATCH);
                read = rows.size();
                for (final AccessFact a : rows) {
                    final Optional<Alert> alert = SecurityAlertRules.forAccess(a, hours, zone);
                    if (alert.isPresent() && keep(alert.get(), source, a.id(), SecurityAlertStore.utc(a.occurredAt()), a.userId(),
                            a.username(), null, now)) {
                        raised++;
                    }
                }
                // past every row of any kind written before the cutoff, unless this batch was full
                next = read == BATCH ? rows.get(rows.size() - 1).id() + 1
                        : this.store.lastFinalAccess(from, cutoff).map(id -> id + 1).orElse(from);
                next = capped(next, this.store.lowestPendingAccess(from, cutoff));
            }
            default -> {
                final List<SealCheck> rows = this.store.failedSealChecks(from, BATCH);
                read = rows.size();
                for (final SealCheck s : rows) {
                    final Alert alert = SecurityAlertRules.forSealCheck(s.firstProblem(), s.chainBreaks(), s.changed(), s.deleted(),
                            s.unknownKey(), s.unsealed(), s.headOk());
                    if (keep(alert, source, s.id(), s.checkedAt(), null, null, null, now)) {
                        raised++;
                    }
                }
                next = read == BATCH ? rows.get(rows.size() - 1).id() + 1 : this.store.lastSealCheck(from).map(id -> id + 1).orElse(from);
            }
        }
        this.store.setWatermark(source, Math.max(next, from), now);
        return new Batch(read, raised, next > from);
    }

    private boolean keep(final Alert alert, final String source, final long sourceId, final LocalDateTime occurredAt, final Long actorId,
            final String actor, final Long officeId, final LocalDateTime now) {
        if (!this.store.insert(alert, source, sourceId, occurredAt, actorId, actor, officeId, now)) {
            return false;
        }
        this.metrics.raised(alert.kind(), alert.severity());
        if (SecurityAlertRules.HIGH.equals(alert.severity())) {
            log.warn("Security alert {} {}: {} ({})", alert.severity(), alert.kind(), alert.subject(), alert.detail());
        } else {
            log.info("Security alert {} {}: {} ({})", alert.severity(), alert.kind(), alert.subject(), alert.detail());
        }
        return true;
    }

    private static long capped(final long next, final Optional<Long> cap) {
        return cap.isPresent() && cap.get() < next ? cap.get() : next;
    }

    // ----- notifying

    public record NotifyResult(int recipients, int alerts, int sent, int failed) {
    }

    /**
     * Email the HIGH and MEDIUM alerts not sent yet (raised in the last two days, at most five tries each) to every
     * recipient, one message per recipient. Sent outside any transaction; never throws.
     */
    public NotifyResult notifyPending(final LocalDateTime now) {
        try {
            final List<Stored> alerts = this.store.toNotify(now.minus(NOTIFY_WINDOW), MAX_ATTEMPTS, EMAIL_MAX);
            if (alerts.isEmpty()) {
                return new NotifyResult(0, 0, 0, 0);
            }
            final List<Recipient> recipients = this.store.recipients();
            final PlatformEmailService mail = this.email.getIfAvailable();
            if (recipients.isEmpty() || mail == null) {
                // nothing is marked: they go out once someone is set to receive them
                return new NotifyResult(recipients.size(), alerts.size(), 0, 0);
            }
            if (this.sending.get() > 0) {
                log.warn("Security alerts: an earlier email is still being sent; emailing waits for it");
                return new NotifyResult(recipients.size(), alerts.size(), 0, 0);
            }
            final String subject = subject(alerts);
            final String body = body(alerts);
            int sent = 0;
            int failed = 0;
            for (final Recipient r : recipients) {
                final EmailDetail detail = new EmailDetail(subject, body, r.email(), r.name() == null ? r.username() : r.name());
                this.sending.incrementAndGet();
                final Future<?> f = this.sender.submit(() -> {
                    try {
                        mail.sendDefinedEmail(detail);
                    } finally {
                        this.sending.decrementAndGet();
                    }
                });
                try {
                    f.get(SEND_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
                    sent++;
                } catch (TimeoutException e) {
                    failed++;
                    log.warn("Security alerts: email to user {} took more than {}s; the mail server is not answering", r.username(),
                            SEND_TIMEOUT.toSeconds());
                    break;
                } catch (ExecutionException e) {
                    failed++;
                    log.warn("Security alerts: email to user {} failed: {}", r.username(),
                            e.getCause() == null ? e.getMessage() : e.getCause().getMessage());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    failed++;
                    break;
                }
            }
            final List<Long> ids = alerts.stream().map(Stored::id).toList();
            if (sent > 0) {
                this.store.markNotified(ids, now);
            } else {
                this.store.countAttempt(ids);
            }
            this.metrics.emailed(sent, failed);
            return new NotifyResult(recipients.size(), alerts.size(), sent, failed);
        } catch (RuntimeException e) {
            log.warn("Security alerts: notifying failed", e);
            return new NotifyResult(0, 0, 0, 0);
        }
    }

    @PreDestroy
    void stop() {
        this.sender.shutdownNow();
    }

    static String subject(final List<Stored> alerts) {
        final long high = alerts.stream().filter(a -> SecurityAlertRules.HIGH.equals(a.severity())).count();
        return "Security alerts: " + alerts.size() + " new" + (high > 0 ? ", " + high + " HIGH" : "");
    }

    static String body(final List<Stored> alerts) {
        final StringBuilder b = new StringBuilder("New security alerts on the core banking system. Review and acknowledge them in the "
                + "console (Security alerts). This message lists at most " + EMAIL_MAX + ".\n\n");
        for (final Stored a : alerts) {
            b.append(a.severity()).append("  ").append(a.kind()).append("  #").append(a.id()).append('\n');
            b.append("  ").append(a.subject() == null ? "" : a.subject()).append('\n');
            if (a.detail() != null) {
                b.append("  ").append(a.detail()).append('\n');
            }
            b.append("  at ").append(a.occurredAt() == null ? a.raisedAt() : a.occurredAt()).append(" UTC\n\n");
        }
        return b.toString();
    }

    // ----- reading

    public SecurityAlertStore.Page list(final String status, final String severity, final String kind, final LocalDate fromDate,
            final LocalDate toDate, final Integer offset, final Integer limit) {
        this.context.authenticatedUser().validateHasReadPermission("SECURITYALERT");
        final List<ApiParameterError> errors = new ArrayList<>();
        final String s = status == null ? "open" : status.trim().toLowerCase(Locale.ROOT);
        if (!List.of("open", "acknowledged", "all").contains(s)) {
            errors.add(error("status", "invalid", "status: open, acknowledged or all.", status));
        }
        final String sev = severity == null ? null : severity.trim().toUpperCase(Locale.ROOT);
        if (sev != null && !SecurityAlertRules.SEVERITIES.contains(sev)) {
            errors.add(error("severity", "invalid", "severity: HIGH, MEDIUM or LOW.", severity));
        }
        final int lim = limit == null ? 50 : limit;
        if (lim < 1 || lim > LIST_MAX) {
            errors.add(error("limit", "invalid", "limit: 1 to " + LIST_MAX + ".", limit));
        }
        final int off = offset == null ? 0 : offset;
        if (off < 0) {
            errors.add(error("offset", "invalid", "offset: 0 or more.", offset));
        }
        if (fromDate != null && toDate != null && toDate.isBefore(fromDate)) {
            errors.add(error("toDate", "before.fromDate", "toDate must not be before fromDate.", toDate));
        }
        if (!errors.isEmpty()) {
            throw new PlatformApiDataValidationException(errors);
        }
        return this.store.search(s, sev, kind == null || kind.isBlank() ? null : kind.trim().toUpperCase(Locale.ROOT), fromDate, toDate,
                off, lim);
    }

    public Stored get(final Long id) {
        this.context.authenticatedUser().validateHasReadPermission("SECURITYALERT");
        return this.store.get(id).orElseThrow(() -> new SecurityAlertNotFoundException(id));
    }

    public record Summary(Map<String, Long> open, LocalDateTime scannedAt, boolean scannerStale, int recipients, long awaitingEmail,
            boolean workingHoursOn, String workingHours) {
    }

    public Summary summary() {
        this.context.authenticatedUser().validateHasReadPermission("SECURITYALERT");
        final LocalDateTime now = now();
        final Optional<LocalDateTime> scanned = this.store.oldestRun();
        final boolean stale = scanned.isEmpty() || scanned.get().isBefore(now.minus(SCANNER_STALE));
        final Map<String, Object> hours = hoursSetting();
        return new Summary(this.store.openBySeverity(), scanned.orElse(null), stale, this.store.recipients().size(),
                this.store.countToNotify(now.minus(NOTIFY_WINDOW), MAX_ATTEMPTS), Boolean.TRUE.equals(hours.get("enabled")),
                (String) hours.get("value"));
    }

    // ----- acknowledging

    public CommandProcessingResult acknowledge(final JsonCommand command) {
        this.fromJsonHelper.checkForUnsupportedParameters(MAP, command.json(), NOTE);
        final String note = note(command);
        final Stored alert = this.store.get(command.entityId()).orElseThrow(() -> new SecurityAlertNotFoundException(command.entityId()));
        final AppUser by = this.context.authenticatedUser();
        if (alert.actorId() != null && alert.actorId().equals(by.getId())) {
            throw new GeneralPlatformDomainRuleException("error.msg.security.alert.acknowledge.own",
                    "Another person must acknowledge an alert about your own action.", alert.id());
        }
        final Map<String, Object> changes = new LinkedHashMap<>();
        final LocalDateTime now = now();
        if (this.store.acknowledge(alert.id(), now, by.getId(), by.getUsername(), note)) {
            changes.put("acknowledgedAt", now.toString());
            changes.put("acknowledgedBy", by.getUsername());
            if (note != null) {
                changes.put("note", note);
            }
        }
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(alert.id()).with(changes).build();
    }

    private String note(final JsonCommand command) {
        final JsonObject o = command.parsedJson() == null || !command.parsedJson().isJsonObject() ? new JsonObject()
                : command.parsedJson().getAsJsonObject();
        final JsonElement e = o.get("note");
        final String value = e == null || e.isJsonNull() || !e.isJsonPrimitive() ? null : e.getAsString().trim();
        if (value != null && value.length() > 500) {
            throw new PlatformApiDataValidationException(List.of(error("note", "too.long", "note: at most 500 characters.", null)));
        }
        return value == null || value.isEmpty() ? null : value;
    }

    // ----- the working-hours setting

    @Override
    public void check(final GlobalConfigurationProperty property) {
        if (!SecurityAlertRules.WORKING_HOURS_CONFIG.equals(property.getName()) || !property.isEnabled()) {
            return;
        }
        if (SecurityAlertRules.parseHours(property.getStringValue()) == null) {
            throw new GeneralPlatformDomainRuleException("error.msg.security.alert.working.hours.invalid",
                    "Working hours must look like MON-FRI 07:00-18:00 (days, then start and end time, the end after the start).",
                    property.getStringValue());
        }
    }

    WorkingHours workingHours() {
        final Map<String, Object> s = hoursSetting();
        return Boolean.TRUE.equals(s.get("enabled")) ? SecurityAlertRules.parseHours((String) s.get("value")) : null;
    }

    private Map<String, Object> hoursSetting() {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("enabled", false);
        out.put("value", SecurityAlertRules.DEFAULT_WORKING_HOURS);
        this.jdbcTemplate.query("select enabled, string_value from c_configuration where name = ?", rs -> {
            out.put("enabled", rs.getBoolean("enabled"));
            out.put("value", rs.getString("string_value"));
        }, SecurityAlertRules.WORKING_HOURS_CONFIG);
        return out;
    }

    private static ZoneId zone() {
        try {
            return DateUtils.getDateTimeZoneOfTenant();
        } catch (RuntimeException e) {
            return ZoneOffset.UTC;
        }
    }

    private static ApiParameterError error(final String parameter, final String reason, final String message, final Object value) {
        return ApiParameterError.parameterError("validation.msg.security.alert." + parameter + "." + reason, message, parameter, value);
    }
}
