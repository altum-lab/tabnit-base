package com.altumlab.tabnit.pack;

import java.time.Instant;

/**
 * Pack 의 적재 요청 하나 (D5 4절 "적재 요청의 테이블", D2 AD-498). 승인을 요구하는 설치에서 올린 사람이 남기고, 다른 사람이
 * 승인하면 그때 적재된다.
 *
 * @param seq 그 Pack 의 요청의 차례. 1 부터
 * @param packVersion 요청한 Pack 의 버전
 * @param previousVersion 요청한 때 적재되어 있던 버전. 처음 적재하는 것이면 null
 * @param changeCount 요청한 때 본, 승인하면 바뀔 것의 줄 수
 * @param requestedBy 올린 사람
 * @param decidedAt 판정한 때. 기다리는 요청이면 null
 * @param decidedBy 판정한 사람. 기다리는 요청이면 null
 * @param loadSeq 승인해 생긴 적재의 차례. 반려했거나, 승인했는데 바뀐 것이 없었으면 null
 * @param rollbackToSeq 되돌리기의 요청이면 어느 적재로 되돌리려는가 (D2 AD-540). 폴더의 적재의 요청이면 null
 */
public record PackLoadRequest(String packId, int seq, Status status, String packVersion, String previousVersion,
        int changeCount, Instant requestedAt, String requestedBy, Instant decidedAt, String decidedBy, Integer loadSeq,
        Integer rollbackToSeq) {

    /** 요청의 상태. */
    public enum Status {
        PENDING, APPROVED, REJECTED
    }
}
