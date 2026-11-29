/**
 * 밖의 시스템에 붙는 코드 (카드 C-23, D2 AD-485, AD-489). 소스 (데이터베이스, REST API)의 등록과 연결 테스트를 맡는다.
 *
 * <p>엔진 (pack, core, link, rules)에 기대지 않고, 엔진도 이 모듈을 모른다. 기대도 되는 모듈은 common 뿐이다.
 * 밖의 네트워크를 부르는 코드는 이 모듈에만 둔다. 비밀 값 (비밀번호, 접속 키)은 저장하지 않는다: 설치 설정에 둔 값을
 * 부르는 쪽이 준 {@link com.altumlab.tabnit.connect.SecretLookup} 으로 이름으로 찾는다.
 */
package com.altumlab.tabnit.connect;
