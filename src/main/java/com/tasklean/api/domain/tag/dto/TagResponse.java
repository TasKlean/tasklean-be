package com.tasklean.api.domain.tag.dto;

import com.tasklean.api.domain.tag.Tag;
import lombok.*;

import java.time.LocalDateTime;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TagResponse {

    private String uid;
    private String name;
    private String color;
    private String groupUid;
    private Boolean isActive;
    private LocalDateTime dateCreated;
    private LocalDateTime dateUpdated;

    public static TagResponse from(Tag tag) {
        return TagResponse.builder()
                .uid(tag.getUid())
                .name(tag.getName())
                .color(tag.getColor())
                .groupUid(tag.getGroup().getUid())
                .isActive(tag.getIsActive())
                .dateCreated(tag.getDateCreated())
                .dateUpdated(tag.getDateUpdated())
                .build();
    }
}
