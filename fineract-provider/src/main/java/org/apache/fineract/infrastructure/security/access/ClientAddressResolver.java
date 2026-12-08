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

import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletRequestWrapper;
import jakarta.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.apache.fineract.infrastructure.core.config.FineractProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Reads the address of an API caller from the container's own request, never a wrapper. The connection's own address,
 * unless it is one of the configured trusted proxies: then X-Forwarded-For is read from the right, skipping trusted
 * proxies, and the first address that is not one is the caller. Anything left of it was written by the caller and is
 * never believed. An entry that is not an IP literal stops the walk at the last proxy, so a garbled header can never
 * name an address of the sender's choosing.
 */
@Slf4j
@Component
public class ClientAddressResolver {

    private final List<IpNetwork> trustedProxies;
    private final List<IpNetwork> internalNetworks;

    @Autowired
    public ClientAddressResolver(final FineractProperties fineractProperties) {
        final FineractProperties.FineractSecurityProperties security = fineractProperties.getSecurity();
        final FineractProperties.FineractSecurityProperties.FineractSecurityIpAccess ipAccess = security == null ? null
                : security.getIpAccess();
        this.trustedProxies = networks(ipAccess == null ? null : ipAccess.getTrustedProxies(), "trusted-proxies");
        this.internalNetworks = networks(ipAccess == null ? null : ipAccess.getInternalNetworks(), "internal-networks");
        if (this.trustedProxies.isEmpty()) {
            log.info("IP access: no trusted proxies configured; a caller's address is the connection's own address");
        } else {
            log.info("IP access: X-Forwarded-For is read only behind the trusted proxies {}", this.trustedProxies);
        }
    }

    ClientAddressResolver(final List<String> trustedProxies, final List<String> internalNetworks) {
        this.trustedProxies = networks(trustedProxies, "trusted-proxies");
        this.internalNetworks = networks(internalNetworks, "internal-networks");
    }

    /** The caller's address, or null when even the connection's address cannot be read. */
    public InetAddress resolve(final HttpServletRequest wrapped) {
        // the container's own request: server.forward-headers-strategy=framework wraps every request in one whose
        // remote address is the LEFTMOST X-Forwarded-For entry, which the caller chooses, and strips the header
        final HttpServletRequest request = original(wrapped);
        InetAddress current = IpNetwork.literal(request.getRemoteAddr());
        if (current == null || !isTrustedProxy(current)) {
            return current;
        }
        final List<String> hops = forwardedHops(request);
        for (int i = hops.size() - 1; i >= 0; i--) {
            final InetAddress hop = IpNetwork.literal(stripPort(hops.get(i)));
            if (hop == null) {
                return current;
            }
            current = hop;
            if (!isTrustedProxy(hop)) {
                return hop;
            }
        }
        return current;
    }

    static HttpServletRequest original(final HttpServletRequest request) {
        ServletRequest current = request;
        while (current instanceof ServletRequestWrapper wrapper) {
            current = wrapper.getRequest();
        }
        return current instanceof HttpServletRequest http ? http : request;
    }

    public boolean isTrustedProxy(final InetAddress address) {
        return matches(this.trustedProxies, address);
    }

    public boolean isInternal(final InetAddress address) {
        return matches(this.internalNetworks, address);
    }

    public List<IpNetwork> trustedProxies() {
        return Collections.unmodifiableList(this.trustedProxies);
    }

    public List<IpNetwork> internalNetworks() {
        return Collections.unmodifiableList(this.internalNetworks);
    }

    private static boolean matches(final List<IpNetwork> networks, final InetAddress address) {
        if (address == null) {
            return false;
        }
        for (final IpNetwork network : networks) {
            if (network.contains(address)) {
                return true;
            }
        }
        return false;
    }

    private static List<String> forwardedHops(final HttpServletRequest request) {
        final List<String> hops = new ArrayList<>();
        final Enumeration<String> headers = request.getHeaders("X-Forwarded-For");
        if (headers == null) {
            return hops;
        }
        while (headers.hasMoreElements()) {
            final String header = headers.nextElement();
            if (header == null) {
                continue;
            }
            for (final String part : header.split(",")) {
                if (!part.isBlank()) {
                    hops.add(part.trim());
                }
            }
        }
        return hops;
    }

    /** "203.0.113.9:443" or "[2001:db8::1]:443" to the address; a bare IPv6 address is left alone. */
    private static String stripPort(final String hop) {
        if (hop.startsWith("[")) {
            final int end = hop.indexOf(']');
            return end > 0 ? hop.substring(1, end) : hop;
        }
        final int colon = hop.indexOf(':');
        if (colon > 0 && colon == hop.lastIndexOf(':')) {
            return hop.substring(0, colon);
        }
        return hop;
    }

    private static List<IpNetwork> networks(final List<String> values, final String name) {
        final List<IpNetwork> out = new ArrayList<>();
        if (values == null) {
            return out;
        }
        for (final String value : values) {
            if (value == null || value.isBlank()) {
                continue;
            }
            try {
                out.add(IpNetwork.parse(value));
            } catch (IllegalArgumentException e) {
                // a deployment setting: refuse to start rather than run with a range silently dropped
                throw new IllegalStateException("fineract.security.ip-access." + name + ": " + e.getMessage(), e);
            }
        }
        return out;
    }
}
