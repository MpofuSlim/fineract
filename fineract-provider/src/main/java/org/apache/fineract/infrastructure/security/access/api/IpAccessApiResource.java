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
package org.apache.fineract.infrastructure.security.access.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import java.net.InetAddress;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.commands.domain.CommandWrapper;
import org.apache.fineract.commands.service.CommandWrapperBuilder;
import org.apache.fineract.commands.service.PortfolioCommandSourceWritePlatformService;
import org.apache.fineract.infrastructure.core.serialization.DefaultToApiJsonSerializer;
import org.apache.fineract.infrastructure.security.access.ClientAddress;
import org.apache.fineract.infrastructure.security.access.ClientAddressResolver;
import org.apache.fineract.infrastructure.security.access.IpAccessStore;
import org.apache.fineract.infrastructure.security.access.IpNetwork;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.springframework.stereotype.Component;

@Path("/v1/ipaccess")
@Component
@Tag(name = "IP Access", description = "Which addresses may reach the API: the tenant's allow-list (enforced by the global configuration "
        + "ip-allow-list), the ranges a user is held to, and blocked addresses, blocked by hand or automatically after too many failed "
        + "sign-ins (ip-auto-block, ip-auto-block-window-minutes, ip-auto-block-minutes). Internal addresses are never held to the "
        + "allow-list and never blocked.")
@RequiredArgsConstructor
public class IpAccessApiResource {

    private final PlatformSecurityContext context;
    private final IpAccessStore store;
    private final ClientAddressResolver resolver;
    private final PortfolioCommandSourceWritePlatformService commandsSourceWritePlatformService;
    private final DefaultToApiJsonSerializer<Object> toApiJsonSerializer;

    @GET
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "The address rules", operationId = "retrieveIpAccess", description = "The settings, the allow-list, the ranges "
            + "users are held to, the trusted proxies and internal networks of this deployment, and the caller's own address as the "
            + "server sees it. Needs READ_IPACCESSRULE.")
    public String retrieve() {
        this.context.authenticatedUser().validateHasReadPermission("IPACCESSRULE");
        final Map<String, Object> out = new LinkedHashMap<>(callerView());
        out.put("settings", this.store.settings());
        out.put("trustedProxies", this.resolver.trustedProxies().stream().map(IpNetwork::text).toList());
        out.put("internalNetworks", this.resolver.internalNetworks().stream().map(IpNetwork::text).toList());
        out.put("rules", this.store.rules());
        return this.toApiJsonSerializer.serialize(out);
    }

    @GET
    @Path("me")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "The caller's own address", operationId = "retrieveIpAccessMe", description = "The address the server sees this "
            + "request coming from, whether it is internal, and whether the allow-list holds it. Any signed-in user.")
    public String me() {
        this.context.authenticatedUser();
        return this.toApiJsonSerializer.serialize(callerView());
    }

    private Map<String, Object> callerView() {
        final ClientAddress.Current caller = ClientAddress.get();
        final InetAddress address = caller == null ? null : IpNetwork.literal(caller.ip());
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("callerAddress", caller == null ? null : caller.ip());
        out.put("callerInternal", caller != null && caller.internal());
        out.put("callerOnAllowList", address != null && this.store.snapshot().tenantAllows(address));
        return out;
    }

    @POST
    @Path("rules")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Add an address rule", operationId = "createIpAccessRule", description = "cidr (an address or a.b.c.d/n range, "
            + "IPv4 or IPv6), userId (optional: the rule holds that user to its ranges instead of opening the allow-list; the first "
            + "range held to a user takes effect at once), description (up to 200). Refused when it would lock the caller out. Needs "
            + "CREATE_IPACCESSRULE.")
    public String createRule(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final CommandWrapper request = new CommandWrapperBuilder().createIpAccessRule().withJson(apiRequestBodyAsJson).build();
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(request));
    }

    @DELETE
    @Path("rules/{ruleId}")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Remove an address rule", operationId = "deleteIpAccessRule", description = "Refused when it would lock the "
            + "caller out. Needs DELETE_IPACCESSRULE.")
    public String deleteRule(@PathParam("ruleId") @Parameter(description = "ruleId") final Long ruleId) {
        final CommandWrapper request = new CommandWrapperBuilder().deleteIpAccessRule(ruleId).withJson("{}").build();
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(request));
    }

    @GET
    @Path("blocks")
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Blocked addresses", operationId = "retrieveIpBlocks", description = "The addresses blocked now; all=true adds "
            + "those blocked before, newest first (limit, default 100, at most 1000). automatic=true when blocked for failed sign-ins. "
            + "Needs READ_IPBLOCK.")
    public String blocks(@QueryParam("all") @Parameter(description = "all") final Boolean all,
            @QueryParam("limit") @Parameter(description = "limit") final Integer limit) {
        this.context.authenticatedUser().validateHasReadPermission("IPBLOCK");
        return this.toApiJsonSerializer.serialize(this.store.blocks(!Boolean.TRUE.equals(all), limit == null ? 100 : limit));
    }

    @POST
    @Path("blocks")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Block an address", operationId = "blockIp", description = "ip, reason (required, up to 200), minutes (optional; "
            + "left out, until unblocked). Never an internal address or the caller's own. Needs CREATE_IPBLOCK.")
    public String block(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final CommandWrapper request = new CommandWrapperBuilder().blockIp().withJson(apiRequestBodyAsJson).build();
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(request));
    }

    @POST
    @Path("blocks/unblock")
    @Consumes({ MediaType.APPLICATION_JSON })
    @Produces({ MediaType.APPLICATION_JSON })
    @Operation(summary = "Unblock an address", operationId = "unblockIp", description = "ip. 404 when it is not blocked. Needs DELETE_IPBLOCK.")
    public String unblock(@Parameter(hidden = true) final String apiRequestBodyAsJson) {
        final CommandWrapper request = new CommandWrapperBuilder().unblockIp().withJson(apiRequestBodyAsJson).build();
        return this.toApiJsonSerializer.serialize(this.commandsSourceWritePlatformService.logCommandSource(request));
    }
}
