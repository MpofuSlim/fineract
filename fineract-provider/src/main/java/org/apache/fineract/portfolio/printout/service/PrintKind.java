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
package org.apache.fineract.portfolio.printout.service;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * What can be printed: a receipt slip for a savings transaction or a loan transaction, an accounting voucher for a
 * journal posting, and a certificate for a fixed or recurring deposit. Each kind ships a built-in layout, used until
 * the bank makes a template of that kind its default.
 */
public enum PrintKind {

    SAVINGS_RECEIPT, LOAN_RECEIPT, VOUCHER, DEPOSIT_CERTIFICATE;

    /** The kind named, in any case; null for anything else. */
    public static PrintKind of(final String name) {
        if (name == null) {
            return null;
        }
        for (final PrintKind kind : values()) {
            if (kind.name().equalsIgnoreCase(name.trim())) {
                return kind;
            }
        }
        return null;
    }

    /** The built-in layout of this kind. */
    public String builtIn() {
        final String resource = "/printouts/" + name().toLowerCase(Locale.ROOT).replace('_', '-') + ".html";
        try (InputStream in = PrintKind.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("Missing built-in layout " + resource);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
