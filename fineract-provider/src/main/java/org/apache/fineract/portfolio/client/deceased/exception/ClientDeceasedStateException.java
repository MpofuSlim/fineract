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
package org.apache.fineract.portfolio.client.deceased.exception;

import org.apache.fineract.infrastructure.core.exception.AbstractPlatformDomainRuleException;

/**
 * A deceased-flag command the client's state does not allow. Refused, never answered as done.
 */
public class ClientDeceasedStateException extends AbstractPlatformDomainRuleException {

    public ClientDeceasedStateException(final String code, final String message, final Object... args) {
        super(code, message, args);
    }

    public static ClientDeceasedStateException alreadyFlagged(final Long clientId) {
        return new ClientDeceasedStateException("error.msg.client.deceased.already.flagged",
                "Client " + clientId + " is already flagged as deceased", clientId);
    }

    /**
     * As {@link #alreadyFlagged(Long)}, keeping the database's refusal as the cause. A platform exception takes its
     * cause from among its message arguments and fixes it in its constructor, so it is passed there: initCause on one
     * of these throws.
     */
    public static ClientDeceasedStateException alreadyFlagged(final Long clientId, final Throwable cause) {
        return new ClientDeceasedStateException("error.msg.client.deceased.already.flagged",
                "Client " + clientId + " is already flagged as deceased", clientId, cause);
    }

    public static ClientDeceasedStateException notFlagged(final Long clientId) {
        return new ClientDeceasedStateException("error.msg.client.deceased.not.flagged",
                "Client " + clientId + " is not flagged as deceased", clientId);
    }

    /**
     * Someone blocked one of the client's loans in the same instant. Nothing was changed, and the command can be sent
     * again.
     */
    public static ClientDeceasedStateException accountsChanged(final Long clientId, final Throwable cause) {
        return new ClientDeceasedStateException("error.msg.client.deceased.accounts.changed",
                "An account of client " + clientId + " was blocked by someone else at the same moment. Nothing was changed; try again",
                clientId, cause);
    }
}
