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

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** The CRM's vocabulary and the rules a lead's stage follows (row 54). No database, no Spring. */
public final class CrmRules {

    public static final String NEW = "NEW";
    public static final String CONTACTED = "CONTACTED";
    public static final String QUALIFIED = "QUALIFIED";
    public static final String PROPOSAL = "PROPOSAL";
    public static final String WON = "WON";
    public static final String LOST = "LOST";

    /** In pipeline order. */
    public static final List<String> STAGES = List.of(NEW, CONTACTED, QUALIFIED, PROPOSAL, WON, LOST);
    public static final Set<String> OPEN_STAGES = Set.of(NEW, CONTACTED, QUALIFIED, PROPOSAL);
    public static final Set<String> SOURCES = Set.of("WALK_IN", "REFERRAL", "CAMPAIGN", "WEBSITE", "PHONE", "SOCIAL_MEDIA", "EVENT",
            "OTHER");
    public static final Set<String> CHANNELS = Set.of("CALL", "VISIT", "MEETING", "EMAIL", "SMS", "WHATSAPP", "LETTER", "OTHER");
    public static final Set<String> DIRECTIONS = Set.of("INBOUND", "OUTBOUND");

    public static final String OPEN = "OPEN";
    public static final String DONE = "DONE";
    public static final String CANCELLED = "CANCELLED";

    private CrmRules() {}

    /**
     * Why a lead cannot move from one stage to another, or null when it can. WON comes only from converting the lead to
     * a client, and is final; LOST needs a reason; a lost lead can be reopened.
     */
    public static String stageChangeProblem(final String from, final String to, final String lostReason) {
        if (to == null || !STAGES.contains(to)) {
            return "stage: one of " + String.join(", ", STAGES);
        }
        if (WON.equals(from)) {
            return from.equals(to) ? null : "A won lead is final: it is a client now.";
        }
        if (WON.equals(to)) {
            return "A lead is won by converting it to a client.";
        }
        if (LOST.equals(to) && !LOST.equals(from) && (lostReason == null || lostReason.isBlank())) {
            return "lostReason: say why the lead was lost.";
        }
        return null;
    }

    /** Why a lead cannot be converted to a client, or null when it can. A lost lead that comes back can be. */
    public static String conversionProblem(final String stage, final Long linkedClientId) {
        if (WON.equals(stage) || linkedClientId != null) {
            return "The lead was already converted to client " + linkedClientId + ".";
        }
        return null;
    }

    /** Why an activity cannot be changed, or null when it can: a closed one is final, cancelling needs a note. */
    public static String activityChangeProblem(final String status, final String newStatus, final String closingNote) {
        if (!OPEN.equals(status)) {
            return "The activity is " + status + ": a closed activity cannot be changed.";
        }
        if (newStatus != null && !Set.of(OPEN, DONE, CANCELLED).contains(newStatus)) {
            return "status: DONE or CANCELLED";
        }
        if (CANCELLED.equals(newStatus) && (closingNote == null || closingNote.isBlank())) {
            return "closingNote: say why the activity was cancelled.";
        }
        return null;
    }

    /** One stage's leads in one currency (null for leads with no expected amount). */
    public record StageCount(String stage, String currencyCode, long leads, BigDecimal expectedAmount) {
    }

    /** A stage across currencies. */
    public record StageSummary(String stage, long leads, Map<String, BigDecimal> expectedAmount) {
    }

    /** The pipeline: every stage in order, and the share of closed leads that were won. */
    public record Pipeline(List<StageSummary> stages, long openLeads, long wonLeads, long lostLeads, BigDecimal winRatePercent) {
    }

    /** Folds the counts per stage and currency into the pipeline, every stage present even when empty. */
    public static Pipeline pipeline(final List<StageCount> counts) {
        final Map<String, long[]> leads = new LinkedHashMap<>();
        final Map<String, Map<String, BigDecimal>> amounts = new LinkedHashMap<>();
        for (final String stage : STAGES) {
            leads.put(stage, new long[1]);
            amounts.put(stage, new TreeMap<>());
        }
        for (final StageCount count : counts) {
            if (!leads.containsKey(count.stage())) {
                continue;
            }
            leads.get(count.stage())[0] += count.leads();
            if (count.currencyCode() != null && count.expectedAmount() != null) {
                amounts.get(count.stage()).merge(count.currencyCode(), count.expectedAmount(), BigDecimal::add);
            }
        }
        final List<StageSummary> stages = new ArrayList<>();
        long open = 0;
        for (final String stage : STAGES) {
            stages.add(new StageSummary(stage, leads.get(stage)[0], amounts.get(stage)));
            if (OPEN_STAGES.contains(stage)) {
                open += leads.get(stage)[0];
            }
        }
        final long won = leads.get(WON)[0];
        final long lost = leads.get(LOST)[0];
        final BigDecimal rate = won + lost == 0 ? null
                : BigDecimal.valueOf(won * 100L).divide(BigDecimal.valueOf(won + lost), 2, RoundingMode.HALF_UP);
        return new Pipeline(stages, open, won, lost, rate);
    }
}
