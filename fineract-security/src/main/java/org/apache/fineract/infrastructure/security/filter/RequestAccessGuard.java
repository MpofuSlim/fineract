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
package org.apache.fineract.infrastructure.security.filter;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Decides, once the tenant of an API request is known and before any credential is checked, whether the address the
 * request comes from may reach the API at all.
 */
public interface RequestAccessGuard {

    /** Why a request is refused: the HTTP status, the error code and the message the caller reads. */
    record Refusal(int status, String code, String message) {
    }

    /** Null to let the request on; otherwise the refusal to answer it with, before any credential is read. */
    Refusal check(HttpServletRequest request);

    /** Forgets what {@link #check} kept for the request on this thread. */
    void clear();
}
