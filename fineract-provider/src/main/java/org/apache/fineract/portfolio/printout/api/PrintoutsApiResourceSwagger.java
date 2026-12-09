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
package org.apache.fineract.portfolio.printout.api;

import io.swagger.v3.oas.annotations.media.Schema;

/** Swagger shapes of the print template and printout endpoints. */
final class PrintoutsApiResourceSwagger {

    private PrintoutsApiResourceSwagger() {}

    @Schema(description = "A print template")
    public static final class PrintTemplate {

        private PrintTemplate() {}

        @Schema(example = "3")
        public Long id;
        @Schema(example = "Branch cash slip")
        public String name;
        @Schema(example = "SAVINGS_RECEIPT")
        public String kind;
        @Schema(example = "<html><body><h1>{{headOffice.name}}</h1><p>{{transaction.type}} {{transaction.currency}} {{transaction.amount}}</p></body></html>")
        public String body;
        @Schema(example = "true")
        public Boolean isDefault;
        public String createdBy;
        public String createdAt;
        public String updatedBy;
        public String updatedAt;
    }

    @Schema(description = "A new print template")
    public static final class PostPrintTemplateRequest {

        private PostPrintTemplateRequest() {}

        @Schema(example = "Branch cash slip")
        public String name;
        @Schema(example = "SAVINGS_RECEIPT")
        public String kind;
        @Schema(example = "<html><body>{{transaction.amount}}</body></html>")
        public String body;
        @Schema(example = "true")
        public Boolean isDefault;
    }

    @Schema(description = "A printout in the register")
    public static final class Printout {

        private Printout() {}

        @Schema(example = "41")
        public Long id;
        @Schema(example = "SAVINGS_RECEIPT")
        public String kind;
        @Schema(example = "1207", description = "The id printed")
        public String recordRef;
        @Schema(example = "1")
        public Long officeId;
        @Schema(example = "Head Office")
        public String officeName;
        @Schema(example = "3", description = "Absent for the built-in layout")
        public Long templateId;
        @Schema(example = "Branch cash slip")
        public String templateName;
        @Schema(example = "2", description = "1 is the original")
        public Integer copyNumber;
        @Schema(example = "teller.one")
        public String printedBy;
        @Schema(example = "[2026, 12, 9, 10, 15, 2]", description = "UTC")
        public String printedAt;
    }
}
