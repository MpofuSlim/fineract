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
package org.apache.fineract.portfolio.creditappraisal.domain;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;

/**
 * Scores a client on a scorecard and rates the score (rows 235, 236).
 *
 * <ul>
 * <li>Each factor gives the points of the band its value falls in: from {@code min} (inclusive) up to {@code max}
 * (exclusive), either end open when not set.</li>
 * <li>A factor whose value is unknown gives its {@code missingPoints}; a value outside every band gives none.</li>
 * <li>The score is the sum. The highest possible score is the sum of each factor's best points.</li>
 * <li>The rating is the grade with the highest minimum the score reaches; none when it reaches no grade.</li>
 * </ul>
 */
public final class ScoreEngine {

    private ScoreEngine() {}

    public record Band(BigDecimal min, BigDecimal max, BigDecimal points, String label) {

        boolean contains(final BigDecimal value) {
            return (this.min == null || value.compareTo(this.min) >= 0) && (this.max == null || value.compareTo(this.max) < 0);
        }
    }

    public record Factor(String code, String label, BigDecimal missingPoints, List<Band> bands) {
    }

    public record Grade(String grade, BigDecimal minScore, String description) {
    }

    public record Card(Long id, String name, boolean active, List<Factor> factors, List<Grade> grades) {
    }

    /**
     * @param value
     *            the factor's value, or null when it is unknown
     * @param band
     *            the label of the band it fell in, or null
     */
    public record FactorResult(String code, String label, BigDecimal value, String band, BigDecimal points, boolean missing) {
    }

    public record Result(BigDecimal score, BigDecimal maxScore, String grade, String gradeDescription, List<FactorResult> factors) {
    }

    public static Result score(final Card card, final Function<String, BigDecimal> valueOf) {
        BigDecimal score = BigDecimal.ZERO;
        BigDecimal max = BigDecimal.ZERO;
        final List<FactorResult> results = new ArrayList<>();
        for (final Factor factor : card.factors()) {
            final BigDecimal value = valueOf.apply(factor.code());
            BigDecimal points = BigDecimal.ZERO;
            String bandLabel = null;
            if (value == null) {
                points = factor.missingPoints();
            } else {
                for (final Band band : factor.bands()) {
                    if (band.contains(value)) {
                        points = band.points();
                        bandLabel = band.label() == null ? describe(band) : band.label();
                        break;
                    }
                }
            }
            score = score.add(points);
            max = max.add(best(factor));
            results.add(new FactorResult(factor.code(), factor.label(), value, bandLabel, points, value == null));
        }
        final BigDecimal total = score;
        final Grade grade = card.grades().stream().sorted(Comparator.comparing(Grade::minScore).reversed())
                .filter(g -> total.compareTo(g.minScore()) >= 0).findFirst().orElse(null);
        return new Result(total, max, grade == null ? null : grade.grade(), grade == null ? null : grade.description(), results);
    }

    /** The most points the factor can give. */
    static BigDecimal best(final Factor factor) {
        BigDecimal best = factor.missingPoints();
        for (final Band band : factor.bands()) {
            if (band.points().compareTo(best) > 0) {
                best = band.points();
            }
        }
        return best;
    }

    static String describe(final Band band) {
        if (band.min() == null) {
            return "below " + band.max().stripTrailingZeros().toPlainString();
        }
        if (band.max() == null) {
            return band.min().stripTrailingZeros().toPlainString() + " or more";
        }
        return band.min().stripTrailingZeros().toPlainString() + " to under " + band.max().stripTrailingZeros().toPlainString();
    }
}
