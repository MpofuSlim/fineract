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
package org.apache.fineract.infrastructure.hooks.delivery;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.FormBody;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okio.Buffer;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.domain.FineractContext;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.service.ThreadLocalContextUtil;
import org.apache.fineract.infrastructure.hooks.exception.HookNotFoundException;
import org.apache.fineract.infrastructure.hooks.processor.ProcessorHelper;
import org.apache.fineract.infrastructure.hooks.processor.WebHookService;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.creditarrangement.CreditJson;
import org.springframework.stereotype.Service;

/**
 * Web hook deliveries that are recorded and retried. Every delivery is written down before it is sent; the answer (a
 * 2xx is delivered, anything else or no answer is failed) is recorded against it; a failed delivery is tried again by
 * the Retry Hook Deliveries job on a fixed schedule, and abandoned after its last attempt; an operator can send any
 * delivery again. When the hook has a signing secret, every attempt is signed. Each attempt carries the delivery's id,
 * so a receiver can drop a delivery it has already handled.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class HookDeliveryService {

    public static final String DELIVERY_HEADER = "X-Fineract-Delivery";
    public static final String ATTEMPT_HEADER = "X-Fineract-Attempt";
    static final String RETENTION_DAYS = "hook-delivery-retention-days";
    private static final int DEFAULT_RETENTION_DAYS = 30;
    private static final int STALE_MINUTES = 10;
    private static final String RESOURCE = "hooksigningsecret";
    private static final Type MAP = new TypeToken<Map<String, Object>>() {}.getType();
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");

    private final HookDeliveryStore store;
    private final ProcessorHelper processorHelper;
    private final PlatformSecurityContext context;

    // ---- the first attempt, as the hook fires -----------------------------------------------------------------------

    /** Records the delivery and sends it without waiting; the answer is recorded when it arrives. */
    public void deliver(final Long hookId, final String url, final String contentType, final String payload, final String entityName,
            final String actionName, final FineractContext fineractContext) {
        final Long id = this.store.insert(hookId, entityName, actionName, contentType, payload);
        final Request request;
        try {
            request = request(id, 1, hookId, url, contentType, payload, entityName, actionName,
                    fineractContext.getTenantContext().getTenantIdentifier());
        } catch (RuntimeException e) {
            record(id, null, "The request could not be built: " + clean(e.getMessage(), url));
            return;
        }
        this.processorHelper.deliveryClient().newCall(request).enqueue(new Callback() {

            @Override
            public void onResponse(final Call call, final Response response) {
                try (response) {
                    inTenant(fineractContext, () -> record(id, response.code(), null));
                }
            }

            @Override
            public void onFailure(final Call call, final IOException e) {
                inTenant(fineractContext, () -> record(id, null, e.getClass().getSimpleName() + ": " + clean(e.getMessage(), url)));
            }
        });
    }

    // ---- later attempts ---------------------------------------------------------------------------------------------

    /** The job: releases attempts left mid-way, sends what is due, and deletes what is past keeping. */
    public int retryDue(final int limit, final long budgetMillis) {
        this.store.releaseStale(STALE_MINUTES);
        final long stop = System.currentTimeMillis() + budgetMillis;
        int sent = 0;
        for (final Long id : this.store.due(limit)) {
            if (System.currentTimeMillis() > stop) {
                break;
            }
            if (this.store.claim(id, HookDeliveryStore.FAILED)) {
                sendNow(id);
                sent++;
            }
        }
        this.store.purge(retentionDays());
        return sent;
    }

    /** An operator sends a delivery again now, whatever became of it, and sees the answer. */
    public CommandProcessingResult redeliver(final JsonCommand command) {
        final Long id = command.entityId();
        final HookDeliveryStore.Delivery delivery = this.store.byId(id).orElseThrow(() -> new HookDeliveryNotFoundException(id));
        if (!this.store.claim(id, HookDeliveryStore.FAILED, HookDeliveryStore.ABANDONED, HookDeliveryStore.DELIVERED)) {
            throw new GeneralPlatformDomainRuleException("error.msg.hook.delivery.in.progress",
                    "This delivery is being sent right now; try again in a moment.", id);
        }
        sendNow(id);
        final HookDeliveryStore.Delivery after = this.store.byId(id).orElse(delivery);
        final Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("status", after.status());
        changes.put("lastStatusCode", after.lastStatusCode());
        changes.put("lastError", after.lastError());
        changes.put("attempts", after.attempts());
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).with(changes).build();
    }

    /** One attempt of a claimed delivery, to wherever its hook points now. */
    void sendNow(final Long id) {
        final HookDeliveryStore.Delivery delivery = this.store.byId(id).orElse(null);
        if (delivery == null) {
            return;
        }
        final HookDeliveryStore.Target target = this.store.target(delivery.hookId()).orElse(null);
        if (target == null || !target.active() || !"Web".equalsIgnoreCase(target.templateName()) || target.url() == null
                || target.url().isBlank()) {
            this.store.failed(id, null, "The hook is switched off, has no payload URL, or is no longer a web hook.", null);
            return;
        }
        final Request request;
        try {
            request = request(id, delivery.attempts() + 1, delivery.hookId(), target.url(), delivery.contentType(), delivery.payload(),
                    delivery.entityName(), delivery.actionName(), ThreadLocalContextUtil.getTenant().getTenantIdentifier());
        } catch (RuntimeException e) {
            this.store.failed(id, null, "The request could not be built: " + clean(e.getMessage(), target.url()), null);
            return;
        }
        try (Response response = this.processorHelper.deliveryClient().newCall(request).execute()) {
            record(id, response.code(), null);
        } catch (IOException e) {
            record(id, null, e.getClass().getSimpleName() + ": " + clean(e.getMessage(), target.url()));
        }
    }

    private void record(final Long id, final Integer statusCode, final String error) {
        if (statusCode != null && statusCode >= 200 && statusCode < 300) {
            this.store.delivered(id, statusCode);
            return;
        }
        final int failedAttempts = this.store.attempts(id) + 1;
        final LocalDateTime next = HookRetries.next(failedAttempts, HookDeliveryStore.now());
        this.store.failed(id, statusCode, error != null ? error : "The receiver answered HTTP " + statusCode + ".", next);
        log.warn("Hook delivery {} failed (attempt {}): {}", id, failedAttempts, error != null ? error : "HTTP " + statusCode);
    }

    Request request(final Long id, final int attempt, final Long hookId, final String url, final String contentType, final String payload,
            final String entityName, final String actionName, final String tenantIdentifier) {
        final boolean json = contentType == null || contentType.toLowerCase(Locale.ROOT).contains("json");
        final byte[] body;
        final MediaType type;
        if (json) {
            body = payload.getBytes(StandardCharsets.UTF_8);
            type = JSON;
        } else {
            final Map<String, Object> fields = new Gson().fromJson(payload, MAP);
            final FormBody.Builder form = new FormBody.Builder();
            if (fields != null) {
                fields.forEach((key, value) -> form.add(key, String.valueOf(value)));
            }
            final FormBody built = form.build();
            final Buffer buffer = new Buffer();
            try {
                built.writeTo(buffer);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            body = buffer.readByteArray();
            type = built.contentType();
        }
        final Request.Builder builder = new Request.Builder().url(url).post(RequestBody.create(body, type))
                .header(WebHookService.ENTITY_HEADER, entityName).header(WebHookService.ACTION_HEADER, actionName)
                .header(WebHookService.TENANT_HEADER, tenantIdentifier).header(DELIVERY_HEADER, String.valueOf(id))
                .header(ATTEMPT_HEADER, String.valueOf(attempt));
        final String endpoint = System.getProperty("baseUrl");
        if (endpoint != null) {
            builder.header(WebHookService.ENDPOINT_HEADER, endpoint);
        }
        this.store.secret(hookId).ifPresent(
                secret -> builder.header(HookSignature.HEADER, HookSignature.header(secret, Instant.now().getEpochSecond(), body)));
        return builder.build();
    }

    // ---- signing secrets --------------------------------------------------------------------------------------------

    public CommandProcessingResult setSecret(final JsonCommand command) {
        final Long hookId = command.entityId();
        final Map<String, Object> body = command.json() == null || command.json().isBlank() ? Map.of()
                : new Gson().fromJson(command.json(), MAP);
        final Set<String> unknown = new java.util.HashSet<>(body == null ? Set.of() : body.keySet());
        unknown.remove("secret");
        final Object secret = body == null ? null : body.get("secret");
        if (!unknown.isEmpty() || !(secret instanceof String text) || !HookSignature.acceptable(text)) {
            CreditJson.throwIf(java.util.List.of(CreditJson.fail(RESOURCE, "secret", "invalid", "secret must be " + HookSignature.MIN_SECRET
                    + " to " + HookSignature.MAX_SECRET + " printable characters with no spaces, and nothing else may be sent.", null)));
        }
        if (!this.store.hookExists(hookId)) {
            throw new HookNotFoundException(hookId);
        }
        this.store.setSecret(hookId, (String) secret, this.context.authenticatedUser().getId());
        // the secret itself is never in a result, a log, or the command's stored body (the API strips it)
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(hookId).with(Map.of("hasSecret", true))
                .build();
    }

    public CommandProcessingResult deleteSecret(final JsonCommand command) {
        final Long hookId = command.entityId();
        if (!this.store.hookExists(hookId)) {
            throw new HookNotFoundException(hookId);
        }
        if (this.store.deleteSecret(hookId) == 0) {
            throw new GeneralPlatformDomainRuleException("error.msg.hook.signing.secret.not.set", "This hook has no signing secret.",
                    hookId);
        }
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(hookId).with(Map.of("hasSecret", false))
                .build();
    }

    // ---- helpers ----------------------------------------------------------------------------------------------------

    private int retentionDays() {
        final Integer days = this.store.configuredDays(RETENTION_DAYS);
        return days != null && days > 0 ? days : DEFAULT_RETENTION_DAYS;
    }

    /** An error never carries the hook's URL, which may hold a token in its path. */
    static String clean(final String message, final String url) {
        if (message == null) {
            return "no detail";
        }
        return url == null || url.isBlank() ? message : message.replace(url, "[payload URL]");
    }

    private static void inTenant(final FineractContext fineractContext, final Runnable work) {
        try {
            ThreadLocalContextUtil.init(fineractContext);
            work.run();
        } catch (RuntimeException e) {
            log.error("Could not record a hook delivery's outcome", e);
        } finally {
            ThreadLocalContextUtil.reset();
        }
    }
}
