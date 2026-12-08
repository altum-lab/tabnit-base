package com.altumlab.tabnit.document;

import java.time.Instant;

/**
 * 문서 (D3 8-1절, D5 6-2절). 식별자는 {@code Pack|문서 유형|문서 번호} 다.
 */
public record Document(String id, String packId, String documentType, String documentNo, String title, Instant createdAt,
        String createdBy) {
}
