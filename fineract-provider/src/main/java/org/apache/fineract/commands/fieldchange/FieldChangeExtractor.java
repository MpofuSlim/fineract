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
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import org.eclipse.persistence.internal.sessions.AggregateChangeRecord;
import org.eclipse.persistence.internal.sessions.ChangeRecord;
import org.eclipse.persistence.internal.sessions.CollectionChangeRecord;
import org.eclipse.persistence.internal.sessions.DirectToFieldChangeRecord;
import org.eclipse.persistence.internal.sessions.ObjectReferenceChangeRecord;
import org.eclipse.persistence.mappings.DatabaseMapping;
import org.eclipse.persistence.sessions.changesets.ObjectChangeSet;

/**
 * Turns what the persistence layer knows about one updated record (its change set) into field changes.
 *
 * A plain field gives its old and new value. A reference to another record gives the two ids. An embedded part (a
 * loan's terms, an account's summary) is opened and its fields named part.field. A collection gives the ids taken out
 * and the ids put in. A record the same command is creating has no id yet and is given as (new).
 */
public final class FieldChangeExtractor {

    /**
     * Stands for a record the same command is creating, which has no id yet when the record pointing at it is written.
     */
    static final String NEW = "(new)";

    private FieldChangeExtractor() {}

    /**
     * @param entityName
     *            the simple class name of the record
     * @param changeSet
     *            its changes, as computed for the update being written
     * @param idOf
     *            gives the id of a referenced record, or null when it cannot be told
     * @return the changes worth recording, in the order the persistence layer listed them; empty when every change is
     *         one the rules leave out
     */
    public static List<FieldChange> extract(final String entityName, final ObjectChangeSet changeSet, final Function<Object, Object> idOf) {
        final List<FieldChange> changes = new ArrayList<>();
        if (changeSet == null || changeSet.getChanges() == null || FieldChangeRules.isExcludedEntity(entityName)) {
            return changes;
        }
        final String entityId = FieldChangeRules.render(changeSet.getId());
        for (final Object record : changeSet.getChanges()) {
            collect(changes, entityName, entityId, "", (ChangeRecord) record, idOf);
        }
        return changes;
    }

    private static void collect(final List<FieldChange> changes, final String entityName, final String entityId, final String prefix,
            final ChangeRecord record, final Function<Object, Object> idOf) {
        final String attribute = record.getAttribute();
        final String fieldName = prefix + attribute;
        if (FieldChangeRules.isExcludedField(attribute, columnOf(record))) {
            return;
        }
        final boolean hidden = FieldChangeRules.isHidden(entityName, attribute);

        if (record instanceof AggregateChangeRecord embedded) {
            final ObjectChangeSet part = embedded.getChangedObject();
            if (part != null && part.getChanges() != null) {
                for (final Object nested : part.getChanges()) {
                    collect(changes, entityName, entityId, fieldName + ".", (ChangeRecord) nested, idOf);
                }
            }
            return;
        }

        final String oldValue;
        final String newValue;
        if (record instanceof DirectToFieldChangeRecord direct) {
            oldValue = FieldChangeRules.render(direct.getOldValue());
            final String rendered = FieldChangeRules.render(direct.getNewValue());
            // two different values that print alike because they print nothing of themselves still changed
            final boolean opaqueChange = Objects.equals(oldValue, rendered) && FieldChangeRules.isOpaque(direct.getNewValue())
                    && !Objects.equals(direct.getOldValue(), direct.getNewValue());
            newValue = opaqueChange ? "(changed)" : rendered;
        } else if (record instanceof ObjectReferenceChangeRecord reference) {
            oldValue = FieldChangeRules.render(reference.getOldValue() == null ? null : idOf.apply(reference.getOldValue()));
            newValue = referenceTo(reference.getNewValue(), idOf);
        } else if (record instanceof CollectionChangeRecord collection) {
            oldValue = ids(collection.getRemoveObjectList() == null ? null : collection.getRemoveObjectList().keySet());
            newValue = ids(collection.getAddObjectList() == null ? null : collection.getAddObjectList().keySet());
            if (oldValue == null && newValue == null) {
                return;
            }
        } else {
            // a kind of field this record does not open (a map, a transformed value): say that it changed
            oldValue = null;
            newValue = "(changed)";
        }

        if (Objects.equals(oldValue, newValue)) {
            return;
        }
        if (hidden) {
            changes.add(new FieldChange(entityName, entityId, fieldName, FieldChangeRules.HIDDEN, FieldChangeRules.HIDDEN));
        } else {
            changes.add(new FieldChange(entityName, entityId, fieldName, oldValue, newValue));
        }
    }

    private static String columnOf(final ChangeRecord record) {
        final DatabaseMapping mapping = record.getMapping();
        return mapping == null || mapping.getField() == null ? null : mapping.getField().getName();
    }

    /**
     * The id of the record a reference now points at; null for none. A record the same command is creating has no id
     * yet when its owner is written, and is given as {@value #NEW}: it is not "nothing".
     */
    private static String referenceTo(final ObjectChangeSet target, final Function<Object, Object> idOf) {
        if (target == null) {
            return null;
        }
        Object id = target.getId();
        if (id == null && target instanceof org.eclipse.persistence.internal.sessions.ObjectChangeSet known
                && known.getUnitOfWorkClone() != null) {
            id = idOf.apply(known.getUnitOfWorkClone());
        }
        return id == null ? NEW : FieldChangeRules.render(id);
    }

    /**
     * The ids of the records in a collection change, smallest first, comma separated; null for none. Members of a kind
     * the rules leave out (an account's transactions) are not counted. Members the same command is creating have no id
     * yet and are counted at the end: "(new)", "(3 new)".
     */
    private static String ids(final Collection<? extends ObjectChangeSet> members) {
        if (members == null || members.isEmpty()) {
            return null;
        }
        final List<String> known = new ArrayList<>();
        int created = 0;
        for (final ObjectChangeSet member : members) {
            if (FieldChangeRules.isExcludedEntity(simpleName(member.getClassName()))) {
                continue;
            }
            if (member.getId() == null) {
                created++;
            } else {
                known.add(String.valueOf(member.getId()));
            }
        }
        // shorter first, then as text: numeric ids come out in numeric order
        known.sort(Comparator.comparingInt(String::length).thenComparing(Comparator.naturalOrder()));
        if (created == 1) {
            known.add(NEW);
        } else if (created > 1) {
            known.add("(" + created + " new)");
        }
        return known.isEmpty() ? null : FieldChangeRules.render(String.join(", ", known));
    }

    private static String simpleName(final String className) {
        return className == null ? null : className.substring(className.lastIndexOf('.') + 1);
    }
}
