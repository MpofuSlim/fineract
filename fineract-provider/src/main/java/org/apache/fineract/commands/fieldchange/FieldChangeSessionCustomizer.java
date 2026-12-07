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

import org.eclipse.persistence.descriptors.ClassDescriptor;
import org.eclipse.persistence.sessions.Session;
import org.eclipse.persistence.sessions.SessionCustomizer;

/**
 * Puts the field-change listener on every kind of record the rules do not leave out. The persistence layer creates this
 * itself, by class name, when it starts (see {@link FieldChangeCustomizer}).
 */
public class FieldChangeSessionCustomizer implements SessionCustomizer {

    @Override
    public void customize(final Session session) {
        final FieldChangeListener listener = new FieldChangeListener();
        for (final ClassDescriptor descriptor : session.getDescriptors().values()) {
            // an embedded part is written with the record it belongs to, and reported as part of that record's changes
            if (descriptor.isAggregateDescriptor() || descriptor.isAggregateCollectionDescriptor()) {
                continue;
            }
            // a descriptor with no class behind it has no name to go by; isExcludedEntity leaves it out
            final Class<?> type = descriptor.getJavaClass();
            if (FieldChangeRules.isExcludedEntity(type == null ? null : type.getSimpleName())) {
                continue;
            }
            descriptor.getEventManager().addListener(listener);
        }
    }
}
