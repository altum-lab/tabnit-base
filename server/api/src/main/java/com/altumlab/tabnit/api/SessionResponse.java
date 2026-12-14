package com.altumlab.tabnit.api;

/**
 * 로그인한 사람. 규격의 Session.
 *
 * @param roles 가진 역할의 이름. 역할을 선언한 차례다 (D2 AD-486)
 * @param permissions 가진 역할들의 권한의 합. 권한을 선언한 차례다. 화면이 메뉴와 단추를 이것으로 가린다
 * @param timeZone 설치 설정의 시간대. 화면이 시각을 이 시간대로 바꿔 보여 준다 (D2 AD-348)
 * @param documentsEnabled 문서 통합이 켜져 있는가 (D2 AD-592). 화면이 메뉴 "문서"를 가리는 데 쓴다
 * @param documentModelEnabled 문서 통합의 모델 자리가 켜져 있는가 (D2 AD-608). 화면이 모델을 부르는 단추를 가리는 데 쓴다
 * @param assistantEnabled AI 도우미가 켜져 있는가 (D2 AD-618, AD-623). 화면이 위 띠의 단추를 가리는 데 쓴다
 * @param mustChangePassword 비밀번호를 바꿔야 하는가. 참이면 바꾸기 전에는 다른 일을 하지 못한다 (D2 AD-459)
 */
record SessionResponse(String loginId, java.util.List<String> roles, java.util.List<String> permissions, String timeZone,
		boolean mustChangePassword, boolean documentsEnabled, boolean documentModelEnabled, boolean assistantEnabled) {
}
