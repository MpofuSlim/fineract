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
package org.apache.fineract.organisation.teller.limit;

import java.util.Arrays;

/**
 * The two decisions on an approval request. Each is its own permission on TELLER.
 */
public enum TellerLimitApprovalCommandType {

    APPROVE("approve", "APPROVELIMITAPPROVAL"), //
    REJECT("reject", "REJECTLIMITAPPROVAL");

    private final String commandParam;
    private final String action;

    TellerLimitApprovalCommandType(final String commandParam, final String action) {
        this.commandParam = commandParam;
        this.action = action;
    }

    public String getCommandParam() {
        return this.commandParam;
    }

    public String getAction() {
        return this.action;
    }

    /**
     * @return the command by its query parameter, or null when the parameter names none
     */
    public static TellerLimitApprovalCommandType fromCommandParam(final String commandParam) {
        return Arrays.stream(values()).filter(type -> type.commandParam.equals(commandParam)).findFirst().orElse(null);
    }
}
