package com.altumlab.tabnit.document;

import java.util.List;

/**
 * Pack 의 문서 통합의 선언 하나 (D6 9-1절 {@code documents.ttl}, D2 AD-599). 문서의 유형 하나에 하나다.
 *
 * <p>이름은 모두 그 Pack 의 정의의 이름이다 (주소의 앞머리를 뗀 것). 이 모듈은 그 이름이 Pack 에 있는지를 모른다: 부르는 쪽
 * (api)이 적재된 정의와 맞춰 본다.
 *
 * @param documentType 문서가 될 개체 유형
 * @param inputSource 확정된 연결을 넘길 입력 자료
 * @param titleProperty 문서의 제목을 넣을 속성
 * @param revisionProperty 개정 번호를 넣을 속성. 없으면 null
 * @param targets 가리킬 개체의 유형마다 하나. 개체 유형의 이름의 글자 코드 순이다
 */
public record DocumentBinding(String documentType, String inputSource, String titleProperty, String revisionProperty,
        List<Target> targets) {

    /** 식별자로 개체의 키를 쓴다는 표시. 속성의 이름과 겹치지 않는 글자다. */
    public static final String ENTITY_KEY = "#key";

    public DocumentBinding {
        targets = List.copyOf(targets);
    }

    /**
     * 가리킬 개체의 유형 하나.
     *
     * @param entityType 가리킬 개체의 유형
     * @param relationType "문서가 개체를 가리킨다"는 관계 유형
     * @param identifiers 식별자로 쓸 것: {@link DocumentBinding#ENTITY_KEY} (개체의 키)나 속성의 이름. 글자 코드 순
     * @param names 이름으로 쓸 속성. 글자 코드 순. 없으면 비어 있다
     */
    public record Target(String entityType, String relationType, List<String> identifiers, List<String> names) {

        public Target {
            identifiers = List.copyOf(identifiers);
            names = List.copyOf(names);
        }
    }
}
