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
package org.apache.fineract.accounting.reconciliation.exception;

import org.apache.fineract.infrastructure.core.exception.AbstractPlatformResourceNotFoundException;

/** A reconciliation account, statement, line or match that does not exist, or that the user may not see (row 8). */
public final class ReconNotFoundException extends AbstractPlatformResourceNotFoundException {

    private ReconNotFoundException(final String code, final String message, final Object... args) {
        super(code, message, args);
    }

    public static ReconNotFoundException account(final Long id) {
        return new ReconNotFoundException("error.msg.recon.account.id.invalid", "Reconciliation account " + id + " does not exist", id);
    }

    public static ReconNotFoundException statement(final Long id) {
        return new ReconNotFoundException("error.msg.recon.statement.id.invalid", "Statement " + id + " does not exist", id);
    }

    public static ReconNotFoundException line(final Long id) {
        return new ReconNotFoundException("error.msg.recon.line.id.invalid", "Statement line " + id + " does not exist", id);
    }

    public static ReconNotFoundException match(final Long id) {
        return new ReconNotFoundException("error.msg.recon.match.id.invalid", "Match " + id + " does not exist", id);
    }
}
