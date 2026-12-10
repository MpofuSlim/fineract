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
package org.apache.fineract.infrastructure.regreturns.api;

import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.apache.fineract.infrastructure.regreturns.service.RegulatoryService.Generated;
import org.apache.fineract.infrastructure.regreturns.service.RegulatoryService.LayoutRun;
import org.apache.fineract.infrastructure.regreturns.service.ReportLayoutRenderer;
import org.apache.fineract.infrastructure.regreturns.service.ReturnCalculator;

/** The CSV renderings of a layout run and of a return. */
final class RegulatoryCsv {

    private RegulatoryCsv() {}

    static boolean wanted(final String format) {
        return format != null && "csv".equalsIgnoreCase(format.trim());
    }

    /** One line per row: its type (DATA, SUBTOTAL, TOTAL), its label (subtotals and the total), then the columns. */
    static Response layoutRun(final LayoutRun run) {
        return csv(fileName(run.layoutName()), printer -> {
            final List<Object> header = new ArrayList<>(List.of("Row", "Label"));
            header.addAll(run.columns());
            printer.printRecord(header);
            for (final ReportLayoutRenderer.Row row : run.rows()) {
                final List<Object> record = new ArrayList<>();
                record.add(row.type());
                record.add(row.label() == null ? "" : row.label());
                row.values().forEach(value -> record.add(cell(value)));
                printer.printRecord(record);
            }
        });
    }

    /** The heading, the lines (code, label, value) and the checks. */
    static Response generated(final Generated generated) {
        return csv(fileName(generated.returnCode() + "-" + generated.asOfDate()), printer -> {
            printer.printRecord("Return", generated.returnCode(), generated.returnName());
            printer.printRecord("Office", generated.officeName());
            printer.printRecord("Currency", generated.currencyCode());
            printer.printRecord("Period", generated.fromDate(), generated.asOfDate());
            printer.println();
            printer.printRecord("Code", "Line", "Value");
            for (final ReturnCalculator.LineValue line : generated.lines()) {
                printer.printRecord(line.code(), line.label(), cell(line.value()));
            }
            if (!generated.checks().isEmpty()) {
                printer.println();
                printer.printRecord("Check", "Left", "Right", "Difference", "Passed");
                for (final ReturnCalculator.CheckResult check : generated.checks()) {
                    printer.printRecord(check.name(), cell(check.left()), cell(check.right()), cell(check.difference()), check.passed());
                }
            }
        });
    }

    private static Object cell(final Object value) {
        if (value == null) {
            return "";
        }
        return value instanceof BigDecimal number ? number.toPlainString() : value;
    }

    private static String fileName(final String base) {
        return base.replaceAll("[^A-Za-z0-9._-]+", "_") + ".csv";
    }

    private interface Body {

        void write(CSVPrinter printer) throws IOException;
    }

    private static Response csv(final String fileName, final Body body) {
        final StringWriter out = new StringWriter();
        try (CSVPrinter printer = new CSVPrinter(out, CSVFormat.DEFAULT)) {
            body.write(printer);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
        return Response.ok(out.toString(), "text/csv").header("Content-Disposition", "attachment; filename=\"" + fileName + "\"").build();
    }
}
