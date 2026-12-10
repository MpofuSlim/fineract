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
package org.apache.fineract.accounting.ecl.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * The IFRS 9 rules of the expected credit loss run (row 45), kept apart from the database so they can be tested on
 * their own.
 *
 * <p>
 * A loan's stage follows from how far it is past due on the run's date: more than the model's stage 2 days (30 by
 * default, IFRS 9's rebuttable presumption of a significant increase in credit risk) puts it in stage 2, more than its
 * stage 3 days (90, the presumption of default) in stage 3, and a charged-off loan is in stage 3 whatever its arrears.
 * A loan that improves leaves a higher stage only after the model's probation days have passed since it last met that
 * stage's criteria. A manual override can put a loan in a worse stage than this, never a better one.
 *
 * <p>
 * The expected credit loss is the exposure (principal and interest outstanding) times the probability of default of the
 * loan's stage (12-month for stage 1, lifetime for stages 2 and 3) times the loss given default, both given as
 * percentages.
 */
public final class EclRules {

    public static final String PERFORMING = "PERFORMING";
    public static final String DAYS_PAST_DUE = "DAYS_PAST_DUE";
    public static final String CHARGED_OFF = "CHARGED_OFF";
    public static final String PROBATION = "PROBATION";
    public static final String OVERRIDE = "OVERRIDE";

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    /** A model's parameters: what the run needs of it. Percentages run from 0 to 100. */
    public record Model(Long id, int stage2DaysPastDue, int stage3DaysPastDue, int probationDays, BigDecimal pdStage1, BigDecimal pdStage2,
            BigDecimal pdStage3, BigDecimal lgd) {

        BigDecimal pd(final int stage) {
            return stage == 3 ? this.pdStage3 : stage == 2 ? this.pdStage2 : this.pdStage1;
        }
    }

    /**
     * Where an earlier run left the loan: its stage before any override, and when it last met that stage's criteria.
     */
    public record Previous(int stage, LocalDate lastBreachDate) {
    }

    /**
     * What the run concludes for one loan. baseStage and lastBreachDate are what the next run reads back (overrides
     * left out: a judgement is not a breach to cure).
     */
    public record Assessment(int daysPastDue, int criteriaStage, int baseStage, LocalDate lastBreachDate, int stage, String reason,
            BigDecimal pd, BigDecimal ecl) {
    }

    private EclRules() {}

    /** Days the oldest unpaid instalment is past due on the date; 0 when nothing due before it is unpaid. */
    static int daysPastDue(final LocalDate oldestUnpaidDueDate, final LocalDate asOf) {
        if (oldestUnpaidDueDate == null || !oldestUnpaidDueDate.isBefore(asOf)) {
            return 0;
        }
        return (int) ChronoUnit.DAYS.between(oldestUnpaidDueDate, asOf);
    }

    static int criteriaStage(final int daysPastDue, final boolean chargedOff, final Model model) {
        if (chargedOff || daysPastDue > model.stage3DaysPastDue()) {
            return 3;
        }
        return daysPastDue > model.stage2DaysPastDue() ? 2 : 1;
    }

    static Assessment assess(final Model model, final LocalDate asOf, final int daysPastDue, final boolean chargedOff,
            final Previous previous, final Integer overrideStage, final BigDecimal exposure, final int decimals) {
        final int criteria = criteriaStage(daysPastDue, chargedOff, model);
        int base = criteria;
        LocalDate lastBreach = asOf;
        String reason = chargedOff ? CHARGED_OFF : criteria > 1 ? DAYS_PAST_DUE : PERFORMING;
        if (previous != null && criteria < previous.stage() && model.probationDays() > 0 && previous.lastBreachDate() != null
                && asOf.isBefore(previous.lastBreachDate().plusDays(model.probationDays()))) {
            base = previous.stage();
            lastBreach = previous.lastBreachDate();
            reason = PROBATION;
        }
        int stage = base;
        if (overrideStage != null && overrideStage > stage) {
            stage = overrideStage;
            reason = OVERRIDE;
        }
        final BigDecimal pd = model.pd(stage);
        final BigDecimal ecl = exposure.multiply(pd).multiply(model.lgd()).divide(HUNDRED.multiply(HUNDRED), decimals,
                RoundingMode.HALF_UP);
        return new Assessment(daysPastDue, criteria, base, lastBreach, stage, reason, pd, ecl);
    }

    /** Why a model's parameters cannot be used, or null when they can. */
    static String modelProblem(final int stage2DaysPastDue, final int stage3DaysPastDue, final int probationDays, final BigDecimal pdStage1,
            final BigDecimal pdStage2, final BigDecimal pdStage3, final BigDecimal lgd) {
        if (stage2DaysPastDue < 1 || stage3DaysPastDue <= stage2DaysPastDue) {
            return "stage3DaysPastDue must be more than stage2DaysPastDue, which must be at least 1";
        }
        if (probationDays < 0) {
            return "probationDays cannot be negative";
        }
        for (final BigDecimal percent : new BigDecimal[] { pdStage1, pdStage2, pdStage3, lgd }) {
            if (percent.signum() < 0 || percent.compareTo(HUNDRED) > 0) {
                return "probabilities of default and the loss given default are percentages from 0 to 100";
            }
        }
        if (pdStage1.compareTo(pdStage2) > 0 || pdStage2.compareTo(pdStage3) > 0) {
            return "the probability of default cannot fall from one stage to the next (pdStage1 <= pdStage2 <= pdStage3)";
        }
        return null;
    }
}
