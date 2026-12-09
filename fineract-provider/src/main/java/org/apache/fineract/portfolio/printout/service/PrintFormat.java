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

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * How printouts write amounts and dates: 1,250.00, 09 December 2026, and amounts in words for slips and certificates.
 */
public final class PrintFormat {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd MMMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("dd MMMM yyyy HH:mm", Locale.ENGLISH);
    private static final String[] UNITS = { "", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven",
            "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen" };
    private static final String[] TENS = { "", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety" };
    private static final String[] SCALES = { "", " thousand", " million", " billion", " trillion" };

    private PrintFormat() {}

    /** 1,250.00; empty for no amount. */
    public static String money(final BigDecimal amount) {
        if (amount == null) {
            return "";
        }
        final DecimalFormat format = new DecimalFormat("#,##0.00", DecimalFormatSymbols.getInstance(Locale.ROOT));
        return format.format(amount.setScale(2, RoundingMode.HALF_UP));
    }

    public static String date(final LocalDate date) {
        return date == null ? "" : DATE.format(date);
    }

    public static String dateTime(final LocalDateTime dateTime) {
        return dateTime == null ? "" : DATE_TIME.format(dateTime) + " UTC";
    }

    /** "One thousand two hundred fifty and 50/100", as on a cheque; empty for no amount. */
    public static String words(final BigDecimal amount) {
        if (amount == null) {
            return "";
        }
        final BigDecimal value = amount.abs().setScale(2, RoundingMode.HALF_UP);
        if (value.compareTo(new BigDecimal("1000000000000000")) >= 0) {
            return money(value);
        }
        final long whole = value.longValue();
        final int cents = value.subtract(BigDecimal.valueOf(whole)).movePointRight(2).intValue();
        final String text = whole == 0 ? "zero" : wholeWords(whole);
        return Character.toUpperCase(text.charAt(0)) + text.substring(1) + " and " + String.format(Locale.ROOT, "%02d", cents) + "/100";
    }

    private static String wholeWords(final long number) {
        final StringBuilder text = new StringBuilder();
        long rest = number;
        int scale = 0;
        while (rest > 0) {
            final int group = (int) (rest % 1000);
            if (group > 0) {
                final String part = belowThousand(group) + SCALES[scale];
                text.insert(0, text.length() == 0 ? part : part + " ");
            }
            rest /= 1000;
            scale++;
        }
        return text.toString();
    }

    private static String belowThousand(final int number) {
        final StringBuilder text = new StringBuilder();
        final int hundreds = number / 100;
        final int rest = number % 100;
        if (hundreds > 0) {
            text.append(UNITS[hundreds]).append(" hundred");
        }
        if (rest > 0) {
            if (text.length() > 0) {
                text.append(' ');
            }
            if (rest < 20) {
                text.append(UNITS[rest]);
            } else {
                text.append(TENS[rest / 10]);
                if (rest % 10 > 0) {
                    text.append('-').append(UNITS[rest % 10]);
                }
            }
        }
        return text.toString();
    }
}
