package com.zcrag.document;

import java.time.LocalDateTime;

public record DocumentMeta(
        String docId,
        String filename,
        String description,
        String sha256,
        int chunkCount,
        LocalDateTime createdAt
) {
}
