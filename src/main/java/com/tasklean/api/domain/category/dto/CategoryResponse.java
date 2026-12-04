package com.tasklean.api.domain.category.dto;

import com.tasklean.api.domain.category.Category;
import lombok.*;

import java.time.LocalDateTime;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CategoryResponse {

    private String uid;
    private String name;
    private String color;
    private String icon;
    private String groupUid;
    private Boolean isActive;
    private LocalDateTime dateCreated;
    private LocalDateTime dateUpdated;

    public static CategoryResponse from(Category category) {
        return CategoryResponse.builder()
                .uid(category.getUid())
                .name(category.getName())
                .color(category.getColor())
                .icon(category.getIcon())
                .groupUid(category.getGroup().getUid())
                .isActive(category.getIsActive())
                .dateCreated(category.getDateCreated())
                .dateUpdated(category.getDateUpdated())
                .build();
    }
}
