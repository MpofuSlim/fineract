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
package org.apache.fineract.commands.fieldchange;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class FieldChangeReadService {

    private final JdbcTemplate jdbcTemplate;

    /** The field changes recorded for one command, in the order they were made. */
    public List<FieldChangeData> retrieveForCommand(final Long commandId) {
        return this.jdbcTemplate.query(
                "select id, entity_name, entity_id, field_name, old_value, new_value from m_command_field_change "
                        + "where command_source_id = ? order by id",
                (rs, rowNum) -> new FieldChangeData(rs.getLong("id"), rs.getString("entity_name"), rs.getString("entity_id"),
                        rs.getString("field_name"), rs.getString("old_value"), rs.getString("new_value")),
                commandId);
    }
}
