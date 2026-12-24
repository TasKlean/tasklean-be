package com.tasklean.api.common.jpa;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.auditlog.AuditFieldChange;
import com.tasklean.api.domain.notificationsettings.ChannelOverride;
import com.tasklean.api.domain.notificationsettings.MemberNotificationSettings;
import com.tasklean.api.domain.notificationsettings.NotificationOverrides;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * The register of every record stored in a jsonb column. Hibernate builds its own Jackson mapper,
 * so neither Spring's leniency nor its naming configuration reaches one of these.
 */
class StoredDocumentContractTest {

    // Add a record here when it becomes the contents of a jsonb column.
    private static Stream<Class<?>> storedDocuments() {
        return Stream.of(NotificationContext.class, NotificationOverrides.class, MemberNotificationSettings.class,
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
    void storedDocument_everyComponentTypeIsOneTheMapperHandles(Class<?> document) {
        // The mapper Hibernate builds carries no modules, so a component whose type needs one
        // writes fine and then cannot be read back - and no row fails until it is loaded.
        Object populated = populatedInstance(document);

        assertThatCode(() -> {
            String json = HIBERNATE_MAPPER.writeValueAsString(populated);
            HIBERNATE_MAPPER.readValue(json, document);
        })
                .as("%s is stored in a jsonb column, so every component type must be one the "
                        + "mapper handles with no module registered", document.getSimpleName())
                .doesNotThrowAnyException();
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

    // Built the way Hibernate builds its own, so this test fails on exactly what a stored row
    // would fail on. Jackson 3: the format mapper is pinned to it in application.properties.
    private static final ObjectMapper HIBERNATE_MAPPER = JsonMapper.builder().build();

    // Every component filled, not left null: these documents omit their null keys, so an empty
    // one writes {} and reads back without the mapper ever having to handle a single type.
    private static Object populatedInstance(Class<?> document) {
        try {
            RecordComponent[] components = document.getRecordComponents();
            Class<?>[] types = Arrays.stream(components)
                    .map(RecordComponent::getType)
                    .toArray(Class<?>[]::new);
            Object[] values = Arrays.stream(components)
                    .map(StoredDocumentContractTest::sampleValue)
                    .toArray();
            return document.getDeclaredConstructor(types).newInstance(values);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Could not instantiate " + document.getSimpleName(), e);
        }
    }

    private static Object sampleValue(RecordComponent component) {
        Class<?> type = component.getType();
        if (type == String.class) {
            return "x";
        }
        if (type == boolean.class || type == Boolean.class) {
            return Boolean.TRUE;
        }
        if (type == LocalDateTime.class) {
            return LocalDateTime.of(2026, 1, 1, 12, 0);
        }
        if (type == int.class || type == Integer.class) {
            return 3;
        }
        if (type.isEnum()) {
            return type.getEnumConstants()[0];
        }
        // A nested document is itself in the register, so one level of a sample is enough.
        if (type.isRecord()) {
            return populatedInstance(type);
        }
        if (List.class.isAssignableFrom(type)) {
            return List.of("x");
        }
        if (Set.class.isAssignableFrom(type)) {
            return Set.of("x");
        }
        if (Map.class.isAssignableFrom(type)) {
            return Map.of();
        }
        throw new AssertionError("No sample for " + type.getName() + " on "
                + component.getDeclaringRecord().getSimpleName()
                + " - add one, so the round-trip really exercises that type");
    }
}
