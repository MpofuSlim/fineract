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
package org.apache.fineract.infrastructure.security.alert;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/** Counters for alerts raised and emails sent, when a meter registry exists; nothing otherwise. */
@Component
public class SecurityAlertMetrics {

    private final ObjectProvider<MeterRegistry> registry;

    public SecurityAlertMetrics(final ObjectProvider<MeterRegistry> registry) {
        this.registry = registry;
    }

    void raised(final String kind, final String severity) {
        final MeterRegistry r = this.registry.getIfAvailable();
        if (r != null) {
            r.counter("innbucks.security.alerts", "kind", kind, "severity", severity).increment();
        }
    }

    void emailed(final int sent, final int failed) {
        final MeterRegistry r = this.registry.getIfAvailable();
        if (r != null) {
            r.counter("innbucks.security.alert.emails", "outcome", "sent").increment(sent);
            r.counter("innbucks.security.alert.emails", "outcome", "failed").increment(failed);
        }
    }
}
