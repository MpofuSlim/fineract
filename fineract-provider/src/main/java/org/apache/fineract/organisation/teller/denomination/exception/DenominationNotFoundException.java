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
package org.apache.fineract.organisation.teller.denomination.exception;

import org.apache.fineract.infrastructure.core.exception.AbstractPlatformResourceNotFoundException;

/** A denomination, till or vault that does not exist, or that the user may not see (rows 122, 133). */
public final class DenominationNotFoundException extends AbstractPlatformResourceNotFoundException {

    private DenominationNotFoundException(final String code, final String message, final Object... args) {
        super(code, message, args);
    }

    public static DenominationNotFoundException denomination(final Long id) {
        return new DenominationNotFoundException("error.msg.denomination.id.invalid", "Denomination " + id + " does not exist", id);
    }

    public static DenominationNotFoundException till(final Long id) {
        return new DenominationNotFoundException("error.msg.denomination.till.invalid", "Till " + id + " does not exist", id);
    }

    public static DenominationNotFoundException vault(final Long id) {
        return new DenominationNotFoundException("error.msg.denomination.vault.invalid", "The vault of office " + id + " does not exist",
                id);
    }
}
