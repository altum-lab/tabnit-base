// 가린 값의 자리 (카드 B-46, D7 2절 "속성의 가림", D2 AD-577).
//
// 서버가 값을 가려서 주면 (masked: true, 값은 null) 값 대신 이 글을 보인다. 화면은 가릴지를 정하지 않는다: 서버가 준
// 표시를 그대로 보일 뿐이다. "값이 없다"와 "가렸다"가 구별되게 한다.
export const MASKED_TEXT = "가림 (가린 값 보기 권한이 없습니다)";

export function Masked() {
  return (
    <em data-testid="masked-value" title="이 속성은 Pack 이 가릴 속성으로 적었습니다. 가린 값 보기 권한이 있는 사람만 값을 봅니다.">
      {MASKED_TEXT}
    </em>
  );
}
