package com.altumlab.tabnit.connect;

/**
 * 설치 설정에 둔 비밀 값 하나와 그것을 보낼 수 있는 곳 (D2 AD-489).
 *
 * <p>비밀 값은 붙는 곳에 묶인다: 소스가 붙는 곳 (종류, 방식, 호스트, 포트)이 여기 적힌 것과 다르면 값을 보내지 않는다.
 * 소스의 주소는 화면에서 정하고 비밀 값은 서버를 운영하는 사람이 정한다: 묶지 않으면 주소를 정하는 사람이 값을 다른
 * 곳으로, 또는 같은 호스트에 평문으로 보내게 할 수 있다.
 *
 * @param value 비밀 값. 결과, 문구, 기록에 담지 않는다
 * @param target 그 값을 보낼 수 있는 곳. 데이터베이스는 {@code postgresql://호스트:포트}, REST API 는
 *        {@code https://호스트} 나 {@code http://호스트:포트} 의 꼴이다. 설치 설정에 적지 않았으면 null 이고, 그러면
 *        어디에도 보내지 않는다
 */
public record SourceSecret(String value, String target) {

    /** 값을 글자로 옮기지 않는다: 기록이나 오류의 문구에 실리지 않게 한다. */
    @Override
    public String toString() {
        return "SourceSecret[target=" + this.target + "]";
    }
}
