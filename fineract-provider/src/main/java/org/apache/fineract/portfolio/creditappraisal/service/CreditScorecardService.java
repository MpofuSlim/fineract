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
package org.apache.fineract.portfolio.creditappraisal.service;

import static org.apache.fineract.portfolio.creditappraisal.service.AppraisalJson.fail;
import static org.apache.fineract.portfolio.creditappraisal.service.AppraisalJson.has;
import static org.apache.fineract.portfolio.creditappraisal.service.AppraisalJson.number;
import static org.apache.fineract.portfolio.creditappraisal.service.AppraisalJson.text;
import static org.apache.fineract.portfolio.creditappraisal.service.AppraisalJson.throwIf;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.creditappraisal.data.ScorecardData;
import org.apache.fineract.portfolio.creditappraisal.domain.ClientFactor;
import org.apache.fineract.portfolio.creditappraisal.domain.ScoreEngine.Band;
import org.apache.fineract.portfolio.creditappraisal.domain.ScoreEngine.Factor;
import org.apache.fineract.portfolio.creditappraisal.domain.ScoreEngine.Grade;
import org.apache.fineract.portfolio.creditappraisal.domain.StatementFigures.Ratio;
import org.apache.fineract.portfolio.creditappraisal.exception.ScorecardNotFoundException;
import org.springframework.stereotype.Service;

/**
 * The scorecards the bank defines (rows 235, 236): the factors it scores, the points each band of a factor gives, and
 * the grades a score is rated by. Once a scorecard has scored anyone it never changes, so every past score is read
 * against the scorecard that produced it: to change one, the bank makes a new scorecard and deactivates the old.
 */
@Service
@RequiredArgsConstructor
public class CreditScorecardService {

    static final String NAME = "name";
    static final String DESCRIPTION = "description";
    static final String FACTORS = "factors";
    static final String GRADES = "grades";
    static final int MAX_FACTORS = 30;
    static final int MAX_BANDS = 20;
    static final int MAX_GRADES = 20;
    private static final String RESOURCE = "creditscorecard";
    private static final Set<String> PARAMS = Set.of(NAME, DESCRIPTION, FACTORS, GRADES, "locale");
    private static final Set<String> FACTOR_KEYS = Set.of("code", "label", "missingPoints", "bands");
    private static final Set<String> BAND_KEYS = Set.of("min", "max", "points", "label");
    private static final Set<String> GRADE_KEYS = Set.of("grade", "minScore", "description");

    private final CreditAppraisalStore store;
    private final FromJsonHelper fromJsonHelper;
    private final PlatformSecurityContext context;

    public CommandProcessingResult create(final JsonCommand command) {
        final JsonElement element = AppraisalJson.parse(this.fromJsonHelper, command.json(), PARAMS);
        final Definition definition = definition(element, null, null);
        final Long id = this.store.insertScorecard(definition.name(), definition.description(), userId(), DateUtils.getBusinessLocalDate());
        this.store.replaceDefinition(id, definition.factors(), definition.grades());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id)
                .with(Map.of(NAME, definition.name(), "factorCount", definition.factors().size(), "gradeCount", definition.grades().size()))
                .build();
    }

    public CommandProcessingResult update(final Long scorecardId, final JsonCommand command) {
        final ScorecardData current = this.store.scorecard(scorecardId).orElseThrow(() -> new ScorecardNotFoundException(scorecardId));
        if (current.inUse()) {
            throw new GeneralPlatformDomainRuleException("error.msg.creditscorecard.in.use", "Scorecard " + scorecardId
                    + " has scored clients, so it no longer changes: make a new scorecard and deactivate this one.", scorecardId);
        }
        final JsonElement element = AppraisalJson.parse(this.fromJsonHelper, command.json(), PARAMS);
        final Definition definition = definition(element, current, scorecardId);
        this.store.updateScorecard(scorecardId, definition.name(), definition.description(), userId(), DateUtils.getBusinessLocalDate());
        final Map<String, Object> changes = new LinkedHashMap<>();
        if (!definition.name().equals(current.name())) {
            changes.put(NAME, definition.name());
        }
        if (has(element, FACTORS) || has(element, GRADES)) {
            this.store.replaceDefinition(scorecardId, definition.factors(), definition.grades());
            changes.put("factorCount", definition.factors().size());
            changes.put("gradeCount", definition.grades().size());
        }
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(scorecardId).with(changes).build();
    }

    public CommandProcessingResult setActive(final Long scorecardId, final boolean active, final JsonCommand command) {
        final ScorecardData current = this.store.scorecard(scorecardId).orElseThrow(() -> new ScorecardNotFoundException(scorecardId));
        if (current.active() != active) {
            this.store.setScorecardActive(scorecardId, active, userId(), DateUtils.getBusinessLocalDate());
        }
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(scorecardId)
                .with(current.active() == active ? Map.of() : Map.of("active", active)).build();
    }

    // ----- validation

    record Definition(String name, String description, List<Factor> factors, List<Grade> grades) {
    }

    private Definition definition(final JsonElement element, final ScorecardData current, final Long scorecardId) {
        final List<ApiParameterError> errors = new ArrayList<>();
        final String name = has(element, NAME) ? text(element, NAME) : current == null ? null : current.name();
        final String description = has(element, DESCRIPTION) ? text(element, DESCRIPTION) : current == null ? null : current.description();
        if (name == null) {
            errors.add(fail(RESOURCE, NAME, "cannot.be.blank", "name is required.", null));
        } else if (name.length() > 100) {
            errors.add(fail(RESOURCE, NAME, "exceeds.max.length", "name is at most 100 characters.", name));
        } else if (this.store.nameTaken(name, scorecardId)) {
            errors.add(fail(RESOURCE, NAME, "already.used", "Another scorecard is called " + name + ".", name));
        }
        if (description != null && description.length() > 500) {
            errors.add(fail(RESOURCE, DESCRIPTION, "exceeds.max.length", "description is at most 500 characters.", description));
        }
        final List<Factor> factors = has(element, FACTORS) ? factors(element.getAsJsonObject().get(FACTORS), errors)
                : current == null ? List.of() : current.factors();
        final List<Grade> grades = has(element, GRADES) ? grades(element.getAsJsonObject().get(GRADES), errors)
                : current == null ? List.of() : current.grades();
        if (factors.isEmpty() && errors.stream().noneMatch(e -> FACTORS.equals(e.getParameterName()))) {
            errors.add(fail(RESOURCE, FACTORS, "cannot.be.blank", "factors is required: at least one factor with its bands.", null));
        }
        if (grades.isEmpty() && errors.stream().noneMatch(e -> GRADES.equals(e.getParameterName()))) {
            errors.add(fail(RESOURCE, GRADES, "cannot.be.blank", "grades is required: at least one grade with its minimum score.", null));
        }
        throwIf(errors);
        return new Definition(name, description, factors, grades);
    }

    static List<Factor> factors(final JsonElement value, final List<ApiParameterError> errors) {
        final List<Factor> factors = new ArrayList<>();
        if (!value.isJsonArray() || value.getAsJsonArray().isEmpty() || value.getAsJsonArray().size() > MAX_FACTORS) {
            errors.add(fail(RESOURCE, FACTORS, "invalid", "factors must be a list of 1 to " + MAX_FACTORS + " factors.", null));
            return factors;
        }
        final Set<String> codes = new HashSet<>();
        int index = 0;
        for (final JsonElement item : value.getAsJsonArray()) {
            final String at = "factors[" + index++ + "]";
            if (!item.isJsonObject() || !FACTOR_KEYS.containsAll(item.getAsJsonObject().keySet())) {
                errors.add(fail(RESOURCE, FACTORS, "invalid", at + " must be an object with code, label, missingPoints and bands.", at));
                continue;
            }
            final JsonObject factor = item.getAsJsonObject();
            final String code = text(factor, "code") == null ? null : text(factor, "code").toUpperCase(Locale.ROOT);
            final String knownLabel = label(code);
            if (knownLabel == null) {
                errors.add(fail(RESOURCE, FACTORS, "unknown.code",
                        at + ".code must be a ratio or a client factor (GET /creditappraisal/vocabulary).", code));
                continue;
            }
            if (!codes.add(code)) {
                errors.add(fail(RESOURCE, FACTORS, "duplicate.code", at + ": " + code + " is already a factor.", code));
            }
            final String label = text(factor, "label") == null ? knownLabel : text(factor, "label");
            if (label.length() > 100) {
                errors.add(fail(RESOURCE, FACTORS, "exceeds.max.length", at + ".label is at most 100 characters.", label));
            }
            BigDecimal missingPoints = BigDecimal.ZERO;
            if (has(factor, "missingPoints")) {
                missingPoints = number(factor.get("missingPoints"));
                if (missingPoints == null || outOfRange(missingPoints)) {
                    errors.add(fail(RESOURCE, FACTORS, "invalid.points", at + ".missingPoints must be a number.", at));
                    missingPoints = BigDecimal.ZERO;
                }
            }
            factors.add(new Factor(code, label, missingPoints, bands(factor.get("bands"), at, errors)));
        }
        return factors;
    }

    static List<Band> bands(final JsonElement value, final String at, final List<ApiParameterError> errors) {
        final List<Band> bands = new ArrayList<>();
        if (value == null || !value.isJsonArray() || value.getAsJsonArray().isEmpty() || value.getAsJsonArray().size() > MAX_BANDS) {
            errors.add(fail(RESOURCE, FACTORS, "invalid.bands", at + ".bands must be a list of 1 to " + MAX_BANDS + " bands.", at));
            return bands;
        }
        int index = 0;
        for (final JsonElement item : value.getAsJsonArray()) {
            final String where = at + ".bands[" + index++ + "]";
            if (!item.isJsonObject() || !BAND_KEYS.containsAll(item.getAsJsonObject().keySet())) {
                errors.add(fail(RESOURCE, FACTORS, "invalid.band", where + " must be an object with min, max, points and label.", where));
                continue;
            }
            final JsonObject band = item.getAsJsonObject();
            final BigDecimal min = has(band, "min") ? number(band.get("min")) : null;
            final BigDecimal max = has(band, "max") ? number(band.get("max")) : null;
            final BigDecimal points = number(band.get("points"));
            final String label = text(band, "label");
            if ((has(band, "min") && min == null) || (has(band, "max") && max == null) || points == null || outOfRange(points)
                    || (min != null && outOfRange(min)) || (max != null && outOfRange(max))) {
                errors.add(fail(RESOURCE, FACTORS, "invalid.band", where + ": min and max are numbers or absent, points a number.", where));
            } else if (min != null && max != null && min.compareTo(max) >= 0) {
                errors.add(fail(RESOURCE, FACTORS, "band.empty", where + ": min must be below max.", where));
            } else if (label != null && label.length() > 100) {
                errors.add(fail(RESOURCE, FACTORS, "exceeds.max.length", where + ".label is at most 100 characters.", where));
            } else {
                bands.add(new Band(min, max, points, label));
            }
        }
        // in order of their lower ends, each band must end at or before the next one starts
        bands.sort(Comparator.comparing(Band::min, Comparator.nullsFirst(Comparator.naturalOrder())));
        for (int i = 1; i < bands.size(); i++) {
            final Band previous = bands.get(i - 1);
            final Band next = bands.get(i);
            if (next.min() == null || previous.max() == null || previous.max().compareTo(next.min()) > 0) {
                errors.add(
                        fail(RESOURCE, FACTORS, "bands.overlap", at + ": bands overlap; each must end at or before the next starts.", at));
                break;
            }
        }
        return bands;
    }

    static List<Grade> grades(final JsonElement value, final List<ApiParameterError> errors) {
        final List<Grade> grades = new ArrayList<>();
        if (!value.isJsonArray() || value.getAsJsonArray().isEmpty() || value.getAsJsonArray().size() > MAX_GRADES) {
            errors.add(fail(RESOURCE, GRADES, "invalid", "grades must be a list of 1 to " + MAX_GRADES + " grades.", null));
            return grades;
        }
        final Set<String> names = new HashSet<>();
        final Set<BigDecimal> minimums = new HashSet<>();
        int index = 0;
        for (final JsonElement item : value.getAsJsonArray()) {
            final String at = "grades[" + index++ + "]";
            if (!item.isJsonObject() || !GRADE_KEYS.containsAll(item.getAsJsonObject().keySet())) {
                errors.add(fail(RESOURCE, GRADES, "invalid", at + " must be an object with grade, minScore and description.", at));
                continue;
            }
            final JsonObject grade = item.getAsJsonObject();
            final String name = text(grade, "grade");
            final BigDecimal minScore = number(grade.get("minScore"));
            final String description = text(grade, "description");
            if (name == null || name.length() > 20) {
                errors.add(fail(RESOURCE, GRADES, "invalid.grade", at + ".grade is required, at most 20 characters.", at));
            } else if (!names.add(name.toUpperCase(Locale.ROOT))) {
                errors.add(fail(RESOURCE, GRADES, "duplicate.grade", at + ": " + name + " is already a grade.", name));
            } else if (minScore == null || outOfRange(minScore)) {
                errors.add(fail(RESOURCE, GRADES, "invalid.minScore", at + ".minScore must be a number.", at));
            } else if (!minimums.add(minScore.stripTrailingZeros())) {
                errors.add(fail(RESOURCE, GRADES, "duplicate.minScore", at + ": another grade starts at " + minScore.toPlainString() + ".",
                        at));
            } else if (description != null && description.length() > 200) {
                errors.add(fail(RESOURCE, GRADES, "exceeds.max.length", at + ".description is at most 200 characters.", at));
            } else {
                grades.add(new Grade(name, minScore, description));
            }
        }
        grades.sort(Comparator.comparing(Grade::minScore).reversed());
        return grades;
    }

    /** A factor's own label, or null when the code is not a ratio or a client factor. */
    static String label(final String code) {
        final Ratio ratio = Ratio.fromCode(code);
        if (ratio != null) {
            return ratio.label();
        }
        final ClientFactor factor = ClientFactor.fromCode(code);
        return factor == null ? null : factor.label();
    }

    private static boolean outOfRange(final BigDecimal value) {
        return value.abs().compareTo(AppraisalJson.MAX_AMOUNT) >= 0 || value.scale() > 6;
    }

    private Long userId() {
        return this.context.authenticatedUser().getId();
    }
}
