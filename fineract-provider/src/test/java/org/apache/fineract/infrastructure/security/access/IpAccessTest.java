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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.servlet.http.HttpServletRequestWrapper;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class IpAccessTest {

    // ----- ranges

    @Test
    void anAddressIsASingleAddressRange() {
        final IpNetwork one = IpNetwork.parse("203.0.113.9");
        assertEquals("203.0.113.9/32", one.text());
        assertTrue(one.contains(IpNetwork.literal("203.0.113.9")));
        assertFalse(one.contains(IpNetwork.literal("203.0.113.10")));
    }

    @Test
    void aRangeHoldsItsAddressesAndIsWrittenFromItsNetwork() {
        final IpNetwork range = IpNetwork.parse("10.20.30.40/16");
        assertEquals("10.20.0.0/16", range.text());
        assertTrue(range.contains(IpNetwork.literal("10.20.255.1")));
        assertFalse(range.contains(IpNetwork.literal("10.21.0.1")));
        assertTrue(IpNetwork.parse("192.168.1.128/25").contains(IpNetwork.literal("192.168.1.200")));
        assertFalse(IpNetwork.parse("192.168.1.128/25").contains(IpNetwork.literal("192.168.1.100")));
    }

    @Test
    void ipv6RangesWorkAndNeverHoldIpv4() {
        final IpNetwork range = IpNetwork.parse("2001:db8::/32");
        assertTrue(range.contains(IpNetwork.literal("2001:db8:1:2::5")));
        assertFalse(range.contains(IpNetwork.literal("2001:db9::1")));
        assertFalse(range.contains(IpNetwork.literal("10.0.0.1")));
        assertEquals("2001:db8::/32", range.text());
    }

    @Test
    void anIpv4AddressWrittenAsIpv6IsTheIpv4Address() {
        assertTrue(IpNetwork.parse("203.0.113.0/24").contains(IpNetwork.literal("::ffff:203.0.113.7")));
        assertEquals("203.0.113.7", IpNetwork.canonical(IpNetwork.literal("::ffff:203.0.113.7")));
    }

    @Test
    void namesAndNonsenseAreRefusedNeverLookedUp() {
        assertNull(IpNetwork.literal("example.com"));
        assertNull(IpNetwork.literal(""));
        assertNull(IpNetwork.literal("10.0.0.256"));
        assertThrows(IllegalArgumentException.class, () -> IpNetwork.parse("example.com/24"));
        assertThrows(IllegalArgumentException.class, () -> IpNetwork.parse("10.0.0.0/33"));
        assertThrows(IllegalArgumentException.class, () -> IpNetwork.parse("10.0.0.0/x"));
        assertTrue(IpNetwork.parse("0.0.0.0/0").wholeInternet());
    }

    // ----- the caller's address

    @Test
    void withNoTrustedProxyTheCallerIsTheConnectionAndForwardedForIsIgnored() {
        final ClientAddressResolver resolver = new ClientAddressResolver(List.of(), List.of("10.0.0.0/8"));
        final MockHttpServletRequest request = request("198.51.100.4", "1.2.3.4");
        assertEquals("198.51.100.4", IpNetwork.canonical(resolver.resolve(request)));
    }

    @Test
    void behindATrustedProxyTheCallerIsTheRightmostAddressThatIsNotAProxy() {
        final ClientAddressResolver resolver = new ClientAddressResolver(List.of("172.18.0.0/16", "173.245.48.0/20"), List.of());
        // the caller wrote 1.2.3.4 themselves; Cloudflare appended the real address, nginx forwarded it
        final MockHttpServletRequest request = request("172.18.0.1", "1.2.3.4, 41.60.12.7, 173.245.48.10");
        assertEquals("41.60.12.7", IpNetwork.canonical(resolver.resolve(request)));
    }

    @Test
    void aGarbledForwardedForStopsAtTheLastProxy() {
        final ClientAddressResolver resolver = new ClientAddressResolver(List.of("172.18.0.0/16"), List.of());
        assertEquals("172.18.0.1", IpNetwork.canonical(resolver.resolve(request("172.18.0.1", "1.2.3.4, not-an-address"))));
    }

    @Test
    void portsAndBracketsInForwardedForAreRead() {
        final ClientAddressResolver resolver = new ClientAddressResolver(List.of("127.0.0.1"), List.of());
        assertEquals("41.60.12.7", IpNetwork.canonical(resolver.resolve(request("127.0.0.1", "41.60.12.7:5555"))));
        assertEquals("2001:db8::7", IpNetwork.canonical(resolver.resolve(request("127.0.0.1", "[2001:db8::7]:443"))));
    }

    @Test
    void anAddressWhoseEveryHopIsAProxyIsTheLeftmost() {
        final ClientAddressResolver resolver = new ClientAddressResolver(List.of("10.0.0.0/8"), List.of("10.0.0.0/8"));
        assertEquals("10.1.1.1", IpNetwork.canonical(resolver.resolve(request("10.9.9.9", "10.1.1.1, 10.2.2.2"))));
        assertTrue(resolver.isInternal(IpNetwork.literal("10.1.1.1")));
    }

    @Test
    void aWrapperThatRewritesTheRemoteAddressIsSeenThrough() {
        // server.forward-headers-strategy=framework: the wrapper answers the LEFTMOST X-Forwarded-For entry, the
        // caller's own choice, and hides the header; the container's request still has the truth
        final ClientAddressResolver resolver = new ClientAddressResolver(List.of("127.0.0.1"), List.of());
        final MockHttpServletRequest raw = request("127.0.0.1", "1.2.3.4, 41.60.12.7");
        final HttpServletRequestWrapper forwarded = new HttpServletRequestWrapper(raw) {

            @Override
            public String getRemoteAddr() {
                return "1.2.3.4";
            }

            @Override
            public String getHeader(final String name) {
                return null;
            }
        };
        assertEquals("41.60.12.7", IpNetwork.canonical(resolver.resolve(forwarded)));
    }

    @Test
    void aMisconfiguredRangeStopsTheStart() {
        assertThrows(IllegalStateException.class, () -> new ClientAddressResolver(List.of("proxy.example"), List.of()));
    }

    // ----- settings and the snapshot

    @Test
    void settingsMissingOrOutOfBoundsReadAsTheDefaults() {
        assertEquals(AccessSettings.DEFAULTS, AccessSettings.from(Map.of()));
        final AccessSettings settings = AccessSettings.from(Map.of(AccessSettings.ALLOW_LIST, new AccessSettings.Row(true, 0L),
                AccessSettings.AUTO_BLOCK, new AccessSettings.Row(true, 1L), AccessSettings.AUTO_BLOCK_MINUTES,
                new AccessSettings.Row(true, 0L), AccessSettings.API_KEY_MAX_DAYS, new AccessSettings.Row(false, 30L)));
        assertTrue(settings.allowListEnforced());
        // a threshold of 1 failure would block whole offices on one typo: out of bounds, so the default
        assertEquals(20, settings.autoBlockFailures());
        assertEquals(0, settings.autoBlockMinutes());
        assertEquals(365, settings.apiKeyMaxDays());
    }

    @Test
    void theSnapshotAnswersForTheTenantAndEachUser() {
        final LocalDateTime now = LocalDateTime.of(2026, 12, 8, 10, 0);
        final IpAccessStore.Snapshot snapshot = new IpAccessStore.Snapshot(AccessSettings.DEFAULTS,
                List.of(IpNetwork.parse("41.60.0.0/16")), Map.of(7L, List.of(IpNetwork.parse("172.18.0.5"))),
                Map.of("1.1.1.1", now.plusMinutes(5), "2.2.2.2", now.minusMinutes(1)), now);
        assertTrue(snapshot.tenantAllows(IpNetwork.literal("41.60.1.2")));
        assertFalse(snapshot.tenantAllows(IpNetwork.literal("41.61.1.2")));
        assertNull(snapshot.userAllows(8L, IpNetwork.literal("9.9.9.9")));
        assertTrue(snapshot.userAllows(7L, IpNetwork.literal("172.18.0.5")));
        assertFalse(snapshot.userAllows(7L, IpNetwork.literal("172.18.0.6")));
        assertFalse(snapshot.userAllows(7L, null));
        assertTrue(snapshot.isBlocked("1.1.1.1", now));
        assertFalse(snapshot.isBlocked("2.2.2.2", now));
        assertFalse(snapshot.isBlocked("3.3.3.3", now));
    }

    // ----- what the read log records

    @Test
    void readsOfRecordsReportsAndSearchesAreRecognised() {
        assertEquals("CLIENT", ReadAccessAuditFilter.target("/api/v1/clients/12", null).entityType());
        assertEquals("12", ReadAccessAuditFilter.target("/api/v1/clients/12/accounts", null).entityRef());
        assertEquals("external-id:ab-1", ReadAccessAuditFilter.target("/api/v1/clients/external-id/ab-1", null).entityRef());
        assertEquals("LOAN", ReadAccessAuditFilter.target("/api/v1/loans/5/transactions/9", null).entityType());
        assertEquals("SAVINGSACCOUNT", ReadAccessAuditFilter.target("/api/v1/savingsaccounts/3", null).entityType());
        assertEquals(AccessLogStore.REPORT_RUN, ReadAccessAuditFilter.target("/api/v1/runreports/Client Listing", null).eventType());
        assertEquals(AccessLogStore.SEARCH, ReadAccessAuditFilter.target("/api/v1/search", "query=tendai").eventType());
        assertEquals(AccessLogStore.LIST_VIEWED, ReadAccessAuditFilter.target("/api/v1/clients", "offset=0").eventType());
        assertNull(ReadAccessAuditFilter.target("/api/v1/offices/1", null));
        assertNull(ReadAccessAuditFilter.target("/api/v1/clients/template", null));
    }

    // ----- API keys

    @Test
    void keysAreRandomHashedAndNamedByTheirPrefix() {
        final String key = ApiKeys.generate();
        assertTrue(ApiKeys.wellFormed(key), key);
        assertEquals(46, key.length());
        assertTrue(ApiKeys.isPrefix(ApiKeys.prefixOf(key)));
        assertTrue(ApiKeys.isHash(ApiKeys.hash(key)));
        assertFalse(key.equals(ApiKeys.generate()));
        assertEquals("?", ApiKeys.prefixOf("password"));
        assertFalse(ApiKeys.wellFormed("fk_short"));
        assertEquals("apikey:?", new ApiKeyAuthenticationToken("nonsense").getName());
    }

    private static MockHttpServletRequest request(final String remote, final String forwardedFor) {
        final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/fineract-provider/api/v1/clients");
        request.setRemoteAddr(remote);
        request.addHeader("X-Forwarded-For", forwardedFor);
        return request;
    }
}
