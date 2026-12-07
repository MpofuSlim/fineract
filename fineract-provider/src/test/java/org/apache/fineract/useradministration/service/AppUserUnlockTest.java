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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Map;
import java.util.Optional;
import org.apache.fineract.infrastructure.configuration.domain.ConfigurationDomainService;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.security.service.PlatformPasswordEncoder;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.organisation.office.domain.Office;
import org.apache.fineract.organisation.office.domain.OfficeRepositoryWrapper;
import org.apache.fineract.organisation.staff.domain.StaffRepositoryWrapper;
import org.apache.fineract.portfolio.client.domain.ClientRepositoryWrapper;
import org.apache.fineract.useradministration.domain.AppUser;
import org.apache.fineract.useradministration.domain.AppUserPreviousPasswordRepository;
import org.apache.fineract.useradministration.domain.AppUserRepository;
import org.apache.fineract.useradministration.domain.RoleRepository;
import org.apache.fineract.useradministration.domain.UserDomainService;
import org.apache.fineract.useradministration.exception.UserNotFoundException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * {@link AppUserWritePlatformServiceJpaRepositoryImpl#unlockUser}. The statement it sends is
 * {@link AppUserRepository#unlock}; these cases cover when it is sent and what the caller is told.
 */
@ExtendWith(MockitoExtension.class)
class AppUserUnlockTest {

    private static final Long USER_ID = 11L;

    @Mock
    private PlatformSecurityContext context;
    @Mock
    private UserDomainService userDomainService;
    @Mock
    private PlatformPasswordEncoder platformPasswordEncoder;
    @Mock
    private AppUserRepository appUserRepository;
    @Mock
    private OfficeRepositoryWrapper officeRepositoryWrapper;
    @Mock
    private RoleRepository roleRepository;
    @Mock
    private UserDataValidator fromApiJsonDeserializer;
    @Mock
    private AppUserPreviousPasswordRepository appUserPreviewPasswordRepository;
    @Mock
    private StaffRepositoryWrapper staffRepositoryWrapper;
    @Mock
    private ClientRepositoryWrapper clientRepositoryWrapper;
    @Mock
    private ConfigurationDomainService configurationDomainService;

    @InjectMocks
    private AppUserWritePlatformServiceJpaRepositoryImpl underTest;

    private AppUser existingUser(final boolean locked, final int failedAttempts) {
        final AppUser user = mock(AppUser.class);
        final Office office = mock(Office.class);
        when(office.getId()).thenReturn(7L);
        when(user.getOffice()).thenReturn(office);
        when(user.isDeleted()).thenReturn(false);
        when(user.isAccountNonLocked()).thenReturn(!locked);
        when(user.getFailedLoginAttempts()).thenReturn(failedAttempts);
        when(appUserRepository.findById(USER_ID)).thenReturn(Optional.of(user));
        return user;
    }

    @Test
    void aLockedAccountIsUnlockedAndTheCallerIsToldWhatChanged() {
        existingUser(true, 5);

        final CommandProcessingResult result = underTest.unlockUser(USER_ID);

        verify(appUserRepository).unlock(USER_ID);
        assertEquals(USER_ID, result.getResourceId());
        assertEquals(7L, result.getOfficeId());
        assertEquals(Map.of("locked", false, "failedLoginAttempts", 0), result.getChanges());
    }

    @Test
    void failedAttemptsAreClearedOnAnAccountThatIsNotLockedYet() {
        existingUser(false, 4);

        final CommandProcessingResult result = underTest.unlockUser(USER_ID);

        verify(appUserRepository).unlock(USER_ID);
        assertEquals(Map.of("failedLoginAttempts", 0), result.getChanges());
    }

    @Test
    void anAccountThatIsNeitherLockedNorCountingIsLeftAlone() {
        existingUser(false, 0);

        final CommandProcessingResult result = underTest.unlockUser(USER_ID);

        verify(appUserRepository, never()).unlock(USER_ID);
        assertEquals(USER_ID, result.getResourceId());
        assertTrue(result.getChanges() == null || result.getChanges().isEmpty());
    }

    @Test
    void aDeletedAccountIsNeverUnlocked() {
        // a deleted account is disabled for good: unlock answers "no such user" and writes nothing
        final AppUser user = mock(AppUser.class);
        when(user.isDeleted()).thenReturn(true);
        when(appUserRepository.findById(USER_ID)).thenReturn(Optional.of(user));

        assertThrows(UserNotFoundException.class, () -> underTest.unlockUser(USER_ID));

        verify(appUserRepository, never()).unlock(USER_ID);
    }

    @Test
    void anUnknownAccountIsNotFound() {
        when(appUserRepository.findById(USER_ID)).thenReturn(Optional.empty());

        assertThrows(UserNotFoundException.class, () -> underTest.unlockUser(USER_ID));

        verify(appUserRepository, never()).unlock(USER_ID);
    }
}
