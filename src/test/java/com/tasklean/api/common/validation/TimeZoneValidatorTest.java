package com.tasklean.api.common.validation;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TimeZoneValidatorTest {

    private final TimeZoneValidator validator = new TimeZoneValidator();

    @Test
    void isValid_knownZoneName_accepted() {
        assertThat(validator.isValid("Europe/Ljubljana", null)).isTrue();
        assertThat(validator.isValid("America/New_York", null)).isTrue();
        assertThat(validator.isValid("UTC", null)).isTrue();
    }

    @Test
    void isValid_null_accepted() {
        // Whether a zone is required is a question for @NotBlank; this rule only judges the ones
        // that are there, so an optional field composes with it.
        assertThat(validator.isValid(null, null)).isTrue();
    }

    @Test
    void isValid_fixedOffset_rejected() {
        // The whole reason a name is stored: an offset cannot say when the clocks change, so it
        // cannot answer what the next local day is. ZoneId.of would have parsed all three.
        assertThat(validator.isValid("+01:00", null)).isFalse();
        assertThat(validator.isValid("GMT+2", null)).isFalse();
        assertThat(validator.isValid("Z", null)).isFalse();
    }

    @Test
    void isValid_unknownOrMalformed_rejected() {
        assertThat(validator.isValid("Europe/Ljubljanaa", null)).isFalse();
        assertThat(validator.isValid("europe/ljubljana", null)).isFalse();
        assertThat(validator.isValid("", null)).isFalse();
        assertThat(validator.isValid("   ", null)).isFalse();
    }
}
