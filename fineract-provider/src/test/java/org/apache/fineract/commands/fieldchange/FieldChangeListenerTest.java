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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import org.apache.fineract.commands.service.SynchronousCommandProcessingService;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.eclipse.persistence.descriptors.ClassDescriptor;
import org.eclipse.persistence.descriptors.DescriptorEvent;
import org.eclipse.persistence.internal.helper.DatabaseField;
import org.eclipse.persistence.internal.sessions.AbstractSession;
import org.eclipse.persistence.internal.sessions.ChangeRecord;
import org.eclipse.persistence.internal.sessions.DirectToFieldChangeRecord;
import org.eclipse.persistence.internal.sessions.ObjectChangeSet;
import org.eclipse.persistence.mappings.DatabaseMapping;
import org.eclipse.persistence.queries.DataModifyQuery;
import org.eclipse.persistence.queries.DataReadQuery;
import org.eclipse.persistence.queries.DatabaseQuery;
import org.eclipse.persistence.sessions.DatabaseRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * When the listener writes, what it writes, and when it stays out of the way. Whether the persistence layer really
 * hands it old values is proved by booting the application, not here.
 */
class FieldChangeListenerTest {

    private static final Long COMMAND = 77L;

    private final List<String> statements = new ArrayList<>();
    private final List<List<Object>> arguments = new ArrayList<>();
    private MockHttpServletRequest request;
    private AbstractSession session;
    private Object settingValue = Boolean.TRUE;
    private int settingReads;
    private FieldChangeListener underTest;

    @BeforeEach
    @SuppressWarnings({ "unchecked", "rawtypes" })
    void setUp() {
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "default", "Default", "Africa/Harare", null));
        this.request = new MockHttpServletRequest();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(this.request));
        this.request.setAttribute(SynchronousCommandProcessingService.COMMAND_SOURCE_ID, COMMAND);

        this.session = mock(AbstractSession.class);
        when(this.session.executeQuery(any(DatabaseQuery.class), anyList())).thenAnswer(invocation -> {
            final DatabaseQuery query = invocation.getArgument(0);
            if (query instanceof DataReadQuery) {
                this.settingReads++;
                final DatabaseRecord row = new DatabaseRecord();
                row.put("enabled", this.settingValue);
                return this.settingValue == null ? new ArrayList<>() : new ArrayList<>(List.of(row));
            }
            this.statements.add(query.getSQLString());
            this.arguments.add(new ArrayList<Object>((List) invocation.getArgument(1)));
            return 1;
        });
        this.underTest = new FieldChangeListener();
    }

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
        ThreadLocalContextUtil.reset();
    }

    @Test
    void anUpdateMadeByACommandIsRecordedAgainstThatCommand() {
        this.underTest.postUpdate(update("Client", 12L, direct("mobileNo", "mobile_no", "0771", "0772")));

        assertThat(this.statements).containsExactly("insert into m_command_field_change (command_source_id, entity_name, entity_id, "
                + "field_name, old_value, new_value) values (#commandId, #entityName, #entityId, #fieldName, #oldValue, #newValue)");
        assertThat(this.arguments.get(0)).containsExactly(COMMAND, "Client", "12", "mobileNo", "0771", "0772");
    }

    @Test
    void aValueThatIsNotThereIsWrittenAsNullAndNeverBound() {
        this.underTest.postUpdate(update("Client", 12L, direct("externalId", "external_id", null, "EXT-1")));

        assertThat(this.statements.get(0)).endsWith("values (#commandId, #entityName, #entityId, #fieldName, null, #newValue)");
        assertThat(this.arguments.get(0)).containsExactly(COMMAND, "Client", "12", "externalId", "EXT-1");
    }

    @Test
    void aRecordTheCommandCreatedHasNoBeforeAndItsUpdatesAreNotRecorded() {
        // the platform writes a new client and then gives it its account number in the same command
        this.underTest.postInsert(insert("Client", 12L));
        this.underTest.postUpdate(update("Client", 12L, direct("accountNumber", "account_no", "tmp-1", "000000012")));
        // a record that was already there is recorded as ever
        this.underTest.postUpdate(update("Client", 13L, direct("mobileNo", "mobile_no", "0771", "0772")));

        assertThat(this.statements).hasSize(1);
        assertThat(this.arguments.get(0)).containsExactly(COMMAND, "Client", "13", "mobileNo", "0771", "0772");
    }

    @Test
    void whatOneCommandCreatedIsNotCarriedIntoTheNext() {
        this.underTest.postInsert(insert("Client", 12L));

        // the next command of a batch request changes that client: it has a before now
        this.request.setAttribute(SynchronousCommandProcessingService.COMMAND_SOURCE_ID, COMMAND + 1);
        this.underTest.postUpdate(update("Client", 12L, direct("mobileNo", "mobile_no", "0771", "0772")));

        assertThat(this.statements).hasSize(1);
        assertThat(this.arguments.get(0).get(0)).isEqualTo(COMMAND + 1);
    }

    @Test
    void anUpdateMadeOutsideACommandIsNotRecorded() {
        this.request.removeAttribute(SynchronousCommandProcessingService.COMMAND_SOURCE_ID);
        this.underTest.postUpdate(update("Client", 12L, direct("mobileNo", "mobile_no", "0771", "0772")));

        // a scheduled job has no request at all
        RequestContextHolder.resetRequestAttributes();
        this.underTest.postUpdate(update("Client", 12L, direct("mobileNo", "mobile_no", "0771", "0772")));

        assertThat(this.statements).isEmpty();
        assertThat(this.settingReads).isZero();
    }

    @Test
    void withTheSettingOffNothingIsRecordedAndTheSettingIsNotReadForEveryUpdate() {
        this.settingValue = Boolean.FALSE;

        this.underTest.postUpdate(update("Client", 12L, direct("mobileNo", "mobile_no", "0771", "0772")));
        this.underTest.postUpdate(update("Client", 13L, direct("mobileNo", "mobile_no", "0773", "0774")));

        assertThat(this.statements).isEmpty();
        assertThat(this.settingReads).isEqualTo(1);
    }

    @Test
    void aCellWithoutTheSettingRowRecords() {
        this.settingValue = null;

        this.underTest.postUpdate(update("Client", 12L, direct("mobileNo", "mobile_no", "0771", "0772")));

        assertThat(this.statements).hasSize(1);
    }

    @Test
    void anExcludedRecordIsNotLookedAtAtAll() {
        this.underTest.postUpdate(update("CommandSource", 77L, direct("status", "status", 1, 2)));

        assertThat(this.statements).isEmpty();
        assertThat(this.settingReads).isZero();
    }

    @Test
    void aCommandRecordsAtMostTheLimitAndSaysThatMoreWereLeftOut() {
        final ChangeRecord[] many = new ChangeRecord[FieldChangeRules.MAX_CHANGES_PER_COMMAND + 50];
        for (int i = 0; i < many.length; i++) {
            many[i] = direct("field" + i, "field_" + i, "a", "b");
        }

        this.underTest.postUpdate(update("LoanProduct", 3L, many));
        // a later update in the same command adds nothing more
        this.underTest.postUpdate(update("Client", 12L, direct("mobileNo", "mobile_no", "0771", "0772")));

        assertThat(this.statements).hasSize(FieldChangeRules.MAX_CHANGES_PER_COMMAND + 1);
        final List<Object> closing = this.arguments.get(FieldChangeRules.MAX_CHANGES_PER_COMMAND);
        assertThat(closing.get(3)).isEqualTo("(more)");
        assertThat((String) closing.get(4)).startsWith("More than " + FieldChangeRules.MAX_CHANGES_PER_COMMAND + " field changes");
    }

    @Test
    void theLimitIsPerCommandNotPerRequest() {
        final ChangeRecord[] many = new ChangeRecord[FieldChangeRules.MAX_CHANGES_PER_COMMAND + 1];
        for (int i = 0; i < many.length; i++) {
            many[i] = direct("field" + i, "field_" + i, "a", "b");
        }
        this.underTest.postUpdate(update("LoanProduct", 3L, many));
        this.statements.clear();

        // the next command of a batch request starts its own count
        this.request.setAttribute(SynchronousCommandProcessingService.COMMAND_SOURCE_ID, COMMAND + 1);
        this.underTest.postUpdate(update("Client", 12L, direct("mobileNo", "mobile_no", "0771", "0772")));

        assertThat(this.statements).hasSize(1);
        assertThat(this.arguments.get(this.arguments.size() - 1).get(0)).isEqualTo(COMMAND + 1);
    }

    @Test
    void aCommandThatIsTriedAgainStartsAfreshInItsNewTransaction() {
        final ChangeRecord[] many = new ChangeRecord[FieldChangeRules.MAX_CHANGES_PER_COMMAND + 1];
        for (int i = 0; i < many.length; i++) {
            many[i] = direct("field" + i, "field_" + i, "a", "b");
        }
        // the first attempt creates a record and fills its allowance, then fails on a lock and is rolled back
        this.underTest.postInsert(insert("Client", 12L));
        this.underTest.postUpdate(update("LoanProduct", 3L, many));
        this.statements.clear();
        this.arguments.clear();

        // the same command, tried again: a new transaction, so a new session
        final AbstractSession firstAttempt = this.session;
        this.session = mock(AbstractSession.class);
        when(this.session.executeQuery(any(DatabaseQuery.class), anyList())).thenAnswer(invocation -> {
            final DatabaseQuery query = invocation.getArgument(0);
            final List<?> queryArguments = invocation.getArgument(1);
            return firstAttempt.executeQuery(query, queryArguments);
        });
        this.underTest.postUpdate(update("Client", 12L, direct("mobileNo", "mobile_no", "0771", "0772")));

        // neither the failed attempt's count nor what it created is held against the new one
        assertThat(this.statements).hasSize(1);
        assertThat(this.arguments.get(0)).containsExactly(COMMAND, "Client", "12", "mobileNo", "0771", "0772");
    }

    @Test
    void aFaultInWorkingOutTheChangesDoesNotFailTheUpdate() {
        final DescriptorEvent event = update("Client", 12L, direct("mobileNo", "mobile_no", "0771", "0772"));
        when(event.getChangeSet()).thenThrow(new IllegalStateException("no change set for you"));

        assertThatCode(() -> this.underTest.postUpdate(event)).doesNotThrowAnyException();
        verify(this.session, never()).executeQuery(any(DataModifyQuery.class), anyList());
    }

    // ---- stand-ins -------------------------------------------------------------------------------------------------

    private DescriptorEvent update(final String entity, final Long id, final ChangeRecord... records) {
        final ObjectChangeSet changeSet = mock(ObjectChangeSet.class);
        when(changeSet.getId()).thenReturn(id);
        when(changeSet.getChanges()).thenReturn(new ArrayList<>(List.of(records)));
        final ClassDescriptor descriptor = mock(ClassDescriptor.class);
        when(descriptor.getJavaClass()).thenAnswer(invocation -> classNamed(entity));
        final DescriptorEvent event = mock(DescriptorEvent.class);
        when(event.getDescriptor()).thenReturn(descriptor);
        when(event.getSession()).thenReturn(this.session);
        when(event.getChangeSet()).thenReturn(changeSet);
        return event;
    }

    private DescriptorEvent insert(final String entity, final Long id) {
        final Object created = new Object();
        when(this.session.getId(created)).thenReturn(id);
        final ClassDescriptor descriptor = mock(ClassDescriptor.class);
        when(descriptor.getJavaClass()).thenAnswer(invocation -> classNamed(entity));
        final DescriptorEvent event = mock(DescriptorEvent.class);
        when(event.getDescriptor()).thenReturn(descriptor);
        when(event.getSession()).thenReturn(this.session);
        when(event.getObject()).thenReturn(created);
        return event;
    }

    private static DirectToFieldChangeRecord direct(final String attribute, final String column, final Object oldValue,
            final Object newValue) {
        final DatabaseMapping mapping = mock(DatabaseMapping.class);
        when(mapping.getField()).thenReturn(new DatabaseField(column));
        final DirectToFieldChangeRecord record = mock(DirectToFieldChangeRecord.class);
        when(record.getAttribute()).thenReturn(attribute);
        when(record.getMapping()).thenReturn(mapping);
        when(record.getOldValue()).thenReturn(oldValue);
        when(record.getNewValue()).thenReturn(newValue);
        return record;
    }

    /** A class whose simple name is the one asked for: the listener goes by simple name only. */
    private static Class<?> classNamed(final String simpleName) {
        return switch (simpleName) {
            case "Client" -> Client.class;
            case "LoanProduct" -> LoanProduct.class;
            case "CommandSource" -> CommandSource.class;
            default -> throw new IllegalArgumentException(simpleName);
        };
    }

    private static final class Client {}

    private static final class LoanProduct {}

    private static final class CommandSource {}
}
