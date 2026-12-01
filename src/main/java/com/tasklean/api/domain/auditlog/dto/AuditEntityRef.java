package com.tasklean.api.domain.auditlog.dto;

/**
 * What an audit entry may publish about its target: the identifier the API addresses it by, and
 * its name where the entry's own message already carries it - {@code null} otherwise.
 */
public record AuditEntityRef(String ref, String name) {
}
