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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.persistence.internal.helper.DatabaseField;
import org.eclipse.persistence.internal.sessions.AggregateChangeRecord;
import org.eclipse.persistence.internal.sessions.ChangeRecord;
import org.eclipse.persistence.internal.sessions.CollectionChangeRecord;
import org.eclipse.persistence.internal.sessions.DirectToFieldChangeRecord;
import org.eclipse.persistence.internal.sessions.ObjectReferenceChangeRecord;
import org.eclipse.persistence.internal.sessions.TransformationMappingChangeRecord;
import org.eclipse.persistence.mappings.DatabaseMapping;
import org.eclipse.persistence.sessions.changesets.ObjectChangeSet;
import org.junit.jupiter.api.Test;

/**
 * What is taken from a record's change set. The change records are stand-ins shaped like the persistence layer's own;
 * that the real ones carry old values is proved by the boot test, not here.
 */
class FieldChangeExtractorTest {

    @Test
    void aPlainFieldGivesItsOldAndNewValue() {
        final ObjectChangeSet changeSet = changeSet(12L, direct("mobileNo", "mobile_no", "+263771234567", "+263777654321"),
                direct("displayName", "display_name", "T Moyo", "Tendai Moyo"));

        assertThat(FieldChangeExtractor.extract("Client", changeSet, x -> null)).containsExactly(
                new FieldChange("Client", "12", "mobileNo", "+263771234567", "+263777654321"),
                new FieldChange("Client", "12", "displayName", "T Moyo", "Tendai Moyo"));
    }

    @Test
    void aFieldSetForTheFirstTimeOrClearedHasNoValueOnThatSide() {
        final ObjectChangeSet changeSet = changeSet(12L, direct("externalId", "external_id", null, "EXT-1"),
                direct("middlename", "middlename", "K", null));

        assertThat(FieldChangeExtractor.extract("Client", changeSet, x -> null)).containsExactly(
                new FieldChange("Client", "12", "externalId", null, "EXT-1"), new FieldChange("Client", "12", "middlename", "K", null));
    }

    @Test
    void bookkeepingAndDerivedFieldsAreLeftOutAndSoIsAFieldThatDidNotMove() {
        final ObjectChangeSet changeSet = changeSet(7L, direct("version", "version", 3, 4),
                direct("lastModifiedDate", "last_modified_on_utc", "then", "now"),
                direct("accountBalance", "account_balance_derived", new BigDecimal("10"), new BigDecimal("60")),
                direct("nominalAnnualInterestRate", "nominal_annual_interest_rate", new BigDecimal("5.000000"), new BigDecimal("5.000000")),
                direct("minRequiredBalance", "min_required_balance", new BigDecimal("0"), new BigDecimal("25")));

        assertThat(FieldChangeExtractor.extract("SavingsAccount", changeSet, x -> null))
                .containsExactly(new FieldChange("SavingsAccount", "7", "minRequiredBalance", "0", "25"));
    }

    @Test
    void aSecretIsRecordedAsChangedAndNeverAsWhatItWas() {
        final ObjectChangeSet changeSet = changeSet(4L, direct("password", "password", "{bcrypt}old", "{bcrypt}new"),
                direct("email", "email", "a@example.com", "b@example.com"));

        assertThat(FieldChangeExtractor.extract("AppUser", changeSet, x -> null)).containsExactly(
                new FieldChange("AppUser", "4", "password", "(hidden)", "(hidden)"),
                new FieldChange("AppUser", "4", "email", "a@example.com", "b@example.com"));
    }

    @Test
    void theSameNumberAtAnotherScaleIsNotAChange() {
        // a request says 5, the column gives back 5.000000: nothing changed, and nothing is recorded
        final ObjectChangeSet changeSet = changeSet(5L,
                direct("nominalAnnualInterestRate", "nominal_annual_interest_rate", new BigDecimal("5.000000"), new BigDecimal("5")),
                direct("minRequiredBalance", "min_required_balance", new BigDecimal("0.000000"), new BigDecimal("25")));

        assertThat(FieldChangeExtractor.extract("SavingsProduct", changeSet, x -> null))
                .containsExactly(new FieldChange("SavingsProduct", "5", "minRequiredBalance", "0", "25"));
    }

    @Test
    void twoValuesThatPrintAlikeAreStillRecordedAsAChange() {
        final ObjectChangeSet changeSet = changeSet(2L, direct("window", "time_window", new Object(), new Object()));

        assertThat(FieldChangeExtractor.extract("Holiday", changeSet, x -> null))
                .containsExactly(new FieldChange("Holiday", "2", "window", "(Object)", "(changed)"));
    }

    @Test
    void aReferenceToAnotherRecordGivesTheTwoIds() {
        final Object oldStaff = new Object();
        final ObjectChangeSet newStaff = mock(ObjectChangeSet.class);
        when(newStaff.getId()).thenReturn(9L);
        final ObjectReferenceChangeRecord staff = mock(ObjectReferenceChangeRecord.class);
        when(staff.getAttribute()).thenReturn("staff");
        when(staff.getOldValue()).thenReturn(oldStaff);
        when(staff.getNewValue()).thenReturn(newStaff);
        final ObjectReferenceChangeRecord cleared = mock(ObjectReferenceChangeRecord.class);
        when(cleared.getAttribute()).thenReturn("gender");
        when(cleared.getOldValue()).thenReturn(oldStaff);
        when(cleared.getNewValue()).thenReturn(null);

        assertThat(FieldChangeExtractor.extract("Client", changeSet(12L, staff, cleared), referenced -> referenced == oldStaff ? 3L : null))
                .containsExactly(new FieldChange("Client", "12", "staff", "3", "9"), new FieldChange("Client", "12", "gender", "3", null));
    }

    @Test
    void anEmbeddedPartIsOpenedAndItsFieldsNamedPartDotField() {
        final ObjectChangeSet terms = changeSet(null,
                direct("principal", "principal_amount", new BigDecimal("1000"), new BigDecimal("1500")),
                direct("totalOutstanding", "total_outstanding_derived", new BigDecimal("900"), new BigDecimal("1400")));
        final AggregateChangeRecord embedded = mock(AggregateChangeRecord.class);
        when(embedded.getAttribute()).thenReturn("loanRepaymentScheduleDetail");
        when(embedded.getChangedObject()).thenReturn(terms);

        assertThat(FieldChangeExtractor.extract("Loan", changeSet(31L, embedded), x -> null))
                .containsExactly(new FieldChange("Loan", "31", "loanRepaymentScheduleDetail.principal", "1000", "1500"));
    }

    @Test
    void aCollectionGivesTheIdsTakenOutAndPutIn() {
        // built first: a stand-in cannot be made while another is being told what to answer
        final var removed = members(2L);
        final var added = members(5L, 3L);
        final var none = members();
        final CollectionChangeRecord roles = mock(CollectionChangeRecord.class);
        when(roles.getAttribute()).thenReturn("roles");
        when(roles.getRemoveObjectList()).thenReturn(removed);
        when(roles.getAddObjectList()).thenReturn(added);
        final CollectionChangeRecord untouched = mock(CollectionChangeRecord.class);
        when(untouched.getAttribute()).thenReturn("offices");
        when(untouched.getRemoveObjectList()).thenReturn(none);
        when(untouched.getAddObjectList()).thenReturn(none);

        assertThat(FieldChangeExtractor.extract("AppUser", changeSet(4L, roles, untouched), x -> null))
                .containsExactly(new FieldChange("AppUser", "4", "roles", "2", "3, 5"));
    }

    @Test
    void collectionIdsComeOutInNumericOrder() {
        final var added = members(10L, 9L, 100L);
        final CollectionChangeRecord roles = mock(CollectionChangeRecord.class);
        when(roles.getAttribute()).thenReturn("roles");
        when(roles.getAddObjectList()).thenReturn(added);

        assertThat(FieldChangeExtractor.extract("AppUser", changeSet(4L, roles), x -> null))
                .containsExactly(new FieldChange("AppUser", "4", "roles", null, "9, 10, 100"));
    }

    @Test
    void aMemberTheCommandIsCreatingHasNoIdYetAndIsCountedAsNew() {
        final var one = members(7L, null);
        final var several = members(null, null, null);
        final CollectionChangeRecord charges = mock(CollectionChangeRecord.class);
        when(charges.getAttribute()).thenReturn("charges");
        when(charges.getAddObjectList()).thenReturn(one);
        final CollectionChangeRecord notes = mock(CollectionChangeRecord.class);
        when(notes.getAttribute()).thenReturn("notes");
        when(notes.getAddObjectList()).thenReturn(several);

        assertThat(FieldChangeExtractor.extract("Loan", changeSet(31L, charges, notes), x -> null)).containsExactly(
                new FieldChange("Loan", "31", "charges", null, "7, (new)"), new FieldChange("Loan", "31", "notes", null, "(3 new)"));
    }

    @Test
    void aCollectionOfRecordsTheRulesLeaveOutIsNotRecorded() {
        // a deposit puts a transaction in the account's list; transactions are their own record
        final var added = membersOf("org.apache.fineract.portfolio.savings.domain.SavingsAccountTransaction", new Long[] { null });
        final var mixedAdded = membersOf("org.apache.fineract.portfolio.savings.domain.SavingsAccountTransaction", 40L);
        mixedAdded.putAll(membersOf("org.apache.fineract.portfolio.savings.domain.SavingsAccountCharge", 8L));
        final CollectionChangeRecord transactions = mock(CollectionChangeRecord.class);
        when(transactions.getAttribute()).thenReturn("transactions");
        when(transactions.getAddObjectList()).thenReturn(added);
        final CollectionChangeRecord mixed = mock(CollectionChangeRecord.class);
        when(mixed.getAttribute()).thenReturn("mixed");
        when(mixed.getAddObjectList()).thenReturn(mixedAdded);

        assertThat(FieldChangeExtractor.extract("SavingsAccount", changeSet(11L, transactions, mixed), x -> null))
                .containsExactly(new FieldChange("SavingsAccount", "11", "mixed", null, "8"));
    }

    @Test
    void aReferenceToARecordTheCommandIsCreatingIsNewNotNothing() {
        final Object image = new Object();
        final Object address = new Object();
        final ObjectReferenceChangeRecord unsaved = reference("image", null, pointingAt(null, image));
        final ObjectReferenceChangeRecord saved = reference("address", null, pointingAt(null, address));

        // the address has been written by the time its owner is; the image has not
        assertThat(FieldChangeExtractor.extract("Client", changeSet(12L, unsaved, saved), referenced -> referenced == address ? 55L : null))
                .containsExactly(new FieldChange("Client", "12", "image", null, "(new)"),
                        new FieldChange("Client", "12", "address", null, "55"));
    }

    @Test
    void aKindOfFieldThatIsNotOpenedIsStillSaidToHaveChanged() {
        final TransformationMappingChangeRecord other = mock(TransformationMappingChangeRecord.class);
        when(other.getAttribute()).thenReturn("schedule");

        assertThat(FieldChangeExtractor.extract("Holiday", changeSet(2L, other), x -> null))
                .containsExactly(new FieldChange("Holiday", "2", "schedule", null, "(changed)"));
    }

    @Test
    void anExcludedRecordOrAnEmptyChangeSetGivesNothing() {
        final ObjectChangeSet changeSet = changeSet(1L, direct("status", "status", 1, 2));

        assertThat(FieldChangeExtractor.extract("CommandSource", changeSet, x -> null)).isEmpty();
        assertThat(FieldChangeExtractor.extract("Client", null, x -> null)).isEmpty();
        assertThat(FieldChangeExtractor.extract("Client", changeSet(1L), x -> null)).isEmpty();
    }

    // ---- stand-ins -------------------------------------------------------------------------------------------------

    private static ObjectChangeSet changeSet(final Object id, final ChangeRecord... records) {
        final ObjectChangeSet changeSet = mock(ObjectChangeSet.class);
        when(changeSet.getId()).thenReturn(id);
        when(changeSet.getChanges()).thenReturn(new ArrayList<>(List.of(records)));
        return changeSet;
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

    private static Map<org.eclipse.persistence.internal.sessions.ObjectChangeSet, org.eclipse.persistence.internal.sessions.ObjectChangeSet> members(
            final Long... ids) {
        return membersOf("org.apache.fineract.useradministration.domain.Role", ids);
    }

    private static Map<org.eclipse.persistence.internal.sessions.ObjectChangeSet, org.eclipse.persistence.internal.sessions.ObjectChangeSet> membersOf(
            final String className, final Long... ids) {
        final Map<org.eclipse.persistence.internal.sessions.ObjectChangeSet, org.eclipse.persistence.internal.sessions.ObjectChangeSet> members = new LinkedHashMap<>();
        for (final Long id : ids) {
            final org.eclipse.persistence.internal.sessions.ObjectChangeSet member = mock(
                    org.eclipse.persistence.internal.sessions.ObjectChangeSet.class);
            when(member.getId()).thenReturn(id);
            when(member.getClassName()).thenReturn(className);
            members.put(member, member);
        }
        return members;
    }

    /** The change set of a referenced record: its id when it has one, and the record itself. */
    private static org.eclipse.persistence.internal.sessions.ObjectChangeSet pointingAt(final Long id, final Object referenced) {
        final org.eclipse.persistence.internal.sessions.ObjectChangeSet target = mock(
                org.eclipse.persistence.internal.sessions.ObjectChangeSet.class);
        when(target.getId()).thenReturn(id);
        when(target.getUnitOfWorkClone()).thenReturn(referenced);
        return target;
    }

    private static ObjectReferenceChangeRecord reference(final String attribute, final Object oldValue,
            final org.eclipse.persistence.internal.sessions.ObjectChangeSet newValue) {
        final ObjectReferenceChangeRecord record = mock(ObjectReferenceChangeRecord.class);
        when(record.getAttribute()).thenReturn(attribute);
        when(record.getOldValue()).thenReturn(oldValue);
        when(record.getNewValue()).thenReturn(newValue);
        return record;
    }
}
