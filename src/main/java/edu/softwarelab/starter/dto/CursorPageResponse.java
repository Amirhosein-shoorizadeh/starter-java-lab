package edu.softwarelab.starter.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

public record CursorPageResponse<T>(
        List<T> items,
        @JsonProperty("next_cursor") String nextCursor
) {
}
