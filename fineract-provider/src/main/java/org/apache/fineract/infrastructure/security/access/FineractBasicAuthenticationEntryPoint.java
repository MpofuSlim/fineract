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

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.apache.fineract.infrastructure.core.data.ApiGlobalErrorResponse;
import org.apache.fineract.useradministration.dormancy.UserDormantException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.authentication.www.BasicAuthenticationEntryPoint;

/**
 * Basic authentication's answer to a refused request, which says why when the reason is the caller's address (403) or
 * an API key (401 with its own code). Every other refusal is Basic's usual 401.
 */
public class FineractBasicAuthenticationEntryPoint extends BasicAuthenticationEntryPoint {

    @Override
    public void commence(final HttpServletRequest request, final HttpServletResponse response, final AuthenticationException authException)
            throws IOException {
        if (authException instanceof IpNotAllowedException) {
            write(response, 403, IpAccessGuard.NOT_ALLOWED, authException.getMessage());
            return;
        }
        if (authException instanceof UserDormantException) {
            write(response, 403, UserDormantException.CODE, authException.getMessage());
            return;
        }
        if (authException instanceof ApiKeyRejectedException) {
            write(response, 401, ApiKeyRejectedException.CODE, authException.getMessage());
            return;
        }
        super.commence(request, response, authException);
    }

    private static void write(final HttpServletResponse response, final int status, final String code, final String message)
            throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.getWriter().write(ApiGlobalErrorResponse.create(status, code, message, message).toJson());
    }
}
