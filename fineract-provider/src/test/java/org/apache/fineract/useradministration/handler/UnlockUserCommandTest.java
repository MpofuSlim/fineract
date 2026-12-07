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
package org.apache.fineract.useradministration.handler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.apache.fineract.commands.annotation.CommandType;
import org.apache.fineract.commands.domain.CommandWrapper;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.useradministration.service.AppUserWritePlatformService;
import org.junit.jupiter.api.Test;

class UnlockUserCommandTest {

    @Test
    void theCommandIsCheckedAgainstItsOwnPermission() {
        final CommandWrapper command = new CommandWrapperBuilder().unlockUser(11L).build();

        // UNLOCK_USER, never UPDATE_USER: the permission 0241_innbucks_unlock_user_permission.xml seeds
        assertEquals("UNLOCK_USER", command.taskPermissionName());
        assertEquals(11L, command.getEntityId());
        assertEquals("/users/11/unlock", command.getHref());
    }

    @Test
    void theHandlerIsRegisteredForThatCommand() {
        final CommandType type = UnlockUserCommandHandler.class.getAnnotation(CommandType.class);
        final CommandWrapper command = new CommandWrapperBuilder().unlockUser(11L).build();

        assertEquals(command.getEntityName(), type.entity());
        assertEquals(command.actionName(), type.action());
    }

    @Test
    void theHandlerUnlocksTheUserTheCommandNames() {
        final AppUserWritePlatformService service = mock(AppUserWritePlatformService.class);
        final JsonCommand command = mock(JsonCommand.class);
        final CommandProcessingResult result = mock(CommandProcessingResult.class);
        when(command.entityId()).thenReturn(11L);
        when(service.unlockUser(11L)).thenReturn(result);

        assertSame(result, new UnlockUserCommandHandler(service).processCommand(command));

        verify(service).unlockUser(11L);
    }
}
