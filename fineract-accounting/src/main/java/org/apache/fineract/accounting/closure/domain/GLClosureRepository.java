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
package org.apache.fineract.accounting.closure.domain;

import java.time.LocalDate;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface GLClosureRepository extends JpaRepository<GLClosure, Long>, JpaSpecificationExecutor<GLClosure> {

    @Query("select closure from GLClosure closure where closure.closingDate = (select max(closure1.closingDate) from GLClosure closure1 where closure1.office.id=:officeId)  and closure.office.id= :officeId")
    GLClosure getLatestGLClosureByBranch(@Param("officeId") Long officeId);

    /** The closure that closed a date in an office: the earliest one on or after it, or none (row 31). */
    @Query("select closure from GLClosure closure where closure.office.id = :officeId and closure.closingDate = (select min(closure1.closingDate) from GLClosure closure1 where closure1.office.id = :officeId and closure1.closingDate >= :date)")
    GLClosure getClosureCovering(@Param("officeId") Long officeId, @Param("date") LocalDate date);

    /** Whether a final closure on or after a date exists in an office (row 31). */
    @Query("select count(closure) from GLClosure closure where closure.office.id = :officeId and closure.closureType = 300 and closure.closingDate >= :date")
    long countFinalOnOrAfter(@Param("officeId") Long officeId, @Param("date") LocalDate date);

    // EclipseLink's JPQL refuses "select count(x) > 0", so the boolean is worked out here
    default boolean existsFinalOnOrAfter(final Long officeId, final LocalDate date) {
        return countFinalOnOrAfter(officeId, date) > 0;
    }

    /** Whether a fiscal period or year made this closure (row 30): it is then changed only through the fiscal year. */
    // EclipseLink's native queries take positional parameters only
    @Query(value = "select count(*) from m_fiscal_closure where gl_closure_id = ?1", nativeQuery = true)
    long countFiscalOwned(Long closureId);

    default boolean isFiscalOwned(final Long closureId) {
        return countFiscalOwned(closureId) > 0;
    }
}
