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
package org.apache.fineract.infrastructure.recordsearch;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.fineract.infrastructure.core.exception.PlatformApiDataValidationException;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.recordsearch.RecordSearchCatalog.Entity;
import org.apache.fineract.infrastructure.recordsearch.RecordSearchCatalog.Field;
import org.apache.fineract.infrastructure.security.access.AccessLogStore;
import org.apache.fineract.infrastructure.security.access.ClientAddress;
import org.apache.fineract.infrastructure.security.access.IpAccessStore;
import org.apache.fineract.infrastructure.security.exception.NoAuthorizationException;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.useradministration.domain.AppUser;
import org.springframework.stereotype.Component;

@Slf4j
@Path("/v1/recordsearch")
@Component
@Tag(name = "Record Search", description = "One typed search over clients, loans, savings and deposit accounts, their transactions and "
        + "the journal: filters by field and operator, one sort, the fields to return, pages of up to 1,000 rows with a cursor.")
@RequiredArgsConstructor
public class RecordSearchApiResource {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().serializeNulls().create();

    private final PlatformSecurityContext context;
    private final RecordSearchService service;
    private final IpAccessStore accessSettings;
    private final AccessLogStore accessLog;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "What can be searched", operationId = "recordSearchCatalogue", description = "The kinds of record the caller may "
            + "read, each with its fields: name, type (TEXT, ID, INTEGER, NUMBER, DATE, DATETIME, BOOLEAN), whether it can be sorted "
            + "by, the operators it takes, and, for a coded field such as a status or a transaction type, what each code means.")
    public String catalogue() {
        final AppUser user = this.context.authenticatedUser();
        final List<Map<String, Object>> entities = new ArrayList<>();
        for (final Entity entity : RecordSearchCatalog.ENTITIES.values()) {
            if (!mayRead(user, entity)) {
                continue;
            }
            final List<Map<String, Object>> fields = new ArrayList<>();
            for (final Field field : entity.fields()) {
                final Map<String, Object> f = new LinkedHashMap<>();
                f.put("name", field.name());
                f.put("type", field.type().name());
                f.put("sortable", field.sortable());
                f.put("operators", RecordSearchService.operators(field.type()));
                f.put("description", field.description());
                if (field.values() != null) {
                    f.put("values", field.values());
                }
                fields.add(f);
            }
            final Map<String, Object> e = new LinkedHashMap<>();
            e.put("entity", entity.name());
            e.put("description", entity.description());
            e.put("permission", "READ_" + entity.permission());
            e.put("fields", fields);
            entities.add(e);
        }
        final Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("maxLimit", RecordSearchService.MAX_LIMIT);
        answer.put("entities", entities);
        return GSON.toJson(answer);
    }

    @POST
    @Path("{entity}")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Search one kind of record", operationId = "recordSearch", description = "entity: clients, loans, "
            + "savingsaccounts, loantransactions, savingstransactions or journalentries. Body, every part optional: filters (at "
            + "most 20, all must hold): {field, operator, value} - with secondValue for BETWEEN, values (up to 100) for IN, no "
            + "value for EMPTY and NOT_EMPTY, a number of days for LAST_DAYS (up to the business date); sort: {field, order ASC "
            + "or DESC}, by id when left out; fields: the fields to return, all when left out; limit: 1 to 1000, 50 when left "
            + "out; cursor: the nextCursor of the page before; withTotal: true to also count every match. Text compares without "
            + "case; a DATETIME given as a day means the whole UTC day. The answer: entity, count, hasMore, nextCursor (null on "
            + "the last page), total when asked, and items. Paging is by the sort and the id, so a page costs the same however "
            + "deep it is, and rows added meanwhile neither repeat nor go missing; a cursor works only with the filters and sort "
            + "it came from. A user sees rows of their own office and those under it. Needs the entity's READ permission; each "
            + "search is written to the access log when read auditing is on.")
    public String search(@PathParam("entity") @Parameter(description = "entity") final String entityName,
            @RequestBody(description = "The search") final String body) {
        final AppUser user = this.context.authenticatedUser();
        final Entity entity = RecordSearchCatalog.ENTITIES.get(entityName);
        if (entity == null) {
            throw new PlatformApiDataValidationException("validation.msg.recordsearch.entity.unknown",
                    "No such record to search: " + entityName + ". One of " + RecordSearchCatalog.ENTITIES.keySet() + ".", "entity",
                    entityName);
        }
        user.validateHasReadPermission(entity.permission());
        final String answer = this.service.searchJson(entity, body, user.getOffice().getHierarchy(), DateUtils.getBusinessLocalDate());
        logSearch(user, entity, body);
        return answer;
    }

    private static boolean mayRead(final AppUser user, final Entity entity) {
        try {
            user.validateHasReadPermission(entity.permission());
            return true;
        } catch (NoAuthorizationException e) {
            return false;
        }
    }

    private void logSearch(final AppUser user, final Entity entity, final String body) {
        try {
            if (!this.accessSettings.settings().readAuditEnabled()) {
                return;
            }
            final ClientAddress.Current caller = ClientAddress.get();
            this.accessLog.record(AccessLogStore.SEARCH, user.getId(), user.getUsername(), caller == null ? null : caller.ip(),
                    caller == null ? null : caller.userAgent(), entity.name().toUpperCase(java.util.Locale.ROOT), null,
                    "/api/v1/recordsearch/" + entity.name() + " " + (body == null ? "" : body.replaceAll("\\s+", " ")));
        } catch (RuntimeException e) {
            log.warn("Access log: could not record a record search; the search is unaffected", e);
        }
    }
}
