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
package org.apache.fineract.portfolio.aml;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.apache.fineract.portfolio.aml.AmlStore.Hit;
import org.apache.fineract.portfolio.aml.AmlStore.Rule;
import org.apache.fineract.portfolio.aml.AmlStore.Txn;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs the enabled rules over new transactions and keeps what they find as cases.
 *
 * <p>
 * Two watermarks over savings transactions: TXN for the rules that judge a transaction when it happens (structuring,
 * dormant reactivation, income mismatch) and RAPID for rapid movement, which judges a deposit only once its window has
 * passed. Neither passes a transaction made in the last two minutes (a lower id may still be committing), nor one
 * inside the rapid window; rows above a watermark are read again and raise nothing twice, because a hit is kept once
 * per rule and transaction. A rule switched on judges transactions from then on, never history.
 *
 * <p>
 * Every hit for the same rule and subject (a client, or a shared mobile or ID number) joins the case that is still
 * live; only once that case is closed or escalated does a new hit open another.
 */
@Slf4j
@Service
public class AmlMonitoringService {

    static final int BATCH = 500;
    static final Duration LAG = Duration.ofMinutes(2);
    static final Duration RUN_BUDGET = Duration.ofSeconds(50);
    static final String TXN = "TXN";
    static final String RAPID = "RAPID";
    static final String IDENTITY = "IDENTITY";

    private final AmlStore store;
    private final PlatformTransactionManager transactionManager;

    public AmlMonitoringService(final AmlStore store, final PlatformTransactionManager transactionManager) {
        this.store = store;
        this.transactionManager = transactionManager;
    }

    public static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    public record RunResult(int read, int hits) {
    }

    /** Read both transaction watermarks as far as is safe, for at most the run budget. */
    public RunResult scan(final LocalDateTime start) {
        final TransactionTemplate tx = new TransactionTemplate(this.transactionManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        int read = 0;
        int hits = 0;
        for (final String source : List.of(TXN, RAPID)) {
            while (true) {
                final Batch b = tx.execute(status -> batch(source, now()));
                if (b == null) {
                    break;
                }
                read += b.read();
                hits += b.hits();
                if (b.read() < BATCH || !b.moved() || Duration.between(start, now()).compareTo(RUN_BUDGET) > 0) {
                    break;
                }
            }
        }
        return new RunResult(read, hits);
    }

    record Batch(int read, int hits, boolean moved) {
    }

    Batch batch(final String source, final LocalDateTime now) {
        final long from = this.store.lockWatermark(source);
        final List<Rule> rules = this.store.enabledRules();
        final Map<String, Rule> rapid = byCurrency(rules, AmlRules.RAPID_MOVEMENT);
        int maxWindow = 0;
        for (final Rule r : rapid.values()) {
            maxWindow = Math.max(maxWindow, AmlRules.rapidMovement(AmlRules.parse(r.code(), r.settings())).windowMinutes());
        }
        // rapid movement judges a deposit once its window has passed; the other rules as soon as it is safely committed
        final OffsetDateTime cutoff = now.minus(LAG).minusMinutes(RAPID.equals(source) ? maxWindow : 0).atOffset(ZoneOffset.UTC);
        final List<Txn> txns = this.store.txns(from, cutoff, BATCH);
        int hits = 0;
        if (RAPID.equals(source)) {
            for (final Txn t : txns) {
                final Rule r = rapid.get(t.currency());
                if (r != null) {
                    hits += rapidMovement(r, t, now);
                }
            }
        } else {
            final Map<String, Rule> structuring = byCurrency(rules, AmlRules.STRUCTURING);
            final Map<String, Rule> dormant = byCurrency(rules, AmlRules.DORMANT_REACTIVATION);
            final Map<String, Rule> income = byCurrency(rules, AmlRules.INCOME_MISMATCH);
            for (final Txn t : txns) {
                if (structuring.containsKey(t.currency())) {
                    hits += structuring(structuring.get(t.currency()), t, now);
                }
                if (dormant.containsKey(t.currency())) {
                    hits += dormant(dormant.get(t.currency()), t, now);
                }
                if (income.containsKey(t.currency())) {
                    hits += income(income.get(t.currency()), t, now);
                }
            }
        }
        long next = txns.size() == BATCH ? txns.get(txns.size() - 1).id() + 1
                : this.store.lastBefore(from, cutoff).map(id -> id + 1).orElse(from);
        final Optional<Long> committing = this.store.firstFrom(from, cutoff);
        if (committing.isPresent() && committing.get() < next) {
            next = committing.get();
        }
        next = Math.max(next, from);
        this.store.setWatermark(source, next, now);
        return new Batch(txns.size(), hits, next > from);
    }

    private static Map<String, Rule> byCurrency(final List<Rule> rules, final String code) {
        final Map<String, Rule> out = new LinkedHashMap<>();
        for (final Rule r : rules) {
            if (code.equals(r.code()) && r.currency() != null) {
                out.put(r.currency(), r);
            }
        }
        return out;
    }

    // ----- the checks

    int structuring(final Rule r, final Txn t, final LocalDateTime now) {
        final AmlRules.Structuring s = AmlRules.structuring(AmlRules.parse(r.code(), r.settings()));
        if (t.type() != AmlStore.DEPOSIT || !s.inBand(t.amount()) || (s.cashOnly() && !t.cash())) {
            return 0;
        }
        final Object[] band = this.store.depositsInBand(t.clientId(), t.currency(), t.date().minusDays(s.windowDays() - 1L), t.date(),
                s.bandFloor(), s.threshold(), s.cashOnly());
        final long count = (Long) band[0];
        final BigDecimal total = (BigDecimal) band[1];
        if (!s.hit(count, total)) {
            return 0;
        }
        return record(r, t, "client:" + t.clientId(), "client " + t.clientId(),
                count + " " + (s.cashOnly() ? "cash " : "") + "deposits of " + s.bandFloor().stripTrailingZeros().toPlainString()
                        + " to under " + s.threshold().stripTrailingZeros().toPlainString() + " " + t.currency() + " in " + s.windowDays()
                        + " days, together " + total.stripTrailingZeros().toPlainString(),
                "deposit " + t.amount().stripTrailingZeros().toPlainString() + " " + t.currency() + (t.cash() ? " cash" : ""), now);
    }

    int rapidMovement(final Rule r, final Txn t, final LocalDateTime now) {
        final AmlRules.RapidMovement s = AmlRules.rapidMovement(AmlRules.parse(r.code(), r.settings()));
        if (t.type() != AmlStore.DEPOSIT || t.amount().compareTo(s.minInflow()) < 0 || t.createdAt() == null) {
            return 0;
        }
        final List<Object[]> out = this.store.withdrawalsBetween(t.accountId(), t.createdAt(),
                t.createdAt().plusMinutes(s.windowMinutes()));
        BigDecimal outflow = BigDecimal.ZERO;
        final Set<Object> destinations = new HashSet<>();
        for (final Object[] w : out) {
            outflow = outflow.add((BigDecimal) w[1]);
            destinations.add(w[2] == null ? "cash" : w[2]);
        }
        if (!s.hit(t.amount(), outflow, destinations.size())) {
            return 0;
        }
        return record(r, t, "client:" + t.clientId(), "client " + t.clientId(),
                "money in and out within " + s.windowMinutes() + " minutes to " + s.minCounterparties() + " or more destinations",
                t.amount().stripTrailingZeros().toPlainString() + " " + t.currency() + " in, "
                        + outflow.stripTrailingZeros().toPlainString() + " out (" + s.percentOut(t.amount(), outflow) + "%) within "
                        + s.windowMinutes() + " minutes to " + destinations.size() + " destination(s)",
                now);
    }

    int dormant(final Rule r, final Txn t, final LocalDateTime now) {
        final AmlRules.DormantReactivation s = AmlRules.dormantReactivation(AmlRules.parse(r.code(), r.settings()));
        if (t.amount().compareTo(s.minAmount()) < 0) {
            return 0;
        }
        final Optional<java.time.LocalDate> last = this.store.lastActivityBefore(t.accountId(), t.id());
        if (last.isEmpty() || !s.hit(last.get(), t.date(), t.amount())) {
            return 0;
        }
        final long days = java.time.temporal.ChronoUnit.DAYS.between(last.get(), t.date());
        return record(r, t, "client:" + t.clientId(), "client " + t.clientId(),
                "a large movement on an account quiet for " + s.dormantDays() + " days or more",
                (t.type() == AmlStore.DEPOSIT ? "deposit " : "withdrawal ") + t.amount().stripTrailingZeros().toPlainString() + " "
                        + t.currency() + " after " + days + " days without activity",
                now);
    }

    int income(final Rule r, final Txn t, final LocalDateTime now) {
        final AmlRules.IncomeMismatch s = AmlRules.incomeMismatch(AmlRules.parse(r.code(), r.settings()));
        if (t.type() != AmlStore.DEPOSIT) {
            return 0;
        }
        final Optional<AmlStore.DeclaredIncome> declared = this.store.declaredIncome(t.clientId());
        if (declared.isEmpty() || !t.currency().equals(declared.get().currency())) {
            return 0;
        }
        final BigDecimal credits = this.store.depositsBetween(t.clientId(), t.currency(), t.date().minusDays(s.windowDays() - 1L),
                t.date());
        if (!s.hit(declared.get().monthlyAmount(), credits)) {
            return 0;
        }
        return record(r, t, "client:" + t.clientId(), "client " + t.clientId(),
                "money in beyond " + s.multiple().stripTrailingZeros().toPlainString() + " times the declared income",
                credits.stripTrailingZeros().toPlainString() + " " + t.currency() + " in over " + s.windowDays()
                        + " days against a declared " + declared.get().monthlyAmount().stripTrailingZeros().toPlainString()
                        + " a month (limit " + s.limit(declared.get().monthlyAmount()).stripTrailingZeros().toPlainString() + ")",
                now);
    }

    private int record(final Rule r, final Txn t, final String subjectKey, final String subject, final String summary, final String detail,
            final LocalDateTime now) {
        final Hit hit = new Hit("txn:" + t.id(), t.clientId(), t.accountId(), t.id(), t.amount(), AmlStore.utc(t.createdAt()), detail);
        return keep(r.code(), r.currency(), t.clientId(), subjectKey, subject, summary, hit, now) ? 1 : 0;
    }

    /** Adds the hit to the live case for this rule and subject, opening one when there is none. */
    boolean keep(final String ruleCode, final String currency, final Long clientId, final String subjectKey, final String subject,
            final String summary, final Hit hit, final LocalDateTime now) {
        if (this.store.hitExists(ruleCode, hit.hitKey())) {
            return false;
        }
        final long caseId = this.store.lockLiveCase(ruleCode, subjectKey)
                .orElseGet(() -> this.store.openCase(ruleCode, currency, clientId, subjectKey, subject, summary, now));
        final boolean added = this.store.addHit(caseId, ruleCode, hit, summary, now);
        if (added) {
            log.info("AML {}: case {} ({}): {}", ruleCode, caseId, subject, hit.detail());
        }
        return added;
    }

    // ----- shared identity, daily

    /** Group clients by mobile number and by ID number; every group larger than allowed becomes, or joins, a case. */
    public int checkIdentities(final LocalDateTime now) {
        final Optional<Rule> rule = this.store.enabledRules().stream().filter(r -> AmlRules.SHARED_IDENTITY.equals(r.code())).findFirst();
        if (rule.isEmpty()) {
            return 0;
        }
        final AmlRules.SharedIdentity s = AmlRules.sharedIdentity(AmlRules.parse(rule.get().code(), rule.get().settings()));
        final TransactionTemplate tx = new TransactionTemplate(this.transactionManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        int hits = 0;
        if (s.checkMobile()) {
            hits += groups(tx, "mobile", group(this.store.clientMobiles(), 2, AmlRules::normalMobile), s.maxClientsPerMobile(), now);
        }
        if (s.checkIdNumber()) {
            hits += groups(tx, "id", group(this.store.clientIdNumbers(), 3, AmlRules::normalIdNumber), s.maxClientsPerIdNumber(), now);
        }
        tx.executeWithoutResult(status -> this.store.setWatermark(IDENTITY, 0, now));
        return hits;
    }

    /** Clients by normalised value: value → client id → display name. */
    static Map<String, Map<Long, String>> group(final List<Object[]> rows, final int valueColumn,
            final java.util.function.Function<String, String> normalise) {
        final Map<String, Map<Long, String>> out = new LinkedHashMap<>();
        for (final Object[] row : rows) {
            final String key = normalise.apply((String) row[valueColumn]);
            if (key != null) {
                out.computeIfAbsent(key, k -> new LinkedHashMap<>()).put((Long) row[0], (String) row[1]);
            }
        }
        return out;
    }

    private int groups(final TransactionTemplate tx, final String kind, final Map<String, Map<Long, String>> groups, final int max,
            final LocalDateTime now) {
        int hits = 0;
        for (final Map.Entry<String, Map<Long, String>> g : groups.entrySet()) {
            if (g.getValue().size() <= max) {
                continue;
            }
            final String what = "mobile".equals(kind) ? "mobile number" : "ID number";
            final String subject = g.getValue().size() + " clients share " + what + " " + AmlRules.tail(g.getKey());
            final List<Map.Entry<Long, String>> clients = new ArrayList<>(g.getValue().entrySet());
            for (final Map.Entry<Long, String> c : clients) {
                final Hit hit = new Hit(kind + ":" + g.getKey() + ":client:" + c.getKey(), c.getKey(), null, null, null, now,
                        c.getValue() + " (client " + c.getKey() + ") holds " + what + " " + AmlRules.tail(g.getKey()));
                final Boolean added = tx.execute(status -> keep(AmlRules.SHARED_IDENTITY, null, null, kind + ":" + g.getKey(), subject,
                        "more than " + max + " client(s) with the same " + what, hit, now));
                hits += Boolean.TRUE.equals(added) ? 1 : 0;
            }
        }
        return hits;
    }
}
