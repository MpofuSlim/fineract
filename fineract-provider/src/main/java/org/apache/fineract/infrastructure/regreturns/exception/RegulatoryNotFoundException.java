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
package org.apache.fineract.infrastructure.regreturns.exception;

import org.apache.fineract.infrastructure.core.exception.AbstractPlatformResourceNotFoundException;

/** A report layout, regulatory return or submission that does not exist, or that lies outside the user's offices. */
public final class RegulatoryNotFoundException extends AbstractPlatformResourceNotFoundException {

    private RegulatoryNotFoundException(final String code, final String message, final Object... args) {
        super(code, message, args);
    }

    public static RegulatoryNotFoundException layout(final Long id) {
        return new RegulatoryNotFoundException("error.msg.reportlayout.id.invalid", "Report layout " + id + " does not exist", id);
    }

    public static RegulatoryNotFoundException regulatoryReturn(final Long id) {
        return new RegulatoryNotFoundException("error.msg.regulatoryreturn.id.invalid", "Regulatory return " + id + " does not exist", id);
    }

    public static RegulatoryNotFoundException submission(final Long id) {
        return new RegulatoryNotFoundException("error.msg.regulatoryreturn.submission.id.invalid",
                "Regulatory return submission " + id + " does not exist", id);
    }

    public static RegulatoryNotFoundException office(final Long id) {
        return new RegulatoryNotFoundException("error.msg.office.id.invalid", "Office with identifier " + id + " does not exist", id);
    }

    public static RegulatoryNotFoundException report(final String name) {
        return new RegulatoryNotFoundException("error.msg.reportlayout.report.invalid",
                "There is no table report named '" + name + "'. A layout works on a report that runs from SQL.", name);
    }
}
