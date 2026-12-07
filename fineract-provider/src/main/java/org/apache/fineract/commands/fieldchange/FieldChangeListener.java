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
package org.apache.fineract.commands.fieldchange;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import lombok.extern.slf4j.Slf4j;
import org.apache.fineract.commands.service.SynchronousCommandProcessingService;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.domain.FineractRequestContextHolder;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.eclipse.persistence.descriptors.DescriptorEvent;
import org.eclipse.persistence.descriptors.DescriptorEventAdapter;
import org.eclipse.persistence.internal.sessions.AbstractSession;
import org.eclipse.persistence.queries.DataModifyQuery;
import org.eclipse.persistence.queries.DataReadQuery;
import org.eclipse.persistence.queries.ObjectLevelModifyQuery;
import org.eclipse.persistence.sessions.DataRecord;
import org.eclipse.persistence.sessions.changesets.ObjectChangeSet;

/**
 * Records, for every record a command updates, each field's value before and after (BR comparison row 268).
 *
 * The audit trail kept what a command was sent. For "set the limit to 500" that is the new value only: what the limit
 * was before is gone the moment the update is written. The persistence layer knows both when it writes an update, and
 * tells its listeners; this one writes them down, in the same transaction as the update, so a change and its record are
 * saved together or not at all.
 *
 * Only updates made while a command is being processed are recorded, against that command's audit row. Scheduled jobs
 * run no command and record nothing: they touch records in their thousands, and what they do is their own log.
 *
 * A fault in working out what changed never fails the command: it is logged and the update goes on unrecorded. A failed
 * write of a row is different. The database has already given the transaction up by then, so the command fails with it,
 * which is also the right outcome: the change is not saved without its record.
 *
 * It cannot see an update the application makes with plain SQL instead of through the persistence layer.
 */
@Slf4j
public class FieldChangeListener extends DescriptorEventAdapter {

    /** How long the answer to "is the record switched on" is reused, per tenant. */
    static final long SETTING_CACHE_MILLIS = 30_000L;

    private static final String STATE_ATTRIBUTE = "fieldChangeCommandState";
    private static final String TABLE = "m_command_field_change";

    private final FineractRequestContextHolder requestContext = new FineractRequestContextHolder();
    private final Map<String, CachedSetting> settings = new ConcurrentHashMap<>();
    private final AtomicLong lastFaultLoggedAt = new AtomicLong();

    private record CachedSetting(boolean enabled, long readAt) {
    }

    /**
     * What the listener keeps about the command being processed: for each transaction that works on it, the records it
     * created and the rows written. Kept per transaction because a command that is tried again after a lock failure
     * runs in a new one, and what the failed attempt created and wrote went with its rollback.
     */
    private record CommandState(Long commandId, Map<Object, Progress> byTransaction) {
    }

    private static final class Progress {

        private final Set<String> created = new BoundedSet(FieldChangeRules.MAX_CREATED_REMEMBERED);
        private int written;
    }

    /** A set that stops growing at a limit, so a bulk import cannot make one request hold its whole content. */
    private static final class BoundedSet extends HashSet<String> {

        private static final long serialVersionUID = 1L;
        private final int limit;

        private BoundedSet(final int limit) {
            this.limit = limit;
        }

        @Override
        public boolean add(final String key) {
            return size() < this.limit && super.add(key);
        }
    }

    /**
     * Remembers a record the command creates. The platform often writes a record and then updates it in the same
     * command (to give it its account number, say); such a record has no "before", and what it was created with is
     * already in the audit entry.
     */
    @Override
    public void postInsert(final DescriptorEvent event) {
        try {
            final Long commandId = currentCommandId();
            if (commandId == null) {
                return;
            }
            final String entityName = event.getDescriptor().getJavaClass().getSimpleName();
            if (FieldChangeRules.isExcludedEntity(entityName)) {
                return;
            }
            final AbstractSession session = event.getSession();
            final Object id = idOf(session, event.getObject());
            if (id != null) {
                progressOf(commandId, session).created.add(key(entityName, id));
            }
        } catch (final RuntimeException e) {
            log.debug("A created record could not be remembered; its updates in this command will be recorded", e);
        }
    }

    @Override
    public void postUpdate(final DescriptorEvent event) {
        try {
            record(event);
        } catch (final RuntimeException e) {
            // said once a minute, not once a row
            final long now = System.currentTimeMillis();
            final long last = this.lastFaultLoggedAt.get();
            if (now - last > 60_000L && this.lastFaultLoggedAt.compareAndSet(last, now)) {
                log.error("Field changes could not be recorded for an update of {}", event.getDescriptor().getJavaClass().getSimpleName(),
                        e);
            }
        }
    }

    private void record(final DescriptorEvent event) {
        final Long commandId = currentCommandId();
        if (commandId == null) {
            return;
        }
        final String entityName = event.getDescriptor().getJavaClass().getSimpleName();
        if (FieldChangeRules.isExcludedEntity(entityName)) {
            return;
        }
        final AbstractSession session = event.getSession();
        if (!isEnabled(session)) {
            return;
        }
        final ObjectChangeSet changeSet = changeSetOf(event);
        if (changeSet == null) {
            return;
        }
        final Progress progress = progressOf(commandId, session);
        if (progress.created.contains(key(entityName, changeSet.getId()))) {
            return;
        }
        final List<FieldChange> changes = FieldChangeExtractor.extract(entityName, changeSet, referenced -> idOf(session, referenced));
        if (changes.isEmpty() || progress.written > FieldChangeRules.MAX_CHANGES_PER_COMMAND) {
            // nothing to write, or the closing row is written and nothing more is for this command
            return;
        }
        for (final FieldChange change : changes) {
            if (progress.written >= FieldChangeRules.MAX_CHANGES_PER_COMMAND) {
                insert(session, commandId, new FieldChange(entityName, change.entityId(), "(more)", null,
                        "More than " + FieldChangeRules.MAX_CHANGES_PER_COMMAND + " field changes; the rest are not recorded"));
                progress.written++;
                break;
            }
            insert(session, commandId, change);
            progress.written++;
        }
    }

    private static String key(final String entityName, final Object id) {
        return entityName + "#" + id;
    }

    /**
     * The listener's notes for this command in this transaction, kept with the request. Another command of the same
     * request (a batch) starts afresh, and so does another attempt at the same command.
     *
     * The session an event carries is the unit of work of the transaction that is writing, one object for as long as
     * the transaction lasts. It is held weakly: the notes must not keep a finished transaction's records in memory.
     */
    private Progress progressOf(final Long commandId, final AbstractSession session) {
        CommandState state = this.requestContext.getAttribute(STATE_ATTRIBUTE) instanceof CommandState held
                && held.commandId().equals(commandId) ? held : null;
        if (state == null) {
            state = new CommandState(commandId, new WeakHashMap<>());
            this.requestContext.setAttribute(STATE_ATTRIBUTE, state);
        }
        return state.byTransaction().computeIfAbsent(session, transaction -> new Progress());
    }

    private Long currentCommandId() {
        final Object id = this.requestContext.getAttribute(SynchronousCommandProcessingService.COMMAND_SOURCE_ID);
        return id instanceof Long value ? value : null;
    }

    private static ObjectChangeSet changeSetOf(final DescriptorEvent event) {
        final ObjectChangeSet onEvent = event.getChangeSet();
        if (onEvent != null) {
            return onEvent;
        }
        return event.getQuery() instanceof ObjectLevelModifyQuery query ? query.getObjectChangeSet() : null;
    }

    private static Object idOf(final AbstractSession session, final Object referenced) {
        try {
            return session.getId(referenced);
        } catch (final RuntimeException e) {
            return null;
        }
    }

    /**
     * Whether the tenant has the record switched on, read through the session at most once in
     * {@value #SETTING_CACHE_MILLIS} ms. A tenant whose setting cannot be read is treated as on: a record that stops
     * silently is worse than one that was meant to be off for half a minute.
     */
    private boolean isEnabled(final AbstractSession session) {
        final FineractPlatformTenant tenant = ThreadLocalContextUtil.getTenant();
        final String key = tenant == null ? "" : tenant.getTenantIdentifier();
        final long now = System.currentTimeMillis();
        final CachedSetting cached = this.settings.get(key);
        if (cached != null && now - cached.readAt() < SETTING_CACHE_MILLIS) {
            return cached.enabled();
        }
        boolean enabled = true;
        final DataReadQuery query = new DataReadQuery("select enabled from c_configuration where name = #name");
        query.addArgument("name");
        final List<?> rows = (List<?>) session.executeQuery(query, List.of(FieldChangeRules.CONFIGURATION_NAME));
        if (rows != null && !rows.isEmpty() && rows.get(0) instanceof DataRecord row) {
            final Object value = row.get("enabled");
            enabled = !(Boolean.FALSE.equals(value) || (value instanceof Number number && number.intValue() == 0));
        }
        this.settings.put(key, new CachedSetting(enabled, now));
        return enabled;
    }

    /**
     * One row, on the connection and in the transaction that is writing the update. A null value is written as the word
     * null in the statement, never bound, so the driver is not asked to guess a type for it.
     */
    private static void insert(final AbstractSession session, final Long commandId, final FieldChange change) {
        final List<Object> arguments = new ArrayList<>(6);
        final DataModifyQuery query = new DataModifyQuery();
        final StringBuilder sql = new StringBuilder("insert into ").append(TABLE)
                .append(" (command_source_id, entity_name, entity_id, field_name, old_value, new_value) values (#commandId, #entityName, ");
        query.addArgument("commandId");
        arguments.add(commandId);
        query.addArgument("entityName");
        arguments.add(change.entityName());
        append(sql, query, arguments, "entityId", change.entityId());
        sql.append(", #fieldName, ");
        query.addArgument("fieldName");
        arguments.add(change.fieldName());
        append(sql, query, arguments, "oldValue", change.oldValue());
        sql.append(", ");
        append(sql, query, arguments, "newValue", change.newValue());
        sql.append(")");
        query.setSQLString(sql.toString());
        session.executeQuery(query, arguments);
    }

    private static void append(final StringBuilder sql, final DataModifyQuery query, final List<Object> arguments, final String name,
            final String value) {
        if (value == null) {
            sql.append("null");
            return;
        }
        sql.append('#').append(name);
        query.addArgument(name);
        arguments.add(value);
    }
}
