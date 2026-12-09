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
package org.apache.fineract.portfolio.accountalert.exception;

import java.util.List;
import java.util.stream.Collectors;
import org.apache.fineract.infrastructure.core.exception.AbstractPlatformDomainRuleException;

/**
 * A cash posting refused (403) because an alert on the account, or on its holder, waits for the user making it to
 * acknowledge it. The arguments are the alerts' ids.
 */
public class AlertAcknowledgementRequiredException extends AbstractPlatformDomainRuleException {

    public AlertAcknowledgementRequiredException(final List<Long> alertIds, final int minutes) {
        super("error.msg.account.alert.acknowledgement.required",
                "Read and acknowledge the alert" + (alertIds.size() == 1 ? " " : "s ")
                        + alertIds.stream().map(String::valueOf).collect(Collectors.joining(", "))
                        + " before this cash transaction (POST /accountalerts/{id}?command=acknowledge). An acknowledgement counts for "
                        + minutes + " minutes.",
                alertIds.toArray());
    }
}
