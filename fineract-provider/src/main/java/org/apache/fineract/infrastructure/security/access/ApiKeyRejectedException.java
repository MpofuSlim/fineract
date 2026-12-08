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

import org.springframework.security.authentication.BadCredentialsException;

/**
 * An API key that does not authenticate: unknown, expired, revoked or malformed, always with the same message. A bad
 * credential, so it counts towards blocking the address it came from.
 */
public class ApiKeyRejectedException extends BadCredentialsException {

    public static final String CODE = "error.msg.apikey.invalid";

    public ApiKeyRejectedException() {
        super("The API key is not valid.");
    }
}
