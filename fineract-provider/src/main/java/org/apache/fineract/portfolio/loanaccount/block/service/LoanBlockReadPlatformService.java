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
package org.apache.fineract.portfolio.loanaccount.block.service;

import org.apache.fineract.infrastructure.core.service.Page;
import org.apache.fineract.portfolio.loanaccount.block.LoanBlockSide;
import org.apache.fineract.portfolio.loanaccount.block.data.LoanBlockData;
import org.apache.fineract.portfolio.loanaccount.block.data.LoanBlockSummaryData;

public interface LoanBlockReadPlatformService {

    /**
     * A loan's block state and block history. Not found for a loan outside the caller's office hierarchy.
     */
    LoanBlockSummaryData retrieveForLoan(Long loanId);

    /**
     * The standing blocks across the caller's office hierarchy, most recent first.
     *
     * @param side
     *            only blocks of this side, or null for both
     * @param automatic
     *            only blocks the arrears rule placed (true) or a person placed (false), or null for both
     */
    Page<LoanBlockData> retrieveStandingBlocks(LoanBlockSide side, Boolean automatic, Integer offset, Integer limit);
}
