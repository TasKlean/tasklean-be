package com.tasklean.api.common.validation;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Bean Validation constraint accepting only a zone this runtime knows. The rule itself lives in
 * {@link TimeZoneValidator}. Applied at the boundary so an unknown zone is a 400 naming the field
 * rather than a 500 from the column, the same reasoning behind every {@code @Size} here.
 */
@Documented
@Constraint(validatedBy = TimeZoneValidator.class)
@Target({ElementType.FIELD, ElementType.PARAMETER})
@Retention(RetentionPolicy.RUNTIME)
public @interface ValidTimeZone {

    String message() default "Not a known time zone";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};
}
