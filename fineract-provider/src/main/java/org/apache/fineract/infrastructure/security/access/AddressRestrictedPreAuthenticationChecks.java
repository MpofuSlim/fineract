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

import java.net.InetAddress;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.fineract.useradministration.domain.AppUser;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsChecker;

/**
 * The checks made on a user before their password: Spring's own (locked, disabled, expired), then the address ranges
 * the user is held to, if any. A user held to ranges signs in only from inside one of them, internal addresses
 * included: that is how the middleware's service users are kept to the middleware's own address.
 */
@Slf4j
@RequiredArgsConstructor
public class AddressRestrictedPreAuthenticationChecks implements UserDetailsChecker {

    private final UserDetailsChecker accountStatusChecks;
    private final IpAccessStore store;
    private final AccessLogStore accessLog;

    @Override
    public void check(final UserDetails user) {
        this.accountStatusChecks.check(user);
        if (!(user instanceof AppUser appUser) || appUser.getId() == null) {
            return;
        }
        final Boolean allowed;
        final ClientAddress.Current caller = ClientAddress.get();
        final InetAddress address = caller == null ? null : IpNetwork.literal(caller.ip());
        try {
            allowed = this.store.snapshot().userAllows(appUser.getId(), address);
        } catch (RuntimeException e) {
            log.warn("IP access: could not read the ranges {} is held to; the sign-in goes on", appUser.getUsername(), e);
            return;
        }
        if (allowed == null || allowed) {
            return;
        }
        this.accessLog.record(AccessLogStore.IP_REFUSED, appUser.getId(), appUser.getUsername(), caller == null ? null : caller.ip(),
                caller == null ? null : caller.userAgent(), null, null, "outside the address ranges this user is held to");
        throw new IpNotAllowedException("This user may not sign in from this address.");
    }
}
