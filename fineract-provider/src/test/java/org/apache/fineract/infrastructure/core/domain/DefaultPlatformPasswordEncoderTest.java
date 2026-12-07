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
package org.apache.fineract.infrastructure.core.domain;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.apache.fineract.infrastructure.security.domain.BasicPasswordEncodablePlatformUser;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;

/**
 * Runs against the real delegating encoder the application configures (SecurityConfig.passwordEncoder), because the
 * point is how salted hashes behave: a mocked encoder is what let a hash-equality reuse check pass its tests while
 * refusing nothing.
 */
class DefaultPlatformPasswordEncoderTest {

    private final DefaultPlatformPasswordEncoder underTest = new DefaultPlatformPasswordEncoder(
            PasswordEncoderFactories.createDelegatingPasswordEncoder());

    private String encode(final String password) {
        return underTest.encode(new BasicPasswordEncodablePlatformUser().setId(1L).setUsername("").setPassword(password));
    }

    @Test
    void twoHashesOfOnePasswordDifferButBothMatchIt() {
        final String first = encode("Password1!");
        final String second = encode("Password1!");

        assertNotEquals(first, second);
        assertTrue(underTest.matches("Password1!", first));
        assertTrue(underTest.matches("Password1!", second));
    }

    @Test
    void aDifferentPasswordDoesNotMatch() {
        assertFalse(underTest.matches("Password2!", encode("Password1!")));
    }

    @Test
    void blankValuesMatchNothing() {
        final String hash = encode("Password1!");

        assertFalse(underTest.matches(null, hash));
        assertFalse(underTest.matches("", hash));
        assertFalse(underTest.matches("Password1!", null));
        assertFalse(underTest.matches("Password1!", " "));
    }

    @Test
    void aStoredValueNoEncoderCanReadMatchesNothing() {
        assertFalse(underTest.matches("Password1!", "Password1!"));
        assertFalse(underTest.matches("Password1!", "{unknown}Password1!"));
    }
}
