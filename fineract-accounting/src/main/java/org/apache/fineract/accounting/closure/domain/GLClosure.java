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

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.apache.fineract.accounting.closure.api.GLClosureJsonInputParams;
import org.apache.fineract.accounting.closure.exception.GLClosureTypeException;
import org.apache.fineract.infrastructure.core.api.JsonCommand;
import org.apache.fineract.infrastructure.core.domain.AbstractAuditableCustom;
import org.apache.fineract.organisation.office.domain.Office;

@Entity
@Table(name = "acc_gl_closure", uniqueConstraints = {
        @UniqueConstraint(columnNames = { "office_id", "closing_date" }, name = "office_id_closing_date") })
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Getter
public class GLClosure extends AbstractAuditableCustom {

    @ManyToOne
    @JoinColumn(name = "office_id", nullable = false)
    private Office office;

    @Column(name = "is_deleted", nullable = false)
    private boolean deleted = true;

    @Column(name = "closing_date")
    private LocalDate closingDate;

    @Column(name = "comments", nullable = true, length = 500)
    private String comments;

    /**
     * {@link GLClosureType}: interim, preliminary or final (row 31). Interim on every closure made before types
     * existed.
     */
    @Column(name = "closure_type", nullable = false)
    private Integer closureType = GLClosureType.INTERIM.getValue();

    public GLClosure(final Office office, final LocalDate closingDate, final String comments, final GLClosureType closureType) {
        this.office = office;
        this.closureType = closureType.getValue();
        this.deleted = false;
        this.closingDate = closingDate;
        this.comments = StringUtils.defaultIfEmpty(comments, null);
        if (this.comments != null) {
            this.comments = this.comments.trim();
        }
    }

    public static GLClosure fromJson(final Office office, final JsonCommand command) {
        final LocalDate closingDate = command.localDateValueOfParameterNamed(GLClosureJsonInputParams.CLOSING_DATE.getValue());
        final String comments = command.stringValueOfParameterNamed(GLClosureJsonInputParams.COMMENTS.getValue());
        final Integer type = command.integerValueSansLocaleOfParameterNamed(GLClosureJsonInputParams.CLOSURE_TYPE.getValue());
        return new GLClosure(office, closingDate, comments, type == null ? GLClosureType.INTERIM : requireType(type));
    }

    public Map<String, Object> update(final JsonCommand command) {
        final Map<String, Object> actualChanges = new LinkedHashMap<>(5);
        handlePropertyUpdate(command, actualChanges, GLClosureJsonInputParams.COMMENTS.getValue(), this.comments);
        final String typeParam = GLClosureJsonInputParams.CLOSURE_TYPE.getValue();
        if (command.isChangeInIntegerSansLocaleParameterNamed(typeParam, this.closureType)) {
            final GLClosureType to = requireType(command.integerValueSansLocaleOfParameterNamed(typeParam));
            // a preliminary closure is made final; nothing else changes type (row 31)
            if (getType() != GLClosureType.PRELIMINARY || to != GLClosureType.FINAL) {
                throw GLClosureTypeException.changeNotAllowed(getId(), getType().name(), to.name());
            }
            this.closureType = to.getValue();
            actualChanges.put(typeParam, to.getValue());
        }
        return actualChanges;
    }

    /** Makes a preliminary closure final (row 30: a fiscal year's final close). Nothing else changes type. */
    public void makeFinal() {
        if (getType() != GLClosureType.PRELIMINARY) {
            throw GLClosureTypeException.changeNotAllowed(getId(), getType().name(), GLClosureType.FINAL.name());
        }
        this.closureType = GLClosureType.FINAL.getValue();
    }

    public GLClosureType getType() {
        final GLClosureType type = GLClosureType.fromInt(this.closureType);
        return type == null ? GLClosureType.INTERIM : type;
    }

    public boolean isFinal() {
        return getType() == GLClosureType.FINAL;
    }

    private static GLClosureType requireType(final Integer value) {
        final GLClosureType type = GLClosureType.fromInt(value);
        if (type == null) {
            throw GLClosureTypeException.invalidType(value);
        }
        return type;
    }

    private void handlePropertyUpdate(final JsonCommand command, final Map<String, Object> actualChanges, final String paramName,
            final String propertyToBeUpdated) {
        if (command.isChangeInStringParameterNamed(paramName, propertyToBeUpdated)) {
            final String newValue = command.stringValueOfParameterNamed(paramName);
            actualChanges.put(paramName, newValue);
            // now update actual property
            if (paramName.equals(GLClosureJsonInputParams.COMMENTS.getValue())) {
                this.comments = newValue;
            }
        }
    }

}
