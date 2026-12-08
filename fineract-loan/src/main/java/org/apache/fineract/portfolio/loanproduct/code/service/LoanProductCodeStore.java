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
package org.apache.fineract.portfolio.loanproduct.code.service;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.apache.fineract.infrastructure.core.domain.JdbcSupport;
import org.apache.fineract.portfolio.loanproduct.code.data.LoanProductCodeData;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

/**
 * Every statement that reads or writes m_loan_product_code and m_loan.loan_product_code_id. Plain SQL with bound
 * parameters, so it runs unchanged on PostgreSQL and MySQL.
 */
@Component
@RequiredArgsConstructor
public class LoanProductCodeStore {

    private static final String COLUMNS = "c.id as id, c.product_id as productId, c.code as code, c.name as name, "
            + "c.interest_rate_per_period as interestRatePerPeriod, c.number_of_repayments as numberOfRepayments, "
            + "c.min_principal as minPrincipal, c.max_principal as maxPrincipal, c.is_active as active, "
            + "(select count(*) from m_loan l where l.loan_product_code_id = c.id) as loanCount";

    private static final RowMapper<LoanProductCodeData> MAPPER = LoanProductCodeStore::map;

    private final JdbcTemplate jdbcTemplate;

    /** The ranges a code must sit inside, as the loan product has them; any of them may be null (no bound). */
    public record ProductRanges(BigDecimal minPrincipal, BigDecimal maxPrincipal, BigDecimal minInterestRate, BigDecimal maxInterestRate,
            Integer minRepayments, Integer maxRepayments) {
    }

    /** A saved loan's terms, as the code rules compare them. */
    public record LoanTerms(Long loanId, Long productId, BigDecimal principal, BigDecimal interestRatePerPeriod,
            Integer numberOfRepayments) {
    }

    /** The terms of a loan as saved (read after the application is flushed, in the same transaction). */
    public Optional<LoanTerms> loanTerms(final Long loanId) {
        return this.jdbcTemplate
                .query("select id, product_id, principal_amount_proposed, nominal_interest_rate_per_period, "
                        + "number_of_repayments from m_loan where id = ?",
                        (rs, i) -> new LoanTerms(rs.getLong("id"), rs.getLong("product_id"), rs.getBigDecimal("principal_amount_proposed"),
                                rs.getBigDecimal("nominal_interest_rate_per_period"), JdbcSupport.getInteger(rs, "number_of_repayments")),
                        loanId)
                .stream().findFirst();
    }

    public List<LoanProductCodeData> findByProduct(final Long productId) {
        return this.jdbcTemplate.query("select " + COLUMNS + " from m_loan_product_code c where c.product_id = ? order by c.code", MAPPER,
                productId);
    }

    public Optional<LoanProductCodeData> findOne(final Long productId, final Long codeId) {
        return this.jdbcTemplate
                .query("select " + COLUMNS + " from m_loan_product_code c where c.product_id = ? and c.id = ?", MAPPER, productId, codeId)
                .stream().findFirst();
    }

    /** The code a loan names, or empty. */
    public Optional<LoanProductCodeData> findForLoan(final Long loanId) {
        return this.jdbcTemplate.query(
                "select " + COLUMNS + " from m_loan_product_code c join m_loan l on l.loan_product_code_id = c.id " + "where l.id = ?",
                MAPPER, loanId).stream().findFirst();
    }

    /** Whether the product has another code spelled the same way, ignoring letter case. */
    public boolean codeTaken(final Long productId, final String code, final Long exceptCodeId) {
        final Long count = this.jdbcTemplate.queryForObject(
                "select count(*) from m_loan_product_code where product_id = ? and upper(code) = upper(?) and id <> ?", Long.class,
                productId, code, exceptCodeId == null ? -1L : exceptCodeId);
        return count != null && count > 0;
    }

    public Optional<ProductRanges> productRanges(final Long productId) {
        return this.jdbcTemplate.query(
                "select min_principal_amount, max_principal_amount, "
                        + "min_nominal_interest_rate_per_period, max_nominal_interest_rate_per_period, min_number_of_repayments, "
                        + "max_number_of_repayments from m_product_loan where id = ?",
                (rs, i) -> new ProductRanges(rs.getBigDecimal("min_principal_amount"), rs.getBigDecimal("max_principal_amount"),
                        rs.getBigDecimal("min_nominal_interest_rate_per_period"), rs.getBigDecimal("max_nominal_interest_rate_per_period"),
                        JdbcSupport.getInteger(rs, "min_number_of_repayments"), JdbcSupport.getInteger(rs, "max_number_of_repayments")),
                productId).stream().findFirst();
    }

    public Long insert(final Long productId, final String code, final String name, final BigDecimal interestRatePerPeriod,
            final Integer numberOfRepayments, final BigDecimal minPrincipal, final BigDecimal maxPrincipal, final boolean active) {
        this.jdbcTemplate.update(
                "insert into m_loan_product_code (product_id, code, name, interest_rate_per_period, number_of_repayments, "
                        + "min_principal, max_principal, is_active) values (?, ?, ?, ?, ?, ?, ?, ?)",
                productId, code, name, interestRatePerPeriod, numberOfRepayments, minPrincipal, maxPrincipal, active);
        // the unique key on (product_id, code) makes this the row just written
        return this.jdbcTemplate.queryForObject("select id from m_loan_product_code where product_id = ? and code = ?", Long.class,
                productId, code);
    }

    public void update(final Long codeId, final String code, final String name, final BigDecimal interestRatePerPeriod,
            final Integer numberOfRepayments, final BigDecimal minPrincipal, final BigDecimal maxPrincipal, final boolean active) {
        this.jdbcTemplate.update(
                "update m_loan_product_code set code = ?, name = ?, interest_rate_per_period = ?, number_of_repayments = ?, "
                        + "min_principal = ?, max_principal = ?, is_active = ? where id = ?",
                code, name, interestRatePerPeriod, numberOfRepayments, minPrincipal, maxPrincipal, active, codeId);
    }

    public void delete(final Long codeId) {
        this.jdbcTemplate.update("delete from m_loan_product_code where id = ?", codeId);
    }

    /** Names a code on a loan, or clears it with null. */
    public void setLoanCode(final Long loanId, final Long codeId) {
        this.jdbcTemplate.update("update m_loan set loan_product_code_id = ? where id = ?", codeId, loanId);
    }

    private static LoanProductCodeData map(final ResultSet rs, final int rowNum) throws SQLException {
        return new LoanProductCodeData(rs.getLong("id"), rs.getLong("productId"), rs.getString("code"), rs.getString("name"),
                plain(rs.getBigDecimal("interestRatePerPeriod")), JdbcSupport.getInteger(rs, "numberOfRepayments"),
                plain(rs.getBigDecimal("minPrincipal")), plain(rs.getBigDecimal("maxPrincipal")), rs.getBoolean("active"),
                rs.getLong("loanCount"));
    }

    /** 1.500000 as 1.5 and 5000.000000 as 5000 (never 5E+3, which is what stripTrailingZeros alone gives). */
    static BigDecimal plain(final BigDecimal value) {
        if (value == null) {
            return null;
        }
        final BigDecimal stripped = value.stripTrailingZeros();
        return stripped.scale() < 0 ? stripped.setScale(0) : stripped;
    }
}
