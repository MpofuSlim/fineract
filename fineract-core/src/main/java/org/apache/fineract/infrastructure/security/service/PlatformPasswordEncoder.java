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
package org.apache.fineract.infrastructure.security.service;

import org.apache.fineract.infrastructure.security.domain.PlatformUser;

public interface PlatformPasswordEncoder {

    String encode(PlatformUser appUser);

    /**
     * Whether a plain-text password is the one a stored hash was made from. Stored hashes are salted, so two hashes of
     * the same password never compare equal: this is the only way to tell that a password is being reused.
     *
     * @return false when either value is blank, or the stored value is not a hash this encoder can read
     */
    boolean matches(String rawPassword, String encodedPassword);
}
