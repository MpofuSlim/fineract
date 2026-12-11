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
package org.apache.fineract.useradministration.dormancy;

import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.ext.Provider;
import org.apache.fineract.infrastructure.core.data.ApiGlobalErrorResponse;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

/** A dormant account at the console's sign-in ({@code POST /authentication}): 403 with its own code. */
@Provider
@Component
@Scope("singleton")
public class UserDormantExceptionMapper implements ExceptionMapper<UserDormantException> {

    @Override
    public Response toResponse(final UserDormantException exception) {
        return Response.status(Response.Status.FORBIDDEN)
                .entity(ApiGlobalErrorResponse.create(403, UserDormantException.CODE, exception.getMessage(), exception.getMessage()))
                .type(MediaType.APPLICATION_JSON).build();
    }
}
