package com.tasklean.api.domain.notification.dispatch.wire;

import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import com.tasklean.api.domain.notification.dispatch.SealedMessage;
import com.tasklean.api.domain.notification.dispatch.message.NotificationRecipient;
import com.tasklean.api.domain.notification.dispatch.message.PushRecipient;
import com.tasklean.api.domain.notification.dispatch.message.WebPushSubscription;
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
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The register of the notification wire format. {@code docs/notification-messages.schema.json} is
 * the one truth the notification service generates its types from, so a record that drifts from it
 * has to fail the build here rather than a consumer at three in the morning.
 *
 * <p>Only the sealed shapes are here. The rich records the dispatcher passes around never touch
 * JSON, so holding them to a schema would assert something that cannot happen; a payload is
 * validated <em>before</em> it is encrypted, with no key involved, which is the same thing the
 * sender's own contract test does from the other side.
 */
class NotificationMessageContractTest {

    private static final Path SCHEMA_FILE = Path.of("docs", "notification-messages.schema.json");

    // The converter's mapper, built the way NotificationTopologyConfig builds it: no modules, so a
    // type needing one would be written here and then be unreadable on the other side.
    private static final JsonMapper WIRE_MAPPER = JsonMapper.builder().build();

    // Well-formed rather than real: the envelope's data is held to a length and an alphabet, and
    // producing actual ciphertext here would test the cipher instead of the shape.
    private static final String STAND_IN_CIPHERTEXT = java.util.Base64.getEncoder()
            .encodeToString("twelve IV bytes, some ciphertext, and a tag".getBytes());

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
                Arguments.of("sealedEnvelope", new SealedMessage(
                        "ntf-1", NotificationEvent.TASK_ASSIGNED, STAND_IN_CIPHERTEXT)),
                Arguments.of("notificationPayload",
                        new NotificationPayload(populatedContext())),
                Arguments.of("accountNotificationPayload", new AccountNotificationPayload(
                        "usr-1", populatedContext(), "482915")),
                Arguments.of("channelPayload",
                        new ChannelPayload(populatedRecipient(), populatedContext())),
                Arguments.of("accountEmailPayload", new AccountEmailPayload(
                        populatedRecipient(), populatedContext(), "482915")),
                Arguments.of("webPushSubscription", populatedSubscription()),
                Arguments.of("pushRecipient", populatedPushRecipient()),
                Arguments.of("pushPayload", new PushPayload(populatedPushRecipient(),
                        populatedSubscription(), populatedContext(),
                        "https://app.tasklean.com/settings/notifications?group=grp-1")));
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
                .dueDate(LocalDate.of(2026, 12, 14))
                .dueTime(LocalTime.of(20, 0))
                .dueZone("Europe/Ljubljana")
                .recurrenceType(RecurrenceType.WEEKLY)
                .targetMemberUid("gm-2").targetName("Bob")
                .stakeMemberUids(Set.of("gm-1", "gm-2"))
                .changedFields(List.of("dueDate"))
                .taskCount(3)
                .deviceName("Chrome on Windows").ipAddress("203.0.113.7")
                .build();
    }

    private static NotificationRecipient populatedRecipient() {
        return new NotificationRecipient("usr-1", "gm-1", "member@tasklean.app", AppLocale.SL,
                "Europe/Ljubljana");
    }

    private static PushRecipient populatedPushRecipient() {
        return new PushRecipient("usr-1", "gm-1", AppLocale.SL, "Europe/Ljubljana");
    }

    private static WebPushSubscription populatedSubscription() {
        return new WebPushSubscription("sub-1", "https://fcm.googleapis.com/fcm/send/abc123",
                "BLc4xRzKlKORKWlbdgFaBrrPK3ydWAHo4M0gs0i1oEKgPpWC5cW8OCzVrOQRv-1npXRWk8udnW3oYhIO4"
                        + "yjzMoE", "4vQK-SvRAN5eYd3H9F-Xpw");
    }
}
