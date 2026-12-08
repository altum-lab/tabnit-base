package com.altumlab.tabnit.document;

import java.time.Instant;
import java.time.LocalDate;

/**
 * 문서의 개정 (D3 8-1절, D5 6-2절).
 *
 * @param validFrom 유효 시작일 (포함). 종료일은 다음 확정된 개정의 유효 시작일이다
 * @param storeKind 원문을 보관한 곳의 종류
 * @param storageKey 그 안의 열쇠
 * @param sha256 원문의 지문. 소문자 16진 64자
 * @param fileName 올린 때의 파일의 이름 (보이기만 한다)
 * @param inputSourceId 확정하며 넘긴 판의 입력 자료. 확정 전에는 null
 * @param editionNo 그 판의 번호. 확정 전에는 null
 * @param extraction 원문에서 글자를 뽑은 결과
 * @param extractionReason 뽑지 못한 까닭의 코드. 뽑았으면 null
 * @param title 이 개정을 올릴 때 적은 제목. 확정하면 이 제목이 엔진에 들어간다
 */
public record DocumentRevision(String documentId, String revisionNo, LocalDate validFrom, Status status, String storeKind,
        String storageKey, String sha256, long sizeBytes, String mediaType, String fileName, Instant registeredAt, String registeredBy,
        Instant confirmedAt, String confirmedBy, String inputSourceId, Integer editionNo, TextExtraction.Outcome extraction,
        String extractionReason, String title) {

    /** 개정의 상태: 초안 (올렸다), 확정 (판으로 넘겼다), 거둠 (초안을 버렸다). */
    public enum Status {
        DRAFT, CONFIRMED, WITHDRAWN
    }
}
