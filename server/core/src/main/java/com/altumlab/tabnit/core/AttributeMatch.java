package com.altumlab.tabnit.core;

import java.util.Objects;

/**
 * 개체 찾기에서 속성 하나로 거르는 조건 (D2 AD-506, AD-514): 기준 날짜에 그 속성의 값이 이 값과 같은 개체만 남긴다.
 *
 * <p>값은 전체가 같아야 한다. 영어 글자 (A ~ Z)의 대소문자만 가리지 않는다 (검색어와 같은 규칙이다). 그 밖의 글자는
 * 적힌 그대로 견준다. 속성의 이름은 글자 그대로 같아야 한다. 이 모듈은 Pack 의 정의를 모른다: 그 Pack 에 그런 속성이
 * 있는지는 부르는 쪽이 확인한다.
 *
 * @param attributeName 속성의 이름. 저장된 이름 그대로다
 * @param value 견줄 값. 비어 있을 수 없다
 */
public record AttributeMatch(String attributeName, String value) {

    public AttributeMatch {
        Objects.requireNonNull(attributeName, "속성의 이름은 반드시 있어야 합니다");
        Objects.requireNonNull(value, "속성의 값은 반드시 있어야 합니다");
        Identifiers.requireNotBlank(attributeName, "속성의 이름");
        Identifiers.requireNotBlank(value, "속성의 값");
    }
}
