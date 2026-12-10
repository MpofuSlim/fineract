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
package org.apache.fineract.portfolio.savings.card.register;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The rules of the card register (row 87), kept apart from storage so they can be tested alone. A card is the
 * processor's token for a plastic or virtual card linked to a savings account. Its full number is never stored: only
 * the masked form the processor prints (first six and last four digits at most).
 */
public final class CardRules {

    public static final String ACTIVE = "ACTIVE";
    public static final String BLOCKED = "BLOCKED";
    public static final String LOST = "LOST";
    public static final String STOLEN = "STOLEN";
    public static final String REPLACED = "REPLACED";
    public static final String CLOSED = "CLOSED";
    public static final String EXPIRED = "EXPIRED";
    public static final Set<String> STATUSES = Set.of(ACTIVE, BLOCKED, LOST, STOLEN, REPLACED, CLOSED);
    public static final Set<String> TYPES = Set.of("DEBIT", "PREPAID");

    private static final Pattern MASKED = Pattern.compile("^([0-9]{0,6})([*Xx]{4,})([0-9]{0,4})$");
    private static final Pattern CARD_REF = Pattern.compile("^[A-Za-z0-9._:-]{1,64}$");

    private CardRules() {}

    /**
     * Why a masked card number is not acceptable, or null. A bare run of digits is a full card number and is refused.
     */
    public static String maskedPanProblem(final String maskedPan) {
        if (maskedPan == null) {
            return null;
        }
        final String value = maskedPan.replace(" ", "").replace("-", "");
        if (value.chars().allMatch(Character::isDigit)) {
            return "maskedPan: never the full card number; at most the first six and the last four digits, the rest masked with * or X.";
        }
        if (value.length() < 12 || value.length() > 19 || !MASKED.matcher(value).matches()) {
            return "maskedPan: 12 to 19 characters, at most the first six and the last four digits, at least four masked with * or X.";
        }
        return null;
    }

    /** The masked number as stored: no spaces or dashes, masks as *. */
    public static String normalisedPan(final String maskedPan) {
        return maskedPan == null ? null : maskedPan.replace(" ", "").replace("-", "").replace('X', '*').replace('x', '*');
    }

    public static boolean validCardRef(final String cardRef) {
        return cardRef != null && CARD_REF.matcher(cardRef).matches();
    }

    /** yyyy-MM, or null when it is not one. */
    public static YearMonth expiry(final String value) {
        if (value == null) {
            return null;
        }
        try {
            return YearMonth.parse(value.trim());
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /** A card is valid to the end of its expiry month. */
    public static boolean expired(final YearMonth expiry, final LocalDate today) {
        return expiry != null && today.isAfter(expiry.atEndOfMonth());
    }

    /** The status a reader sees: an active card past its expiry month reads EXPIRED. */
    public static String effectiveStatus(final String status, final YearMonth expiry, final LocalDate today) {
        return ACTIVE.equals(status) && expired(expiry, today) ? EXPIRED : status;
    }

    /**
     * Why a status change is not allowed, or null. block: an active card. unblock: a blocked one. reportlost: an active
     * or blocked card (LOST or STOLEN is final). replace: any card not closed and not replaced already. close: an
     * active or blocked card.
     */
    public static String transitionProblem(final String action, final String status, final boolean replacedAlready) {
        final String a = action.toLowerCase(Locale.ROOT);
        final boolean ok = switch (a) {
            case "block" -> ACTIVE.equals(status);
            case "unblock" -> BLOCKED.equals(status);
            case "reportlost" -> ACTIVE.equals(status) || BLOCKED.equals(status);
            case "replace" -> !replacedAlready && !CLOSED.equals(status) && !REPLACED.equals(status);
            case "close" -> ACTIVE.equals(status) || BLOCKED.equals(status);
            default -> false;
        };
        return ok ? null
                : "This card is " + status.toLowerCase(Locale.ROOT) + (replacedAlready ? " and replaced already" : "") + ": it cannot be "
                        + switch (a) {
                            case "reportlost" -> "reported lost";
                            case "unblock" -> "unblocked";
                            case "replace" -> "replaced";
                            case "close" -> "closed";
                            default -> "blocked";
                        } + ".";
    }

    /**
     * Why an authorization on this card is declined, or null to decide on the account as before. A card the register
     * does not know is not declined: the register is used card by card as the processor's cards are recorded.
     */
    public static String decline(final String status, final Long cardSavingsId, final YearMonth expiry, final Long savingsId,
            final LocalDate today) {
        if (status == null) {
            return null;
        }
        if (!cardSavingsId.equals(savingsId)) {
            return "CARD_NOT_ON_ACCOUNT";
        }
        if (!ACTIVE.equals(status)) {
            return "CARD_" + status;
        }
        return expired(expiry, today) ? "CARD_EXPIRED" : null;
    }
}
