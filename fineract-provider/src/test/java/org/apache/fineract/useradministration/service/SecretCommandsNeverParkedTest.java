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
package org.apache.fineract.useradministration.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.useradministration.command.PermissionsCommand;
import org.apache.fineract.useradministration.domain.Permission;
import org.apache.fineract.useradministration.domain.PermissionRepository;
import org.apache.fineract.useradministration.serialization.PermissionsCommandFromApiJsonDeserializer;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;

class SecretCommandsNeverParkedTest {

    private final PermissionRepository repository = mock(PermissionRepository.class);
    private final PermissionsCommandFromApiJsonDeserializer deserializer = mock(PermissionsCommandFromApiJsonDeserializer.class);
    private final PermissionWritePlatformServiceJpaRepositoryImpl service = new PermissionWritePlatformServiceJpaRepositoryImpl(
            mock(PlatformSecurityContext.class), this.repository, this.deserializer);

    private void ask(final Map<String, Boolean> permissions, final Permission... known) {
        when(this.repository.findAll()).thenReturn(List.of(known));
        when(this.deserializer.commandFromApiJson(anyString())).thenReturn(new PermissionsCommand(permissions));
    }

    @Test
    void aCommandThatAnswersWithASecretCannotBePutUnderMakerChecker() {
        for (final String[] code : new String[][] { { "CREATE", "APIKEY" }, { "ROTATE", "APIKEY" }, { "UPDATE", "HOOKSIGNINGSECRET" },
                { "ACKNOWLEDGE", "ACCOUNTALERT" } }) {
            final Permission permission = new Permission("authorisation", code[1], code[0]);
            ask(Map.of(permission.getCode(), true), permission);
            final GeneralPlatformDomainRuleException refused = assertThrows(GeneralPlatformDomainRuleException.class,
                    () -> this.service.updateMakerCheckerPermissions(JsonCommand.from("{}")));
            assertEquals("error.msg.permission.not.makercheckerable", refused.getGlobalisationMessageCode());
            assertFalse(permission.hasMakerCheckerEnabled());
        }
        verify(this.repository, never()).saveAndFlush(ArgumentMatchers.any());
    }

    @Test
    void itCanStillBeTakenOffAndOtherCommandsGoOnAsBefore() {
        final Permission key = new Permission("authorisation", "APIKEY", "CREATE");
        final Permission client = new Permission("portfolio", "CLIENT", "CREATE");
        ask(Map.of("CREATE_APIKEY", false, "CREATE_CLIENT", true), key, client);
        this.service.updateMakerCheckerPermissions(JsonCommand.from("{}"));
        assertFalse(key.hasMakerCheckerEnabled());
        assertTrue(client.hasMakerCheckerEnabled());
    }
}
