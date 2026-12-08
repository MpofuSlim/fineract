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
package org.apache.fineract.portfolio.savings.pricing;

import static org.apache.fineract.portfolio.creditarrangement.CreditJson.date;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.fail;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.has;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.number;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.text;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.throwIf;
import static org.apache.fineract.portfolio.creditarrangement.CreditJson.upper;
import static org.apache.fineract.portfolio.savings.pricing.RatePlanService.plain;

import com.google.gson.JsonElement;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.creditarrangement.CreditArrangementNotFoundException;
import org.apache.fineract.portfolio.creditarrangement.CreditJson;
import org.springframework.stereotype.Service;

/**
 * Interest indexes (a policy rate, an interbank rate) and their dated values, which INDEXED rate plans follow. A value
 * takes effect on its date, today or later, and stays on record once in force; a value not yet in force may be deleted.
 */
@Service
@RequiredArgsConstructor
public class InterestIndexService {

    private static final String RESOURCE = "interestindex";
    private static final String VALUE_RESOURCE = "interestindexvalue";
    private static final Pattern CODE = Pattern.compile("[A-Z][A-Z0-9_]{1,31}");
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final Set<String> PARAMS = Set.of("code", "name", "description");
    private static final Set<String> VALUE_PARAMS = Set.of("effectiveFrom", "value", "note", "locale", "dateFormat");

    private final PricingStore store;
    private final FromJsonHelper fromJsonHelper;
    private final PlatformSecurityContext context;

    public CommandProcessingResult create(final JsonCommand command) {
        final JsonElement element = CreditJson.parse(this.fromJsonHelper, command.json(), PARAMS);
        final List<ApiParameterError> errors = new ArrayList<>();
        final String code = upper(element, "code");
        if (code == null || !CODE.matcher(code).matches()) {
            errors.add(fail(RESOURCE, "code", "invalid", "2 to 32 letters, digits or _, starting with a letter, e.g. RBZ_POLICY.",
                    text(element, "code")));
        }
        final String name = text(element, "name");
        if (name == null || name.length() > 100) {
            errors.add(fail(RESOURCE, "name", "invalid", "A name of at most 100 characters.", name));
        }
        final String description = text(element, "description");
        if (description != null && description.length() > 500) {
            errors.add(fail(RESOURCE, "description", "too.long", "At most 500 characters.", description.length()));
        }
        throwIf(errors);
        if (this.store.indexByCode(code).isPresent()) {
            throw new GeneralPlatformDomainRuleException("error.msg.interestindex.code.taken", "An interest index " + code + " exists.",
                    code);
        }
        final Long id = this.store.insertIndex(code, name, description, this.context.authenticatedUser().getId());
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("code", code);
        changes.put("name", name);
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).with(changes).build();
    }

    public CommandProcessingResult addValue(final JsonCommand command) {
        final Long indexId = command.entityId();
        final PricingStore.Index index = this.store.index(indexId)
                .orElseThrow(() -> new CreditArrangementNotFoundException(RESOURCE, indexId));
        this.store.lockIndex(indexId);
        final JsonElement element = CreditJson.parse(this.fromJsonHelper, command.json(), VALUE_PARAMS);
        final List<ApiParameterError> errors = new ArrayList<>();
        final LocalDate today = DateUtils.getBusinessLocalDate();
        final LocalDate effectiveFrom = has(element, "effectiveFrom") ? date(element, "effectiveFrom") : today;
        if (effectiveFrom == null) {
            errors.add(fail(VALUE_RESOURCE, "effectiveFrom", "invalid", "A date, as yyyy-MM-dd or in the given dateFormat.",
                    text(element, "effectiveFrom")));
        } else if (effectiveFrom.isBefore(today)) {
            errors.add(fail(VALUE_RESOURCE, "effectiveFrom", "in.past", "Today or later: interest already earned is never recomputed.",
                    effectiveFrom.toString()));
        }
        final BigDecimal value = number(element, "value");
        if (value == null || value.compareTo(HUNDRED.negate()) < 0 || value.compareTo(HUNDRED) > 0
                || value.stripTrailingZeros().scale() > 6) {
            errors.add(fail(VALUE_RESOURCE, "value", "invalid", "The index's yearly rate in percent, from -100 to 100, at most 6 decimals.",
                    text(element, "value")));
        }
        final String note = text(element, "note");
        if (note != null && note.length() > 500) {
            errors.add(fail(VALUE_RESOURCE, "note", "too.long", "At most 500 characters.", note.length()));
        }
        throwIf(errors);
        if (this.store.valueOn(indexId, effectiveFrom)) {
            throw new GeneralPlatformDomainRuleException("error.msg.interestindexvalue.date.taken", "Interest index " + index.code()
                    + " already has a value from " + effectiveFrom + ": delete it first if it is not yet in force.",
                    effectiveFrom.toString());
        }
        final Long id = this.store.insertValue(indexId, effectiveFrom, value, note, this.context.authenticatedUser().getId());
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("effectiveFrom", effectiveFrom.toString());
        changes.put("value", plain(value));
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(indexId).withSubEntityId(id)
                .with(changes).build();
    }

    public CommandProcessingResult deleteValue(final JsonCommand command) {
        final Long indexId = command.entityId();
        final Long valueId = command.subentityId();
        this.store.lockIndex(indexId);
        final PricingStore.StoredIndexValue value = this.store.value(indexId, valueId)
                .orElseThrow(() -> new CreditArrangementNotFoundException(VALUE_RESOURCE, valueId));
        if (!value.effectiveFrom().isAfter(DateUtils.getBusinessLocalDate())) {
            throw new GeneralPlatformDomainRuleException("error.msg.interestindexvalue.in.force", "The value from " + value.effectiveFrom()
                    + " is in force and is kept as the record of the rate earned: add a newer value instead.", valueId);
        }
        this.store.deleteValue(valueId);
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("deleted", true);
        changes.put("effectiveFrom", value.effectiveFrom().toString());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(indexId).withSubEntityId(valueId)
                .with(changes).build();
    }

    // ---- reads ---------------------------------------------------------------------------------------------------

    public record ValueView(Long id, LocalDate effectiveFrom, BigDecimal value, String status, String note, String createdBy,
            LocalDateTime createdAt) {
    }

    public record IndexView(Long id, String code, String name, String description, BigDecimal valueToday, LocalDate valueTodayFrom,
            ValueView next, long plans, String createdBy, LocalDateTime createdAt, List<ValueView> values) {
    }

    public List<IndexView> indexes() {
        return this.store.indexes().stream().map(i -> view(i, false)).toList();
    }

    public IndexView index(final Long indexId) {
        return view(this.store.index(indexId).orElseThrow(() -> new CreditArrangementNotFoundException(RESOURCE, indexId)), true);
    }

    private IndexView view(final PricingStore.Index index, final boolean withValues) {
        final LocalDate today = DateUtils.getBusinessLocalDate();
        final List<PricingStore.StoredIndexValue> stored = this.store.values(index.id());
        Long current = null;
        for (final PricingStore.StoredIndexValue v : stored) {
            if (!v.effectiveFrom().isAfter(today)) {
                current = v.id();
            }
        }
        final List<ValueView> values = new ArrayList<>();
        ValueView now = null;
        ValueView next = null;
        for (final PricingStore.StoredIndexValue v : stored) {
            final String status = v.effectiveFrom().isAfter(today) ? "FUTURE" : v.id().equals(current) ? "IN_FORCE" : "SUPERSEDED";
            final ValueView view = new ValueView(v.id(), v.effectiveFrom(), plain(v.value()), status, v.note(), v.createdBy(),
                    v.createdAt());
            values.add(view);
            if ("IN_FORCE".equals(status)) {
                now = view;
            } else if ("FUTURE".equals(status) && next == null) {
                next = view;
            }
        }
        return new IndexView(index.id(), index.code(), index.name(), index.description(), now == null ? null : now.value(),
                now == null ? null : now.effectiveFrom(), next, this.store.plansOnIndex(index.id()), index.createdBy(), index.createdAt(),
                withValues ? values : null);
    }
}
