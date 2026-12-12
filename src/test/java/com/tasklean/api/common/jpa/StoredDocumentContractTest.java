package com.tasklean.api.common.jpa;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.tasklean.api.domain.auditlog.AuditFieldChange;
import com.tasklean.api.domain.notificationsettings.ChannelOverride;
import com.tasklean.api.domain.notificationsettings.MemberNotificationSettings;
import com.tasklean.api.domain.notificationsettings.NotificationOverrides;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The register of every record stored in a jsonb column. Hibernate builds its own Jackson mapper,
 * so neither Spring's leniency nor its naming configuration reaches one of these.
 */
class StoredDocumentContractTest {

    // Add a record here when it becomes the contents of a jsonb column.
    private static Stream<Class<?>> storedDocuments() {
        return Stream.of(NotificationOverrides.class, MemberNotificationSettings.class,
                ChannelOverride.class, AuditFieldChange.class);
    }

    @ParameterizedTest
    @MethodSource("storedDocuments")
    void storedDocument_toleratesAKeyItCannotMap(Class<?> document) {
        JsonIgnoreProperties annotation = document.getAnnotation(JsonIgnoreProperties.class);

        assertThat(annotation)
                .as("%s is stored, and a stored row outlives the shape that wrote it, so a "
                        + "retired field must not make it unreadable", document.getSimpleName())
                .isNotNull();
        assertThat(annotation.ignoreUnknown()).isTrue();
    }

    @ParameterizedTest
    @MethodSource("storedDocuments")
    void storedDocument_derivedAccessorIsNotWrittenAsAKey(Class<?> document) {
        List<String> components = Arrays.stream(document.getRecordComponents())
                .map(component -> component.getName()).toList();

        // A bean-shaped method is a property to Jackson whether it was meant as one or not, so a
        // convenience accessor silently becomes a stored key.
        List<String> leaking = Arrays.stream(document.getDeclaredMethods())
                .filter(method -> Modifier.isPublic(method.getModifiers()))
                .filter(method -> method.getParameterCount() == 0)
                .filter(method -> method.getName().startsWith("is")
                        || method.getName().startsWith("get"))
                .filter(method -> !components.contains(method.getName()))
                .filter(method -> !method.isAnnotationPresent(JsonIgnore.class))
                .map(Method::getName)
                .toList();

        assertThat(leaking)
                .as("%s would store a key of its own for each of these; mark them @JsonIgnore",
                        document.getSimpleName())
                .isEmpty();
    }
}
