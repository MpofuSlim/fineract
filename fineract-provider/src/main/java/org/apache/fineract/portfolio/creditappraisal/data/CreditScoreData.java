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
package org.apache.fineract.portfolio.creditappraisal.data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.apache.fineract.portfolio.creditappraisal.domain.ScoreEngine.FactorResult;

/**
 * A client's credit score and rating, as computed (rows 235, 236), with each factor's value, band and points, so the
 * score can always be explained.
 */
public record CreditScoreData(Long id, Long clientId, Long scorecardId, String scorecardName, Long statementId, Long loanId,
        BigDecimal score, BigDecimal maxScore, String grade, String gradeDescription, List<FactorResult> factors, String computedBy,
        LocalDate computedOnDate) {
}
