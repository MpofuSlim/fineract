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
package org.apache.fineract.portfolio.accountalert.data;

import java.util.List;

/**
 * What a teller should see before acting for a client or on an account: the alerts in effect on it and on everyone and
 * everything around it, and the conditions the system knows about. acknowledgementRequired: at least one alert waits
 * for the user asking to acknowledge it before a cash posting (acknowledgementMinutes is how long an acknowledgement
 * counts; null when nothing waits for acknowledgements).
 */
public record ActiveAlertsData(Long clientId, Long savingsAccountId, Long loanId, List<AccountAlertData> alerts,
        List<AccountConditionData> conditions, boolean acknowledgementRequired, Integer acknowledgementMinutes) {
}
