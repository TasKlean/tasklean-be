package com.tasklean.api.common.validation;

import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

import java.time.ZoneId;
import java.util.Set;

/**
 * Accepts only an IANA zone name this runtime knows, for {@link ValidTimeZone}. Mirrors the
 * frontend's {@code isTimeZone}, which asks {@code Intl} the same question, so the API and the UI
 * accept exactly the same zones.
 */
public class TimeZoneValidator implements ConstraintValidator<ValidTimeZone, String> {

    // Held rather than asked for per call: getAvailableZoneIds builds a new set of some 600 names
    // each time, and this runs on every group write.
    private static final Set<String> KNOWN = Set.copyOf(ZoneId.getAvailableZoneIds());

    /**
     * @param value   the zone name, or null where the field is optional
     * @param context the validation context, unused - one message serves every failure
     * @return true for a name this runtime knows, and for null, which is a question for
     *         {@code @NotBlank} rather than for this rule
     */
    @Override
    public boolean isValid(String value, ConstraintValidatorContext context) {
        // Membership of the set, not ZoneId.of, which also parses "+01:00" and "GMT+2". An offset is
        // exactly what must not be stored: it cannot say when the clocks change, which is the
        // defect a stored zone exists to fix.
        return value == null || KNOWN.contains(value);
    }
}
