package com.tasklean.api.domain.notification.dispatch;

import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import com.tasklean.api.domain.task.RecurrenceType;
import com.tasklean.api.domain.usersettings.AppLocale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The register of the notification wire format. {@code docs/notification-messages.schema.json} is
 * the one truth the notification service generates its types from, so a record that drifts from it
 * has to fail the build here rather than a consumer at three in the morning.
 */
class NotificationMessageContractTest {

    private static final Path SCHEMA_FILE = Path.of("docs", "notification-messages.schema.json");

    // The converter's mapper, built the way NotificationTopologyConfig builds it: no modules, so a
    // type needing one would be written here and then be unreadable on the other side.
    private static final JsonMapper WIRE_MAPPER = JsonMapper.builder().build();

    private static final SchemaRegistry SCHEMAS =
            SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);

    /**
     * Every message that crosses the broker, paired with the definition it must satisfy. Add a row
     * here when a message type is added, or its shape is not held to the schema at all.
     */
    private static Stream<Arguments> wireMessages() {
        return Stream.of(
                Arguments.of("notificationContext", populatedContext()),
                Arguments.of("notificationRecipient", populatedRecipient()),
                Arguments.of("notificationMessage", new NotificationMessage(
                        "ntf-1", NotificationEvent.TASK_ASSIGNED, populatedContext())),
                Arguments.of("accountNotificationMessage", new AccountNotificationMessage(
                        "ntf-2", NotificationEvent.PASSWORD_RESET_LINK, "usr-1",
                        populatedContext(), "Y2lwaGVydGV4dA==")),
                Arguments.of("channelMessage", new ChannelMessage(
                        "ntf-3", NotificationEvent.ROUND_COMPLETED, populatedRecipient(),
                        populatedContext())),
                Arguments.of("accountEmailMessage", new AccountEmailMessage(
                        "ntf-4", NotificationEvent.NEW_DEVICE_SIGN_IN, populatedRecipient(),
                        populatedContext(), "Y2lwaGVydGV4dA==")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("wireMessages")
    void wireMessage_serialisesToSomethingTheSchemaAccepts(String definition, Object message)
            throws IOException {
        JsonNode written = WIRE_MAPPER.valueToTree(message);

        List<Error> errors = schemaFor(definition).validate(written);

        assertThat(errors)
                .as("%s must satisfy #/$defs/%s - the notification service's types are generated "
                        + "from it", message.getClass().getSimpleName(), definition)
                .extracting(Error::getMessage)
                .isEmpty();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("wireMessages")
    void wireMessage_declaresExactlyTheFieldsTheSchemaDoes(String definition, Object message)
            throws IOException {
        // Validation alone catches a field added to the record, additionalProperties being false.
        // It cannot catch one removed, an absent optional field being legal - so the key sets are
        // compared as well, and drift is caught whichever way it went.
        Collection<String> written = WIRE_MAPPER.valueToTree(message).propertyNames();

        assertThat(written)
                .as("every field of %s must be declared in #/$defs/%s, and every declared field "
                        + "must still exist", message.getClass().getSimpleName(), definition)
                .containsExactlyInAnyOrderElementsOf(declaredFields(definition));
    }

    @Test
    void schema_isReadableAndNamesItself() throws IOException {
        JsonNode schema = WIRE_MAPPER.readTree(Files.readString(SCHEMA_FILE));

        assertThat(schema.path("$id").asString())
                .isEqualTo("https://tasklean.app/schemas/notification-messages.json");
    }

    // The definition as a schema of its own: the whole document's $defs are carried along, so an
    // internal $ref inside the definition still resolves.
    private Schema schemaFor(String definition) throws IOException {
        ObjectNode document = (ObjectNode) WIRE_MAPPER.readTree(Files.readString(SCHEMA_FILE));
        ObjectNode standalone = WIRE_MAPPER.createObjectNode();
        standalone.put("$schema", "https://json-schema.org/draft/2020-12/schema");
        standalone.set("$defs", document.get("$defs"));
        standalone.put("$ref", "#/$defs/" + definition);
        return SCHEMAS.getSchema(WIRE_MAPPER.writeValueAsString(standalone));
    }

    private Collection<String> declaredFields(String definition) throws IOException {
        JsonNode document = WIRE_MAPPER.readTree(Files.readString(SCHEMA_FILE));
        return document.path("$defs").path(definition).path("properties").propertyNames();
    }

    private static NotificationContext populatedContext() {
        // Populated, never empty: these records omit their null keys, so an empty one writes {}
        // and would prove nothing about any field.
        return NotificationContext.builder()
                .groupUid("grp-1").groupName("Apartment 4B")
                .actorMemberUid("gm-1").actorName("Alice")
                .taskUid("tsk-1").taskName("Take the bins out")
                .dueDate(LocalDateTime.of(2026, 12, 14, 20, 0))
                .recurrenceType(RecurrenceType.WEEKLY)
                .targetMemberUid("gm-2").targetName("Bob")
                .stakeMemberUids(Set.of("gm-1", "gm-2"))
                .changedFields(List.of("dueDate"))
                .deviceName("Chrome on Windows").ipAddress("203.0.113.7")
                .build();
    }

    private static NotificationRecipient populatedRecipient() {
        return new NotificationRecipient("usr-1", "gm-1", "member@tasklean.app", AppLocale.SL);
    }
}
