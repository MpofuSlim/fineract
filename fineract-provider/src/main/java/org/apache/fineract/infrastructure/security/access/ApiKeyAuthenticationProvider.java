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
package org.apache.fineract.infrastructure.security.access;

import java.time.LocalDateTime;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsChecker;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;

/**
 * Authenticates an API key as the user it was issued to, with that user's permissions. The user must be usable
 * (enabled, not locked, not expired, signing in from inside any ranges they are held to); their password's age does not
 * matter, the key has its own expiry. Two-factor authentication, when on, still needs BYPASS_TWOFACTOR.
 */
@Slf4j
@RequiredArgsConstructor
public class ApiKeyAuthenticationProvider implements AuthenticationProvider {

    /** How often the key's last use is written: once per key per this many minutes. */
    static final long TOUCH_EVERY_MINUTES = 5;

    private final ApiKeyStore store;
    private final UserDetailsService userDetailsService;
    private final UserDetailsChecker preAuthenticationChecks;

    @Override
    public Authentication authenticate(final Authentication authentication) throws AuthenticationException {
        final String key = ((ApiKeyAuthenticationToken) authentication).key();
        if (!ApiKeys.wellFormed(key)) {
            throw new ApiKeyRejectedException();
        }
        final ApiKeyStore.KeyForAuthentication found = this.store.forAuthentication(ApiKeys.hash(key))
                .orElseThrow(ApiKeyRejectedException::new);
        final LocalDateTime now = IpAccessStore.now();
        if (found.revokedAt() != null || !found.expiresAt().isAfter(now)) {
            log.info("API key {} refused: {}", ApiKeys.prefixOf(key), found.revokedAt() != null ? "revoked" : "expired");
            throw new ApiKeyRejectedException();
        }
        final UserDetails user;
        try {
            user = this.userDetailsService.loadUserByUsername(found.username());
        } catch (UsernameNotFoundException e) {
            throw new ApiKeyRejectedException();
        }
        this.preAuthenticationChecks.check(user);
        final String ip = ClientAddress.ip();
        if (found.lastUsedAt() == null || found.lastUsedAt().plusMinutes(TOUCH_EVERY_MINUTES).isBefore(now)
                || !Objects.equals(found.lastUsedIp(), ip)) {
            try {
                this.store.touch(found.id(), now, ip);
            } catch (RuntimeException e) {
                log.warn("API key {}: could not record its use", ApiKeys.prefixOf(key), e);
            }
        }
        return UsernamePasswordAuthenticationToken.authenticated(user, null, user.getAuthorities());
    }

    @Override
    public boolean supports(final Class<?> authentication) {
        return ApiKeyAuthenticationToken.class.isAssignableFrom(authentication);
    }
}
