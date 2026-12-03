// 마지막에 본 Pack 을 이 브라우저에 적어 둔다 (카드 D-32). 대시보드가 주소에 Pack 없이 열릴 때 쓴다.
//
// 서버에 두지 않는다: 편의일 뿐이고, 같은 사람이 다른 PC 에서 열면 다시 고른다. 사람마다 따로 적는다 (같은 PC 를
// 여럿이 쓸 수 있다). 적어 둔 값은 믿지 않는다: 쓰는 쪽이 서버가 준 Pack 의 목록에 있는지 본 뒤에 쓴다.
// 브라우저가 적는 것을 막아 두었으면 (개인 정보 보호 설정) 기억하지 않을 뿐 화면은 그대로 돈다.

const key = (loginId: string) => `tabnit:last-pack:${loginId}`;

export function rememberPack(loginId: string, packId: string) {
  try {
    window.localStorage.setItem(key(loginId), packId);
  } catch {
    // 적지 못하면 기억하지 않는다.
  }
}

export function forgetPack(loginId: string) {
  try {
    window.localStorage.removeItem(key(loginId));
  } catch {
    // 지우지 못하면 그대로 둔다.
  }
}

export function recallPack(loginId: string): string | null {
  try {
    return window.localStorage.getItem(key(loginId));
  } catch {
    return null;
  }
}
