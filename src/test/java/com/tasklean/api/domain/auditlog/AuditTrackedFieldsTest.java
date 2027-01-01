package com.tasklean.api.domain.auditlog;

import com.tasklean.api.domain.category.dto.CategoryCreateRequest;
import com.tasklean.api.domain.category.dto.CategoryUpdateRequest;
import com.tasklean.api.domain.group.dto.GroupRequest;
import com.tasklean.api.domain.tag.dto.TagCreateRequest;
import com.tasklean.api.domain.tag.dto.TagUpdateRequest;
import com.tasklean.api.domain.task.dto.AssignTaskRequest;
import com.tasklean.api.domain.task.dto.TaskCreateRequest;
import com.tasklean.api.domain.task.dto.TaskUpdateRequest;
import com.tasklean.api.domain.taskcompletion.dto.CompleteTaskRequest;
import com.tasklean.api.domain.taskcompletion.dto.SkipTaskRequest;
import com.tasklean.api.domain.user.dto.UserRequest;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The register of what the audit trail keeps, and the guard against a request field nobody
 * classified. Every field of an update's DTO belongs in exactly one of three buckets, and adding
 * one fails here until somebody puts it in a bucket - a new field wired into an update without a
 * tracking call audits as nothing at all, which no behavioural test sees.
 *
 * <p>The buckets carry a privacy decision, so this file is the one place to read for "which values
 * does the trail persist": <b>values shown</b> keeps the field's before and after, which live
 * forever in an append-only table and are visible to every reader of the entry; <b>names only</b>
 * records that the field moved and nothing more; <b>untracked</b> means the update ignores it.
 * The service tests prove the reported names and values match these lists. Two tracked fields are
 * absent because they have no DTO: the group and platform {@code role} changes take an enum, and
 * {@code inviteCode} is rotated by an endpoint with no body.
 */
class AuditTrackedFieldsTest {

    @Test
    void taskUpdateRequest_everyField_isClassified() {
        assertEveryFieldClassified(TaskUpdateRequest.class,
                // Fixed tokens, a flag, a number and a date - nothing a person wrote.
                Set.of("priority", "recurrenceType", "dueDate", "dueTime",
                        "requiresPhotoProof", "estimatedTimeMinutes"),
                // Free text, two associations whose values are a membership uid and a category id
                // - neither says anything on its own - the tags, which are text as well, and the
                // photo, a pointer that says nothing about what it points at.
                Set.of("name", "description", "assignedToUid", "defaultAssigneeUid", "categoryUid",
                        "tagNames", "photoUid"),
                Set.of());
    }

    @Test
    void taskCreateRequest_everyField_isClassified() {
        // Everything editable is inherited from the update request above; a create adds only the
        // household, which no edit can change and so no entry ever reports. The photo is set here
        // too, but a creation entry names no fields at all - only an update does.
        assertEveryFieldClassified(TaskCreateRequest.class, Set.of(), Set.of(),
                Set.of("groupUid", "photoUid"));
    }

    @Test
    void assignTaskRequest_everyField_isClassified() {
        // Recorded, value withheld - a membership uid says nothing on its own. The entry names it
        // "assignedToUid", as an edit of the task does: one field must not read as two in the trail
        // just because two endpoints can move it.
        assertEveryFieldClassified(AssignTaskRequest.class,
                Set.of(),
                Set.of("memberUid"),
                Set.of());
    }

    @Test
    void completeTaskRequest_everyField_isClassified() {
        // A round is an event, not an edit: the action says what became of it, so everything sent
        // here is untracked - the note is a person's text and the minutes are read from the share.
        assertEveryFieldClassified(CompleteTaskRequest.class, Set.of(), Set.of(),
                Set.of("note", "minutes", "photoUid"));
    }

    @Test
    void skipTaskRequest_everyField_isClassified() {
        assertEveryFieldClassified(SkipTaskRequest.class, Set.of(), Set.of(), Set.of("note"));
    }

    @Test
    void groupRequest_everyField_isClassified() {
        assertEveryFieldClassified(GroupRequest.class,
                Set.of("timeZone", "keepTaskTimes"),
                Set.of("name", "description", "photoUid"),
                Set.of());
    }

    @Test
    void userRequest_everyField_isClassified() {
        assertEveryFieldClassified(UserRequest.class,
                Set.of(),
                // A person's own names, on a trail their household can read. The photo uid is a
                // reference, not content, but names-only keeps it consistent with the group's.
                Set.of("name", "middleName", "lastName", "photoUid"),
                Set.of());
    }

    @Test
    void categoryUpdateRequest_everyField_isClassified() {
        assertEveryFieldClassified(CategoryUpdateRequest.class,
                Set.of("color", "icon"),
                Set.of("name"),
                Set.of());
    }

    @Test
    void categoryCreateRequest_everyField_isClassified() {
        // A create adds only the household, which no edit can change and so no entry reports.
        assertEveryFieldClassified(CategoryCreateRequest.class, Set.of(), Set.of(), Set.of("groupUid"));
    }

    @Test
    void tagUpdateRequest_everyField_isClassified() {
        assertEveryFieldClassified(TagUpdateRequest.class,
                Set.of("color"),
                Set.of("name"),
                Set.of());
    }

    @Test
    void tagCreateRequest_everyField_isClassified() {
        assertEveryFieldClassified(TagCreateRequest.class, Set.of(), Set.of(), Set.of("groupUid"));
    }

    private static void assertEveryFieldClassified(Class<?> request, Set<String> valuesShown,
                                                   Set<String> namesOnly, Set<String> untracked) {
        assertThat(Stream.of(valuesShown, namesOnly, untracked).flatMap(Set::stream).toList())
                .as("a %s field must sit in exactly one bucket", request.getSimpleName())
                .doesNotHaveDuplicates();

        assertThat(declaredFields(request))
                .as("every %s field must be classified: values shown, names only, or untracked",
                        request.getSimpleName())
                .containsExactlyInAnyOrderElementsOf(
                        Stream.of(valuesShown, namesOnly, untracked).flatMap(Set::stream).collect(Collectors.toSet()));
    }

    private static Set<String> declaredFields(Class<?> request) {
        return Arrays.stream(request.getDeclaredFields())
                .filter(field -> !field.isSynthetic() && !Modifier.isStatic(field.getModifiers()))
                .map(Field::getName)
                .collect(Collectors.toSet());
    }
}
