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

import java.time.LocalDateTime;
import java.util.List;

/**
 * When a failed web hook delivery is tried again: after 1, 2, 5, 15 and 30 minutes, then 1, 2, 4, 8 and 12 hours. After
 * its eleventh failed attempt (about 28 hours after the first) it is abandoned, and only an operator's redelivery sends
 * it again.
 */
public final class HookRetries {

    static final List<Integer> DELAY_MINUTES = List.of(1, 2, 5, 15, 30, 60, 120, 240, 480, 720);
    public static final int MAX_ATTEMPTS = DELAY_MINUTES.size() + 1;

    private HookRetries() {}

    /** The time of the next attempt after {@code failedAttempts} failures, or null when the delivery is abandoned. */
    public static LocalDateTime next(final int failedAttempts, final LocalDateTime now) {
        if (failedAttempts >= MAX_ATTEMPTS) {
            return null;
        }
        if (failedAttempts < 1) {
            return now;
        }
        return now.plusMinutes(DELAY_MINUTES.get(failedAttempts - 1));
    }
}
