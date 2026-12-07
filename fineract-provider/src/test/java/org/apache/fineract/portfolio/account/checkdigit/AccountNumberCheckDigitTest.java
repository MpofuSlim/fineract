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
package org.apache.fineract.portfolio.account.checkdigit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.apache.fineract.infrastructure.configuration.data.GlobalConfigurationPropertyData;
import org.apache.fineract.infrastructure.configuration.service.ConfigurationReadPlatformService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AccountNumberCheckDigitTest {

    private GlobalConfigurationPropertyData setting;
    private AccountNumberCheckDigit underTest;

    @BeforeEach
    void setUp() {
        this.setting = mock(GlobalConfigurationPropertyData.class);
        final ConfigurationReadPlatformService configuration = mock(ConfigurationReadPlatformService.class);
        when(configuration.retrieveGlobalConfiguration(AccountNumberCheckDigit.CONFIGURATION_NAME)).thenReturn(this.setting);
        this.underTest = new AccountNumberCheckDigit(configuration);
    }

    // ---- the algorithm ---------------------------------------------------------------------------------------------

    @Test
    void itIsLuhnsCheckDigit() {
        // the worked example of ISO/IEC 7812-1, and a card number any Luhn library accepts
        assertThat(AccountNumberCheckDigit.compute("7992739871")).isEqualTo('3');
        assertThat(AccountNumberCheckDigit.isValid("79927398713")).isTrue();
        assertThat(AccountNumberCheckDigit.isValid("4539578763621486")).isTrue();
        assertThat(AccountNumberCheckDigit.isValid("79927398710")).isFalse();
    }

    @Test
    void anAccountNumberGetsOneDigitComputedFromTheRest() {
        assertThat(AccountNumberCheckDigit.compute("000000123")).isEqualTo('0');
        assertThat(AccountNumberCheckDigit.compute("000000132")).isEqualTo('1');
        assertThat(AccountNumberCheckDigit.compute("000000001")).isEqualTo('8');
        assertThat(AccountNumberCheckDigit.compute("000000010")).isEqualTo('9');
        assertThat(AccountNumberCheckDigit.compute("123456789")).isEqualTo('7');
        assertThat(AccountNumberCheckDigit.compute("999999999")).isEqualTo('9');
    }

    @Test
    void everySingleWrongDigitIsCaught() {
        final String number = "1234567897";
        assertThat(AccountNumberCheckDigit.isValid(number)).isTrue();
        for (int position = 0; position < number.length(); position++) {
            for (char digit = '0'; digit <= '9'; digit++) {
                if (digit == number.charAt(position)) {
                    continue;
                }
                final String mistyped = number.substring(0, position) + digit + number.substring(position + 1);
                assertThat(AccountNumberCheckDigit.isValid(mistyped)).as("%s typed as %s", number, mistyped).isFalse();
            }
        }
    }

    @Test
    void twoNeighboursSwappedAreCaughtExceptNoughtAndNine() {
        // 000000123 typed as 000000132 used to be somebody else's account
        assertThat(AccountNumberCheckDigit.isValid("0000001230")).isTrue();
        assertThat(AccountNumberCheckDigit.isValid("0000001320")).isFalse();

        for (int a = 0; a <= 9; a++) {
            for (int b = 0; b <= 9; b++) {
                if (a == b) {
                    continue;
                }
                final String body = "00000" + a + b + "00";
                final String swapped = "00000" + b + a + "00" + AccountNumberCheckDigit.compute(body);
                final boolean noughtAndNine = (a == 0 && b == 9) || (a == 9 && b == 0);
                // the one swap Luhn's algorithm cannot see; known, and stated where the setting is described
                assertThat(AccountNumberCheckDigit.isValid(swapped)).as("%s%s swapped", a, b).isEqualTo(noughtAndNine);
            }
        }
    }

    @Test
    void lettersOfAPrefixCountAsOnAnIbanWhateverTheirCase() {
        assertThat(AccountNumberCheckDigit.compute("SAV000000042")).isEqualTo('1');
        assertThat(AccountNumberCheckDigit.compute("sav000000042")).isEqualTo('1');
        assertThat(AccountNumberCheckDigit.compute("LP01000000077")).isEqualTo('3');
        assertThat(AccountNumberCheckDigit.isValid("SAV0000000421")).isTrue();
        // a wrong letter is caught like a wrong digit
        assertThat(AccountNumberCheckDigit.isValid("SAW0000000421")).isFalse();
    }

    @Test
    void otherCharactersAreLeftOut() {
        assertThat(AccountNumberCheckDigit.compute("HO 000000042")).isEqualTo('5');
        assertThat(AccountNumberCheckDigit.compute("HO-000000042")).isEqualTo('5');
        assertThat(AccountNumberCheckDigit.compute("HO000000042")).isEqualTo('5');
        assertThat(AccountNumberCheckDigit.isValid(" HO 0000000425 ")).isTrue();
    }

    @Test
    void aNumberThatCannotHoldACheckDigitIsNotValid() {
        assertThat(AccountNumberCheckDigit.isValid(null)).isFalse();
        assertThat(AccountNumberCheckDigit.isValid("")).isFalse();
        assertThat(AccountNumberCheckDigit.isValid("0")).isFalse();
        // the check digit is a digit: a number ending in a letter has none
        assertThat(AccountNumberCheckDigit.isValid("00000012A")).isFalse();
        // a number from before the setting was enabled: here, one whose last digit happens not to be its check digit
        assertThat(AccountNumberCheckDigit.isValid("000000123")).isFalse();
    }

    // ---- the setting -----------------------------------------------------------------------------------------------

    @Test
    void withTheSettingOffANumberIsIssuedAsItWas() {
        when(this.setting.isEnabled()).thenReturn(false);

        assertThat(this.underTest.isEnabled()).isFalse();
        assertThat(this.underTest.appendIfEnabled("000000123")).isEqualTo("000000123");
    }

    @Test
    void withTheSettingOnANumberEndsInItsCheckDigit() {
        when(this.setting.isEnabled()).thenReturn(true);

        assertThat(this.underTest.isEnabled()).isTrue();
        assertThat(this.underTest.appendIfEnabled("000000123")).isEqualTo("0000001230");
        assertThat(this.underTest.appendIfEnabled("SAV000000042")).isEqualTo("SAV0000000421");
        assertThat(this.underTest.appendIfEnabled(null)).isNull();
    }

    @Test
    void aNumberThatAlreadyFillsTheColumnIsRefusedNotIssuedUnchecked() {
        when(this.setting.isEnabled()).thenReturn(true);

        // 19 characters leave room for the digit
        assertThat(this.underTest.appendIfEnabled("0000000000000000000")).hasSize(20).isEqualTo("00000000000000000000");
        assertThatThrownBy(() -> this.underTest.appendIfEnabled("00000000000000000000"))
                .isInstanceOfSatisfying(AccountNumberCheckDigitDoesNotFitException.class, e -> assertThat(e.getGlobalisationMessageCode())
                        .isEqualTo("error.msg.account.number.check.digit.does.not.fit"));
    }

    @Test
    void aCellWithoutTheSettingRowIssuesNumbersAsBefore() {
        final ConfigurationReadPlatformService configuration = mock(ConfigurationReadPlatformService.class);
        when(configuration.retrieveGlobalConfiguration(AccountNumberCheckDigit.CONFIGURATION_NAME)).thenReturn(null);

        assertThat(new AccountNumberCheckDigit(configuration).appendIfEnabled("000000123")).isEqualTo("000000123");
    }
}
