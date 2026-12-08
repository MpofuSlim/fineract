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
package org.apache.fineract.portfolio.creditappraisal.service;

import static org.apache.fineract.portfolio.creditappraisal.service.AppraisalJson.fail;
import static org.apache.fineract.portfolio.creditappraisal.service.AppraisalJson.text;
import static org.apache.fineract.portfolio.creditappraisal.service.AppraisalJson.throwIf;

import com.google.gson.JsonElement;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.Period;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.data.ApiParameterError;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResult;
import org.apache.fineract.infrastructure.core.data.CommandProcessingResultBuilder;
import org.apache.fineract.infrastructure.core.exception.GeneralPlatformDomainRuleException;
import org.apache.fineract.infrastructure.core.serialization.FromJsonHelper;
import org.apache.fineract.infrastructure.core.service.DateUtils;
import org.apache.fineract.infrastructure.security.service.PlatformSecurityContext;
import org.apache.fineract.portfolio.client.blacklist.service.BlacklistStore;
import org.apache.fineract.portfolio.creditappraisal.data.CreditScoreData;
import org.apache.fineract.portfolio.creditappraisal.data.FinancialStatementData;
import org.apache.fineract.portfolio.creditappraisal.data.ScorecardData;
import org.apache.fineract.portfolio.creditappraisal.domain.ClientFactor;
import org.apache.fineract.portfolio.creditappraisal.domain.ScoreEngine;
import org.apache.fineract.portfolio.creditappraisal.domain.ScoreEngine.Card;
import org.apache.fineract.portfolio.creditappraisal.domain.ScoreEngine.Factor;
import org.apache.fineract.portfolio.creditappraisal.domain.ScoreEngine.Result;
import org.apache.fineract.portfolio.creditappraisal.domain.StatementFigures.Ratio;
import org.apache.fineract.portfolio.creditappraisal.exception.CreditScoreNotFoundException;
import org.apache.fineract.portfolio.creditappraisal.exception.FinancialStatementNotFoundException;
import org.apache.fineract.portfolio.creditappraisal.exception.ScorecardNotFoundException;
import org.apache.fineract.portfolio.creditappraisal.service.CreditAppraisalStore.ClientFacts;
import org.apache.fineract.portfolio.creditappraisal.service.CreditAppraisalStore.NewScore;
import org.springframework.stereotype.Service;

/**
 * Scores a client on an active scorecard and rates the score (rows 235, 236). Ratio factors read a financial statement
 * of the client's: the one named, else its newest active one. Client factors read the bank's records as they are today.
 * Every score is stored with each factor's value, band and points, so it can be explained later.
 */
@Service
@RequiredArgsConstructor
public class CreditScoreService {

    static final String SCORECARD_ID = "scorecardId";
    static final String STATEMENT_ID = "statementId";
    static final String LOAN_ID = "loanId";
    static final String CURRENCY_CODE = "currencyCode";
    private static final String RESOURCE = "creditscore";
    private static final Set<String> PARAMS = Set.of(SCORECARD_ID, STATEMENT_ID, LOAN_ID, CURRENCY_CODE);
    private static final BigDecimal DAYS_IN_YEAR = new BigDecimal("365.25");

    private final CreditAppraisalStore store;
    private final FinancialStatementService statements;
    private final BlacklistStore blacklist;
    private final FromJsonHelper fromJsonHelper;
    private final PlatformSecurityContext context;

    public CommandProcessingResult compute(final Long clientId, final JsonCommand command) {
        final ClientFacts client = this.statements.visibleClient(clientId);
        final JsonElement element = AppraisalJson.parse(this.fromJsonHelper, command.json(), PARAMS);
        final Long scorecardId = this.fromJsonHelper.extractLongNamed(SCORECARD_ID, element);
        final Long statementId = this.fromJsonHelper.extractLongNamed(STATEMENT_ID, element);
        final Long loanId = this.fromJsonHelper.extractLongNamed(LOAN_ID, element);
        String currencyCode = text(element, CURRENCY_CODE);
        final List<ApiParameterError> errors = new ArrayList<>();
        if (scorecardId == null) {
            errors.add(fail(RESOURCE, SCORECARD_ID, "cannot.be.blank", "scorecardId is required.", null));
        }
        if (loanId != null && !Objects.equals(this.store.loanClient(loanId).orElse(null), clientId)) {
            errors.add(fail(RESOURCE, LOAN_ID, "not.of.client", "Loan " + loanId + " is not this client's.", loanId));
        }
        if (currencyCode != null && !this.store.currencyInUse(currencyCode)) {
            errors.add(fail(RESOURCE, CURRENCY_CODE, "not.in.use", currencyCode + " is not one of the bank's currencies.", currencyCode));
        }
        throwIf(errors);

        final ScorecardData scorecard = this.store.scorecard(scorecardId).orElseThrow(() -> new ScorecardNotFoundException(scorecardId));
        if (!scorecard.active()) {
            throw new GeneralPlatformDomainRuleException("error.msg.creditscorecard.inactive",
                    "Scorecard " + scorecard.name() + " is deactivated and scores no one.", scorecardId);
        }
        FinancialStatementData statement = null;
        if (statementId != null) {
            statement = this.store.statement(clientId, statementId)
                    .orElseThrow(() -> new FinancialStatementNotFoundException(clientId, statementId));
            if (!statement.active()) {
                throw new GeneralPlatformDomainRuleException("error.msg.financialstatement.voided",
                        "Financial statement " + statementId + " was voided and cannot be scored.", statementId);
            }
        } else if (scorecard.factors().stream().anyMatch(f -> Ratio.fromCode(f.code()) != null)) {
            statement = this.store.latestActiveStatement(clientId).orElse(null);
        }
        if (currencyCode == null && statement != null) {
            currencyCode = statement.currencyCode();
        }

        final Map<String, BigDecimal> values = values(client, scorecard.factors(), statement, currencyCode);
        final Result result = ScoreEngine.score(new Card(scorecard.id(), scorecard.name(), true, scorecard.factors(), scorecard.grades()),
                values::get);
        final Long id = this.store.insertScore(new NewScore(clientId, scorecardId, statement == null ? null : statement.id(), loanId,
                result.score(), result.maxScore(), result.grade(), result.gradeDescription(), result.factors(),
                this.context.authenticatedUser().getId(), DateUtils.getBusinessLocalDate()));
        final Map<String, Object> changes = new HashMap<>();
        changes.put("score", CreditAppraisalStore.plain(result.score()));
        changes.put("maxScore", CreditAppraisalStore.plain(result.maxScore()));
        if (result.grade() != null) {
            changes.put("grade", result.grade());
        }
        if (statement != null) {
            changes.put(STATEMENT_ID, statement.id());
        }
        return new CommandProcessingResultBuilder().withCommandId(command.commandId()).withEntityId(id).withClientId(clientId)
                .withOfficeId(client.officeId()).withLoanId(loanId).with(changes).build();
    }

    public List<CreditScoreData> list(final Long clientId) {
        this.statements.visibleClient(clientId);
        return this.store.scores(clientId);
    }

    public CreditScoreData one(final Long clientId, final Long scoreId) {
        this.statements.visibleClient(clientId);
        return this.store.score(clientId, scoreId).orElseThrow(() -> new CreditScoreNotFoundException(clientId, scoreId));
    }

    /** Each factor's value; absent when unknown. */
    Map<String, BigDecimal> values(final ClientFacts client, final List<Factor> factors, final FinancialStatementData statement,
            final String currencyCode) {
        final Map<String, BigDecimal> values = new HashMap<>();
        final Map<Ratio, BigDecimal> ratios = statement == null ? Map.of() : this.statements.ratios(statement);
        final LocalDate today = DateUtils.getBusinessLocalDate();
        for (final Factor factor : factors) {
            final Ratio ratio = Ratio.fromCode(factor.code());
            final BigDecimal value = ratio != null ? ratios.get(ratio)
                    : clientValue(ClientFactor.fromCode(factor.code()), client, today, currencyCode);
            if (value != null) {
                values.put(factor.code(), CreditAppraisalStore.plain(value));
            }
        }
        return values;
    }

    private BigDecimal clientValue(final ClientFactor factor, final ClientFacts client, final LocalDate today, final String currencyCode) {
        if (factor == null) {
            return null;
        }
        final Long id = client.id();
        return switch (factor) {
            case YEARS_AS_CLIENT -> client.activationDate() == null ? null
                    : BigDecimal.valueOf(Math.max(0, ChronoUnit.DAYS.between(client.activationDate(), today))).divide(DAYS_IN_YEAR, 2,
                            RoundingMode.DOWN);
            case AGE_YEARS ->
                client.dateOfBirth() == null ? null : BigDecimal.valueOf(Period.between(client.dateOfBirth(), today).getYears());
            case ACTIVE_LOANS ->
                BigDecimal.valueOf(this.store.count("select count(*) from m_loan where client_id = ? and loan_status_id = 300", id));
            case LOANS_REPAID -> BigDecimal
                    .valueOf(this.store.count("select count(*) from m_loan where client_id = ? and loan_status_id in (600, 700)", id));
            case LOANS_WRITTEN_OFF ->
                BigDecimal.valueOf(this.store.count("select count(*) from m_loan where client_id = ? and loan_status_id = 601", id));
            case MAX_DAYS_IN_ARREARS -> BigDecimal.valueOf(this.store.earliestOverdueOnActiveLoans(id)
                    .map(since -> Math.max(0, ChronoUnit.DAYS.between(since, today))).orElse(0L));
            case SAVINGS_BALANCE -> currencyCode == null ? null : this.store.activeSavingsBalance(id, currencyCode);
            case ON_BLACKLIST -> this.blacklist.clientFacts(id).map(facts -> this.blacklist.activeMatchesForClient(facts).isEmpty() ? 0 : 1)
                    .map(BigDecimal::valueOf).orElse(BigDecimal.ZERO);
        };
    }
}
