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
package org.apache.fineract.useradministration.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The API writes AppUserData with Gson, which reads FIELDS: these cases serialise it the same way, because a getter
 * returning the right value proves nothing about what a client receives.
 */
class AppUserDataLoginSecurityTest {

    private static JsonObject json(final AppUserData data) {
        return new Gson().toJsonTree(data).getAsJsonObject();
    }

    private static AppUserData user() {
        return AppUserData.instance(11L, "teller1", "teller1@example.com", 1L, "Head Office", "Tee", "Ller", null, List.of(), null, false);
    }

    @Test
    void theLockStateIsWrittenUnderTheNamesTheApiDocuments() {
        final JsonObject json = json(user().withLoginSecurity(true, true, 5));

        assertTrue(json.get("isLoginRetriesEnabled").getAsBoolean());
        assertTrue(json.get("locked").getAsBoolean());
        assertEquals(5, json.get("failedLoginAttempts").getAsInt());
    }

    @Test
    void anUnlockedAccountSaysSo() {
        final JsonObject json = json(user().withLoginSecurity(true, false, 0));

        assertFalse(json.get("locked").getAsBoolean());
        assertEquals(0, json.get("failedLoginAttempts").getAsInt());
    }

    @Test
    void aUserReadWithoutItCarriesNoLockState() {
        final JsonObject json = json(user());

        assertFalse(json.has("isLoginRetriesEnabled"));
        assertFalse(json.has("locked"));
        assertFalse(json.has("failedLoginAttempts"));
    }

    @Test
    void theTemplateViewKeepsTheLockState() {
        final JsonObject json = json(AppUserData.template(user().withLoginSecurity(true, true, 3), List.of()));

        assertTrue(json.get("locked").getAsBoolean());
        assertEquals(3, json.get("failedLoginAttempts").getAsInt());
        assertTrue(json.get("isLoginRetriesEnabled").getAsBoolean());
    }

    @Test
    void theNewUserTemplateAndDropdownCarryNone() {
        assertFalse(json(AppUserData.template(List.of(), List.of())).has("locked"));
        assertFalse(json(AppUserData.dropdown(11L, "teller1")).has("locked"));
    }
}
