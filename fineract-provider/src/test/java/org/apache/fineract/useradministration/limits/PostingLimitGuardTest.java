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
package org.apache.fineract.useradministration.limits;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gson.JsonParser;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.apache.fineract.commands.domain.CommandSource;
import org.apache.fineract.commands.service.CommandPostingGuard.LimitBreach;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.useradministration.domain.AppUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PostingLimitGuardTest {

    private LimitStore store;
    private PostingLimitGuard guard;
    private AppUser teller;

    @BeforeEach
    void setUp() {
        store = mock(LimitStore.class);
        guard = new PostingLimitGuard(store, null, null);
        teller = mock(AppUser.class);
        when(teller.getId()).thenReturn(9L);
        when(store.savingsCurrency(4L)).thenReturn(Optional.of("USD"));
        when(store.parkable(any())).thenReturn(true);
    }

    @Test
    void aWithdrawalAboveTheUsersLimitIsABreach() {
        limit("WITHDRAWAL", "USD", "1000");
        final LimitBreach breach = guard.check(source("SAVINGSACCOUNT", "WITHDRAWAL"), savings(4L, "{\"transactionAmount\":1500}"), null,
                teller);
        assertEquals("WITHDRAWAL", breach.limitType());
        assertEquals(0, new BigDecimal("1500").compareTo(breach.amount()));
        assertEquals(true, breach.parkable());
    }

    @Test
    void aWithdrawalAtTheLimitOrWithNoLimitPasses() {
        limit("WITHDRAWAL", "USD", "1000");
        assertNull(guard.check(source("SAVINGSACCOUNT", "WITHDRAWAL"), savings(4L, "{\"transactionAmount\":1000}"), null, teller));
        assertNull(guard.check(source("SAVINGSACCOUNT", "DEPOSIT"), savings(4L, "{\"transactionAmount\":99999}"), null, teller));
    }

    @Test
    void commandsThatPostNothingAreNotMeasured() {
        assertNull(guard.check(source("CLIENT", "CREATE"), JsonCommand.from("{}"), null, teller));
        assertNull(guard.check(source("SAVINGSACCOUNT", "CLOSE"), savings(4L, "{}"), null, teller));
    }

    @Test
    void aBulkTransferIsMeasuredByItsTotal() {
        limit("TRANSFER", "USD", "500");
        final String json = "{\"fromAccountId\":4,\"transfers\":[{\"toAccountId\":5,\"transferAmount\":300},"
                + "{\"toAccountId\":6,\"transferAmount\":\"250\"}]}";
        final LimitBreach breach = guard.check(source("BULKTRANSFER", "CREATE"), command(json, null, null, null), null, teller);
        assertEquals(0, new BigDecimal("550").compareTo(breach.amount()));
    }

    @Test
    void aJournalEntryIsMeasuredByItsCredits() {
        limit("JOURNAL_ENTRY", "ZWG", "100");
        final String json = "{\"currencyCode\":\"ZWG\",\"credits\":[{\"glAccountId\":1,\"amount\":80},{\"glAccountId\":2,\"amount\":40}],"
                + "\"debits\":[{\"glAccountId\":3,\"amount\":120}]}";
        final LimitBreach breach = guard.check(source("JOURNALENTRY", "CREATE"), command(json, null, null, null), null, teller);
        assertEquals("ZWG", breach.currencyCode());
        assertEquals(0, new BigDecimal("120").compareTo(breach.amount()));
    }

    @Test
    void aLoanApprovalAboveTheClientsExposureLimitIsRefusedWhoeverApproves() {
        when(store.loan(3L)).thenReturn(Optional.of(new LimitStore.LoanFacts(11L, "USD", new BigDecimal("5000"), new BigDecimal("5000"),
                BigDecimal.ZERO)));
        when(store.legalFormOrNull(11L)).thenReturn(1);
        when(store.exposureLimitFor("USD", 1)).thenReturn(Optional.of(new BigDecimal("8000")));
        when(store.exposure(11L)).thenReturn(List.of(new LimitStore.Exposure("USD", new BigDecimal("4000"), new BigDecimal("5000"),
                BigDecimal.ZERO, new BigDecimal("9000"))));

        final ClientExposureExceededException exception = assertThrows(ClientExposureExceededException.class,
                () -> guard.check(source("LOAN", "APPROVE"), command("{}", 3L, null, 3L), null, teller));
        assertEquals("error.msg.client.exposure.limit.exceeded", exception.getGlobalisationMessageCode());
        verify(store).lockClient(11L);
    }

    @Test
    void aLoanApprovalIsMeasuredByTheApprovedAmountAgainstTheApproversLimit() {
        when(store.loan(3L)).thenReturn(Optional.of(new LimitStore.LoanFacts(11L, "USD", new BigDecimal("5000"), new BigDecimal("4000"),
                BigDecimal.ZERO)));
        when(store.exposureLimitFor(eq("USD"), any())).thenReturn(Optional.empty());
        limit("LOAN_APPROVAL", "USD", "4500");
        assertNull(guard.check(source("LOAN", "APPROVE"), command("{\"approvedLoanAmount\":4000}", 3L, null, 3L), null, teller));
        final LimitBreach breach = guard.check(source("LOAN", "APPROVE"), command("{\"approvedLoanAmount\":4800}", 3L, null, 3L), null, teller);
        assertEquals("LOAN_APPROVAL", breach.limitType());
    }

    private void limit(final String type, final String currency, final String amount) {
        when(store.effectiveLimit(anyLong(), eq(type), eq(currency)))
                .thenReturn(Optional.of(new LimitStore.EffectiveLimit(type, currency, new BigDecimal(amount), "ROLE", "Teller")));
    }

    private static CommandSource source(final String entity, final String action) {
        return CommandSource.builder().entityName(entity).actionName(action).commandAsJson("{}").build();
    }

    private static JsonCommand savings(final Long savingsId, final String json) {
        return command(json, savingsId, savingsId, null);
    }

    private static JsonCommand command(final String json, final Long resourceId, final Long savingsId, final Long loanId) {
        return JsonCommand.from(json, JsonParser.parseString(json), new FromJsonHelper(), null, resourceId, null, null, null, loanId,
                savingsId, null, null, null, null, null, null, null);
    }
}
