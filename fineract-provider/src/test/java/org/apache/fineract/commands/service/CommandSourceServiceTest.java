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
package org.apache.fineract.commands.service;

import static org.apache.fineract.commands.domain.CommandProcessingResultType.AWAITING_APPROVAL;
import static org.apache.fineract.commands.domain.CommandProcessingResultType.PROCESSED;
import static org.apache.fineract.commands.domain.CommandProcessingResultType.UNDER_PROCESSING;
import static org.mockito.ArgumentMatchers.any;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import org.apache.fineract.batch.exception.ErrorInfo;
import org.apache.fineract.commands.domain.CommandSource;
import org.apache.fineract.commands.domain.CommandSourceRepository;
import org.apache.fineract.commands.domain.CommandWrapper;
import org.apache.fineract.commands.exception.RollbackTransactionNotApprovedException;
import org.apache.fineract.commands.exception.UserLimitExceededException;
import org.apache.fineract.commands.handler.NewCommandSourceHandler;
import org.apache.fineract.infrastructure.codes.exception.CodeNotFoundException;
import org.apache.fineract.infrastructure.configuration.domain.ConfigurationDomainService;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.domain.FineractPlatformTenant;
import org.apache.fineract.infrastructure.core.exception.ErrorHandler;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.useradministration.domain.AppUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.MockitoAnnotations;
import org.springframework.test.util.ReflectionTestUtils;

public class CommandSourceServiceTest {

    @Mock
    private ConfigurationDomainService configurationDomainService;

    @Mock
    private CommandSourceRepository commandSourceRepository;

    @Mock
    private ErrorHandler errorHandler;

    @InjectMocks
    private CommandSourceService underTest;

    @BeforeEach
    public void setup() {
        MockitoAnnotations.openMocks(this);
    }

    @AfterEach
    public void tearDown() {
        ThreadLocalContextUtil.reset();
    }

    @Test
    public void testCreateFromWrapper() {
        CommandWrapper wrapper = CommandWrapper.wrap("act", "ent", 1L, 1L);
        JsonCommand jsonCommand = JsonCommand.from("{}");
        AppUser appUser = Mockito.mock(AppUser.class);

        FineractPlatformTenant ft = new FineractPlatformTenant(1L, "t1", "n1", ZoneId.systemDefault().toString(), null);
        ThreadLocalContextUtil.setTenant(ft);

        String idk = "idk";
        underTest.saveInitialNewTransaction(wrapper, jsonCommand, appUser, idk);

        ArgumentCaptor<CommandSource> commandSourceArgumentCaptor = ArgumentCaptor.forClass(CommandSource.class);
        Mockito.verify(commandSourceRepository).saveAndFlush(commandSourceArgumentCaptor.capture());

        CommandSource captured = commandSourceArgumentCaptor.getValue();
        Assertions.assertEquals(idk, captured.getIdempotencyKey());
        Assertions.assertEquals(UNDER_PROCESSING.getValue(), captured.getStatus());
    }

    @Test
    public void testCreateFromExisting() {
        long commandId = 1L;
        CommandSource commandMock = Mockito.mock(CommandSource.class);
        Mockito.when(commandSourceRepository.findById(commandId)).thenReturn(Optional.of(commandMock));

        CommandSource actual = underTest.getCommandSource(commandId);
        Assertions.assertEquals(commandMock, actual);
    }

    @Test
    public void parkedCommandCarriesTheOfficeItsExecutionWasScopedTo() {
        CommandSource commandSource = parkableCommandSource();
        NewCommandSourceHandler handler = Mockito.mock(NewCommandSourceHandler.class);
        JsonCommand command = JsonCommand.from("{}");
        // a create: the result names the (rolled back) new client and its office
        CommandProcessingResult result = new CommandProcessingResultBuilder().withOfficeId(7L).withClientId(99L).withEntityId(99L)
                .withGroupId(3L).build();
        Mockito.when(handler.processCommand(command)).thenReturn(result);
        Mockito.when(configurationDomainService.isMakerCheckerEnabledForTask("CREATE_CLIENT")).thenReturn(true);
        AppUser maker = Mockito.mock(AppUser.class);

        RollbackTransactionNotApprovedException exception = Assertions.assertThrows(RollbackTransactionNotApprovedException.class,
                () -> underTest.processCommand(handler, command, commandSource, maker, false));

        Assertions.assertEquals(AWAITING_APPROVAL.getValue(), commandSource.getStatus());
        // office_id is what the audit / Checker Inbox office scoping joins on
        Assertions.assertEquals(7L, commandSource.getOfficeId());
        // every other id is read back by approveEntry as input of the re-executed command: never the rolled back
        // result's ids
        Assertions.assertNull(commandSource.getResourceId());
        Assertions.assertNull(commandSource.getClientId());
        Assertions.assertNull(commandSource.getGroupId());
        Assertions.assertEquals(42L, exception.getResult().getCommandId());
        Assertions.assertNull(exception.getResult().getResourceId());
    }

    @Test
    public void parkedCommandKeepsItsTargetIdsAndReportsTheRequestedResource() {
        CommandSource commandSource = parkableCommandSource();
        // e.g. a loan transaction adjustment: resource_id is the transaction to adjust, the result names the new one
        commandSource.setResourceId(12L);
        commandSource.setLoanId(5L);
        NewCommandSourceHandler handler = Mockito.mock(NewCommandSourceHandler.class);
        JsonCommand command = JsonCommand.from("{}");
        CommandProcessingResult result = new CommandProcessingResultBuilder().withOfficeId(7L).withLoanId(5L).withEntityId(555L).build();
        Mockito.when(handler.processCommand(command)).thenReturn(result);
        Mockito.when(configurationDomainService.isMakerCheckerEnabledForTask("CREATE_CLIENT")).thenReturn(true);

        RollbackTransactionNotApprovedException exception = Assertions.assertThrows(RollbackTransactionNotApprovedException.class,
                () -> underTest.processCommand(handler, command, commandSource, Mockito.mock(AppUser.class), false));

        Assertions.assertEquals(12L, commandSource.getResourceId());
        Assertions.assertEquals(5L, commandSource.getLoanId());
        Assertions.assertEquals(7L, commandSource.getOfficeId());
        Assertions.assertEquals(12L, exception.getResult().getResourceId());
    }

    @Test
    public void parkedCommandWithoutAnOfficeInItsResultKeepsTheRequestOffice() {
        CommandSource commandSource = parkableCommandSource();
        commandSource.setOfficeId(2L);
        NewCommandSourceHandler handler = Mockito.mock(NewCommandSourceHandler.class);
        JsonCommand command = JsonCommand.from("{}");
        Mockito.when(handler.processCommand(command)).thenReturn(new CommandProcessingResultBuilder().withEntityId(1L).build());
        Mockito.when(configurationDomainService.isMakerCheckerEnabledForTask("CREATE_CLIENT")).thenReturn(true);

        Assertions.assertThrows(RollbackTransactionNotApprovedException.class,
                () -> underTest.processCommand(handler, command, commandSource, Mockito.mock(AppUser.class), false));

        Assertions.assertEquals(2L, commandSource.getOfficeId());
    }

    @Test
    public void commandApprovedByCheckerIsNotParked() {
        CommandSource commandSource = parkableCommandSource();
        NewCommandSourceHandler handler = Mockito.mock(NewCommandSourceHandler.class);
        JsonCommand command = JsonCommand.from("{}");
        CommandProcessingResult result = new CommandProcessingResultBuilder().withOfficeId(7L).withEntityId(99L).build();
        Mockito.when(handler.processCommand(command)).thenReturn(result);
        Mockito.when(configurationDomainService.isMakerCheckerEnabledForTask("CREATE_CLIENT")).thenReturn(true);

        Assertions.assertSame(result, underTest.processCommand(handler, command, commandSource, Mockito.mock(AppUser.class), true));
        Assertions.assertEquals(PROCESSED.getValue(), commandSource.getStatus());
    }

    // ----- posting limits

    @Test
    public void commandAboveItsMakersLimitWaitsForAChecker() {
        CommandSource commandSource = parkableCommandSource();
        NewCommandSourceHandler handler = Mockito.mock(NewCommandSourceHandler.class);
        JsonCommand command = JsonCommand.from("{}");
        Mockito.when(handler.processCommand(command))
                .thenReturn(new CommandProcessingResultBuilder().withOfficeId(7L).withEntityId(1L).build());
        CommandPostingGuard guard = Mockito.mock(CommandPostingGuard.class);
        Mockito.when(guard.check(any(), any(), any(), any())).thenReturn(breach(true));
        ReflectionTestUtils.setField(underTest, "postingGuard", guard);

        Assertions.assertThrows(RollbackTransactionNotApprovedException.class,
                () -> underTest.processCommand(handler, command, commandSource, Mockito.mock(AppUser.class), false));

        Assertions.assertEquals(AWAITING_APPROVAL.getValue(), commandSource.getStatus());
        Assertions.assertEquals(7L, commandSource.getOfficeId());
    }

    @Test
    public void commandAboveItsMakersLimitThatCannotWaitIsRefused() {
        CommandSource commandSource = parkableCommandSource();
        NewCommandSourceHandler handler = Mockito.mock(NewCommandSourceHandler.class);
        JsonCommand command = JsonCommand.from("{}");
        Mockito.when(handler.processCommand(command)).thenReturn(new CommandProcessingResultBuilder().withEntityId(1L).build());
        CommandPostingGuard guard = Mockito.mock(CommandPostingGuard.class);
        Mockito.when(guard.check(any(), any(), any(), any())).thenReturn(breach(false));
        ReflectionTestUtils.setField(underTest, "postingGuard", guard);

        UserLimitExceededException exception = Assertions.assertThrows(UserLimitExceededException.class,
                () -> underTest.processCommand(handler, command, commandSource, Mockito.mock(AppUser.class), false));
        Assertions.assertEquals("error.msg.user.limit.exceeded", exception.getGlobalisationMessageCode());
        Assertions.assertEquals(UNDER_PROCESSING.getValue(), commandSource.getStatus());
    }

    @Test
    public void checkerApprovesOnlyWithinTheirOwnLimit() {
        CommandSource commandSource = parkableCommandSource();
        NewCommandSourceHandler handler = Mockito.mock(NewCommandSourceHandler.class);
        JsonCommand command = JsonCommand.from("{}");
        Mockito.when(handler.processCommand(command)).thenReturn(new CommandProcessingResultBuilder().withEntityId(1L).build());
        CommandPostingGuard guard = Mockito.mock(CommandPostingGuard.class);
        Mockito.when(guard.check(any(), any(), any(), any())).thenReturn(breach(true));
        ReflectionTestUtils.setField(underTest, "postingGuard", guard);

        UserLimitExceededException exception = Assertions.assertThrows(UserLimitExceededException.class,
                () -> underTest.processCommand(handler, command, commandSource, Mockito.mock(AppUser.class), true));
        Assertions.assertTrue(exception.getDefaultUserMessage().startsWith("Approving this is above your withdrawal limit of 1000"),
                exception.getDefaultUserMessage());
    }

    @Test
    public void commandParkedByMakerCheckerIsMeasuredOnlyWhenApproved() {
        CommandSource commandSource = parkableCommandSource();
        NewCommandSourceHandler handler = Mockito.mock(NewCommandSourceHandler.class);
        JsonCommand command = JsonCommand.from("{}");
        Mockito.when(handler.processCommand(command)).thenReturn(new CommandProcessingResultBuilder().withEntityId(1L).build());
        Mockito.when(configurationDomainService.isMakerCheckerEnabledForTask("CREATE_CLIENT")).thenReturn(true);
        CommandPostingGuard guard = Mockito.mock(CommandPostingGuard.class);
        ReflectionTestUtils.setField(underTest, "postingGuard", guard);

        Assertions.assertThrows(RollbackTransactionNotApprovedException.class,
                () -> underTest.processCommand(handler, command, commandSource, Mockito.mock(AppUser.class), false));
        Mockito.verifyNoInteractions(guard);
    }

    @Test
    public void commandParkedForItsLimitIsCheckedWhenApproved() {
        CommandSource commandSource = parkableCommandSource();
        commandSource.markAsAwaitingApproval();
        NewCommandSourceHandler handler = Mockito.mock(NewCommandSourceHandler.class);
        JsonCommand command = JsonCommand.from("{}");
        CommandProcessingResult result = new CommandProcessingResultBuilder().withEntityId(1L).build();
        Mockito.when(handler.processCommand(command)).thenReturn(result);
        CommandPostingGuard guard = Mockito.mock(CommandPostingGuard.class);
        ReflectionTestUtils.setField(underTest, "postingGuard", guard);
        AppUser checker = Mockito.mock(AppUser.class);

        Assertions.assertSame(result, underTest.processCommand(handler, command, commandSource, checker, true));
        Assertions.assertEquals(PROCESSED.getValue(), commandSource.getStatus());
        Assertions.assertSame(checker, commandSource.getChecker());
    }

    private static CommandPostingGuard.LimitBreach breach(final boolean parkable) {
        return new CommandPostingGuard.LimitBreach("WITHDRAWAL", "USD", new BigDecimal("2500"), new BigDecimal("1000"), parkable);
    }

    private static CommandSource parkableCommandSource() {
        CommandSource commandSource = CommandSource.builder().actionName("CREATE").entityName("CLIENT").commandAsJson("{}")
                .status(UNDER_PROCESSING.getValue()).sanitized(false).build();
        commandSource.setId(42L);
        return commandSource;
    }

    @Test
    public void testGenerateErrorException() {
        try (MockedStatic<ErrorHandler> mockedStatic = Mockito.mockStatic(ErrorHandler.class)) {
            mockedStatic.when(() -> ErrorHandler.getMappable(any(CodeNotFoundException.class))).thenAnswer(i -> i.getArguments()[0]);
        }
        Mockito.when(errorHandler.handle(any(CodeNotFoundException.class)))
                .thenReturn(new ErrorInfo(404, 1001, "Code with name `foo` does not exist", null));
        ErrorInfo result = underTest.generateErrorInfo(new CodeNotFoundException("foo"));
        Assertions.assertEquals(404, result.getStatusCode());
        Assertions.assertEquals(1001, result.getErrorCode());
        Assertions.assertTrue(result.getMessage().contains("Code with name `foo` does not exist"));
    }

    @Test
    public void aNewCommandIsWrittenWhenItIsMade() {
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "t1", "n1", ZoneId.systemDefault().toString(), null));
        underTest.saveInitialNewTransaction(CommandWrapper.wrap("act", "ent", 1L, 1L), JsonCommand.from("{}"), Mockito.mock(AppUser.class),
                "idk");

        ArgumentCaptor<CommandSource> captor = ArgumentCaptor.forClass(CommandSource.class);
        Mockito.verify(commandSourceRepository).saveAndFlush(captor.capture());
        Assertions.assertNotNull(captor.getValue().getLastWrittenOn());
        Assertions.assertEquals(captor.getValue().getMadeOnDate(), captor.getValue().getLastWrittenOn());
    }

    @Test
    public void everySaveOfAResultStampsTheRowAsWrittenNow() {
        // the processing save and the idempotency filter's later save of the response both go through here, and the
        // audit seal waits for the last of them
        ThreadLocalContextUtil.setTenant(new FineractPlatformTenant(1L, "t1", "n1", ZoneId.systemDefault().toString(), null));
        final OffsetDateTime longAgo = OffsetDateTime.now(ZoneOffset.UTC).minusHours(1);
        final CommandSource same = new CommandSource();
        same.setLastWrittenOn(longAgo);
        final CommandSource fresh = new CommandSource();
        fresh.setLastWrittenOn(longAgo);

        underTest.saveResultSameTransaction(same);
        underTest.saveResultNewTransaction(fresh);

        Assertions.assertTrue(same.getLastWrittenOn().isAfter(longAgo));
        Assertions.assertTrue(fresh.getLastWrittenOn().isAfter(longAgo));
    }

    @Test
    public void aRejectionStampsTheRowAsWritten() {
        final CommandSource rejected = new CommandSource();
        rejected.markAsRejected(Mockito.mock(AppUser.class));

        Assertions.assertNotNull(rejected.getLastWrittenOn());
        Assertions.assertEquals(rejected.getCheckedOnDate(), rejected.getLastWrittenOn());
    }
}
