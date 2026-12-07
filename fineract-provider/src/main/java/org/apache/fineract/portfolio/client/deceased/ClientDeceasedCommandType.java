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
package org.apache.fineract.portfolio.client.deceased;

/**
 * The three deceased-flag commands. Each is its own action, and so its own permission on CLIENT (FLAGDECEASED_CLIENT,
 * UPDATEDECEASED_CLIENT, UNFLAGDECEASED_CLIENT): a role can be allowed to flag a client and not to remove the flag.
 */
public enum ClientDeceasedCommandType {

    FLAG("flag", "FLAGDECEASED"), //
    UPDATE("update", "UPDATEDECEASED"), //
    UNFLAG("unflag", "UNFLAGDECEASED");

    private final String commandParam;
    private final String action;

    ClientDeceasedCommandType(final String commandParam, final String action) {
        this.commandParam = commandParam;
        this.action = action;
    }

    public String getCommandParam() {
        return this.commandParam;
    }

    public String getAction() {
        return this.action;
    }

    /** The command named by the API's {@code command} query parameter, or null when there is none by that name. */
    public static ClientDeceasedCommandType fromCommandParam(final String commandParam) {
        for (final ClientDeceasedCommandType type : values()) {
            if (type.commandParam.equals(commandParam)) {
                return type;
            }
        }
        return null;
    }
}
