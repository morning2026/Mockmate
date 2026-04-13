package com.interview.model;

import lombok.AllArgsConstructor;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@AllArgsConstructor
public class MemoryMeta {
    private String id;
    private String sessionId;
    private String type;
    private String summary;
    private LocalDateTime createdAt;
}
