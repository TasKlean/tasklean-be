package com.tasklean.api.domain.auditlog.dto;

import lombok.*;

/**
 * What an audit entry is about: the entity's type, the identifier the API addresses it by, and its
 * name where the entry's own message already carries it.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AuditEntityResponse {

    private String type;
    private String ref;
    private String name;
}
