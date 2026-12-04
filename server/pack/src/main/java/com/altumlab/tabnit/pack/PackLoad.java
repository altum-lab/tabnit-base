package com.altumlab.tabnit.pack;

import java.time.Instant;

/**
 * Pack 의 적재 하나 (D2 AD-458). 저장된 정의가 바뀐 적재만 남는다: 처음 적재한 것과 고친 것으로 바꾼 것이다.
 *
 * @param seq 그 Pack 의 적재의 차례. 1 부터
 * @param outcome 처음 적재했는가 ({@code LOADED}), 고친 것으로 바꿨는가 ({@code UPDATED})
 * @param packVersion 적재한 Pack 의 버전
 * @param previousVersion 그 전에 적재되어 있던 버전. 처음 적재한 것이면 null
 * @param loadedAt 적재한 때
 * @param loadedBy 누가 적재했는가. 사용자의 아이디. 모르면 (명령으로 한 적재) null
 * @param changeCount 바뀐 것의 줄 수. 처음 적재한 것과 버전만 올린 것은 0 이다
 * @param approvedBy 누가 승인했는가 (D2 AD-498). 승인을 거치지 않은 적재면 null
 * @param rolledBackToSeq 되돌리기 ({@code ROLLED_BACK})이면 어느 적재로 되돌렸는가 (D2 AD-540). 아니면 null
 * @param archived 이 적재의 정의 파일을 보관했는가. 보관한 적재로만 되돌릴 수 있다
 */
public record PackLoad(String packId, int seq, PackLoadResult.Outcome outcome, String packVersion, String previousVersion,
        int formatVersion, Instant loadedAt, String loadedBy, int changeCount, String approvedBy, Integer rolledBackToSeq,
        boolean archived) {
}
