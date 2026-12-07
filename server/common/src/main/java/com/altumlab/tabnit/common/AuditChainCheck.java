package com.altumlab.tabnit.common;

/**
 * 감사 기록의 해시 체인을 검증한 결과 (D5 7절, D2 AD-445).
 *
 * <p>일련번호 순으로 처음부터 보다가 처음 어긋난 줄에서 멈춘다. 그 뒤의 줄은 보지 않는다.
 *
 * @param intact 모든 줄이 이어져 있는가
 * @param checkedCount 이어져 있다고 확인한 줄의 수. 어긋났으면 어긋난 줄의 앞까지다
 * @param lastId 확인한 마지막 줄의 일련번호. 한 줄도 없으면 null
 * @param lastHash 확인한 마지막 줄의 해시. 한 줄도 없으면 null. 밖에 적어 두면 뒤에 끝의 줄이 지워졌는지 견줄 수 있다
 * @param brokenId 처음 어긋난 줄의 일련번호. 어긋난 곳이 없으면 null
 * @param brokenReason 어긋난 까닭. 어긋난 곳이 없으면 null
 * @param signedCount 확인한 줄 가운데 설치의 열쇠로 서명한 줄의 수 (D2 AD-575). 서명한 줄은 처음 서명한 줄부터 끝까지 이어진다
 * @param lastSigned 확인한 마지막 줄이 열쇠로 서명한 줄인가. 한 줄도 없으면 false
 * @param firstSignedId 확인한 줄 가운데 서명한 첫 줄의 일련번호. 없으면 null. 밖에 적어 두면, 뒤에 누가 줄을 모두 서명하지
 *        않은 줄로 바꿔 다시 이었는지 견줄 수 있다 (그 뒤에 이어진 서명한 줄은 이 번호보다 뒤에서 시작한다)
 */
public record AuditChainCheck(boolean intact, long checkedCount, Long lastId, String lastHash, Long brokenId,
        AuditChainBreak brokenReason, long signedCount, boolean lastSigned, Long firstSignedId) {
}
