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
package org.apache.fineract.portfolio.crm.exception;

import org.apache.fineract.infrastructure.core.exception.AbstractPlatformResourceNotFoundException;

/** A CRM record, client, office or staff member that does not exist, or that lies outside the user's offices. */
public final class CrmNotFoundException extends AbstractPlatformResourceNotFoundException {

    private CrmNotFoundException(final String code, final String message, final Object... args) {
        super(code, message, args);
    }

    public static CrmNotFoundException lead(final Long id) {
        return new CrmNotFoundException("error.msg.crm.lead.id.invalid", "Lead " + id + " does not exist", id);
    }

    public static CrmNotFoundException activity(final Long id) {
        return new CrmNotFoundException("error.msg.crm.activity.id.invalid", "Activity " + id + " does not exist", id);
    }

    public static CrmNotFoundException client(final Long id) {
        return new CrmNotFoundException("error.msg.client.id.invalid", "Client with identifier " + id + " does not exist", id);
    }

    public static CrmNotFoundException office(final Long id) {
        return new CrmNotFoundException("error.msg.office.id.invalid", "Office with identifier " + id + " does not exist", id);
    }

    public static CrmNotFoundException staff(final Long id) {
        return new CrmNotFoundException("error.msg.staff.id.invalid", "Staff with identifier " + id + " does not exist", id);
    }
}
