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
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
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
 * and the ids put in.
 */
public final class FieldChangeExtractor {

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
            newValue = FieldChangeRules.render(reference.getNewValue() == null ? null : reference.getNewValue().getId());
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

    /** The ids of the records in a collection change, smallest first as text, comma separated; null for none. */
    private static String ids(final Collection<? extends ObjectChangeSet> members) {
        if (members == null || members.isEmpty()) {
            return null;
        }
        return FieldChangeRules
                .render(members.stream().map(member -> String.valueOf(member.getId())).sorted().collect(Collectors.joining(", ")));
    }
}
