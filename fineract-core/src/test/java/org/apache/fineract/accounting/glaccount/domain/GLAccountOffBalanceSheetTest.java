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
package org.apache.fineract.accounting.glaccount.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import org.apache.fineract.accounting.glaccount.exception.GLAccountOffBalanceSheetException;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.junit.jupiter.api.Test;

class GLAccountOffBalanceSheetTest {

    private static JsonCommand command(final String json) {
        return JsonCommand.fromJsonElement(1L, JsonParser.parseString(json), new FromJsonHelper());
    }

    @Test
    void aBalanceSheetAccountPassesTheGuard() {
        final GLAccount account = new GLAccount().setOffBalanceSheet(false);
        assertSame(account, account.requireOnBalanceSheet("a product mapping"));
    }

    @Test
    void aMemoAccountIsRefusedWhereverItWouldBePostedAutomatically() {
        final GLAccount account = new GLAccount().setOffBalanceSheet(true);
        final GLAccountOffBalanceSheetException refused = assertThrows(GLAccountOffBalanceSheetException.class,
                () -> account.requireOnBalanceSheet("fundSourceAccountId"));
        assertEquals("error.msg.glaccount.off.balance.sheet.not.allowed", refused.getGlobalisationMessageCode());
        assertTrue(refused.getDefaultUserMessage().contains("fundSourceAccountId"));
    }

    @Test
    void theFlagIsSetAtCreationAndCannotBeChanged() {
        final GLAccount memo = new GLAccount().setOffBalanceSheet(true).setName("Guarantees issued");
        final GLAccountOffBalanceSheetException refused = assertThrows(GLAccountOffBalanceSheetException.class,
                () -> memo.update(command("{\"offBalanceSheet\": false}")));
        assertEquals("error.msg.glaccount.off.balance.sheet.cannot.change", refused.getGlobalisationMessageCode());
        assertThrows(GLAccountOffBalanceSheetException.class,
                () -> new GLAccount().setOffBalanceSheet(false).update(command("{\"offBalanceSheet\": true}")));
    }

    @Test
    void sendingTheSameValueBackIsNotAChange() {
        final GLAccount memo = new GLAccount().setOffBalanceSheet(true).setName("Guarantees issued");
        assertEquals("Guarantees", memo.update(command("{\"offBalanceSheet\": true, \"name\": \"Guarantees\"}")).get("name"));
        assertTrue(memo.isOffBalanceSheet());
    }
}
