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

/**
 * The caller of the API request this thread is serving: the address the request came from (resolved once, by the tenant
 * filter, through the trusted proxies), its user agent, method and path. Read by the authentication checks and
 * listeners, which run on the same thread but are not handed the request. Empty outside an API request.
 */
public final class ClientAddress {

    /** A request's caller. {@code ip} is null when the address could not be read. */
    public record Current(String ip, boolean internal, String userAgent, String method, String path) {
    }

    private static final ThreadLocal<Current> CURRENT = new ThreadLocal<>();

    private ClientAddress() {}

    public static void set(final Current current) {
        CURRENT.set(current);
    }

    public static Current get() {
        return CURRENT.get();
    }

    /** The caller's address, or null outside an API request. */
    public static String ip() {
        final Current current = CURRENT.get();
        return current == null ? null : current.ip();
    }

    public static void clear() {
        CURRENT.remove();
    }
}
