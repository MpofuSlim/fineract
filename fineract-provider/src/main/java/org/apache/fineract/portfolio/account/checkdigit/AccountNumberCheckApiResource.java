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
package org.apache.fineract.portfolio.account.checkdigit;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.springframework.stereotype.Component;

/**
 * Checks the check digit of an account number as typed, for a screen that would rather ask than compute it.
 */
@Path("/v1/accountnumbers/check")
@Component
@Tag(name = "Account Number Check Digit", description = "With the configuration account-number-check-digit enabled, every account "
        + "number issued from then on (client, loan, savings, deposit, share, group, centre) ends in a Luhn check digit computed "
        + "from the rest; letters of a prefix count as on an IBAN (A is 10 up to Z as 35) and other characters are left out. "
        + "Numbers issued earlier keep the number they have.")
@RequiredArgsConstructor
public class AccountNumberCheckApiResource {

    private final PlatformSecurityContext context;
    private final AccountNumberCheckDigit checkDigit;
    private final DefaultToApiJsonSerializer<AccountNumberCheckData> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Check an account number's check digit", operationId = "checkAccountNumber", description = "Says whether the "
            + "last character of accountNo is the check digit of the rest, and whether numbers are being issued with one now. It "
            + "does not look the account up and says nothing about whether it exists. A number issued before the setting was "
            + "enabled has no check digit and reads as not valid. Any signed-in user may call it.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "OK", content = @Content(schema = @Schema(implementation = AccountNumberCheckApiResource.GetAccountNumberCheckResponse.class))) })
    public String check(@QueryParam("accountNo") @Parameter(description = "accountNo") final String accountNo) {
        this.context.authenticatedUser();

        final String typed = accountNo == null ? "" : accountNo.trim();
        return this.toApiJsonSerializer
                .serialize(new AccountNumberCheckData(typed, this.checkDigit.isEnabled(), AccountNumberCheckDigit.isValid(typed)));
    }

    @Schema(description = "GetAccountNumberCheckResponse")
    public static final class GetAccountNumberCheckResponse {

        private GetAccountNumberCheckResponse() {}

        @Schema(example = "0000001230")
        public String accountNo;
        @Schema(example = "true")
        public boolean checkDigitEnabled;
        @Schema(example = "true")
        public boolean valid;
    }
}
