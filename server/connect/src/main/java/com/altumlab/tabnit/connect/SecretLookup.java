package com.altumlab.tabnit.connect;

import java.util.Optional;

/**
 * 설치 설정에 둔 비밀 값을 이름으로 찾는다 (D2 AD-488). 어디서 읽는지는 부르는 쪽 (api)이 정한다.
 * 이 모듈은 찾은 값을 저장하지 않고, 결과와 문구에 담지 않는다.
 */
@FunctionalInterface
public interface SecretLookup {

    /** 그 이름의 비밀 값과 그것을 보낼 수 있는 곳. 설치 설정에 값이 없으면 비어 있다. */
    Optional<SourceSecret> find(String secretName);
}
