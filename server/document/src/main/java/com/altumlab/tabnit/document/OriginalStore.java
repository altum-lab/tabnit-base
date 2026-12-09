package com.altumlab.tabnit.document;

import java.util.Optional;

/**
 * 원문 보관 (D2 AD-594, 기능 6-1). 문서의 원문 파일을 두는 곳이다: 구현은 서버 볼륨과 S3 규격 저장소다. 그 밖의 모든
 * 것 (문서, 개정, 조각, 연결)은 데이터베이스에 둔다.
 *
 * <p>열쇠는 제품이 짓는다 (올린 파일의 이름을 쓰지 않는다): 소문자와 숫자, 빗금으로 된 글자다.
 */
public interface OriginalStore {

    /** 보관하는 곳의 종류. 개정의 줄에 적힌다 (VOLUME, S3). */
    String kind();

    /**
     * 원문을 둔다. 그 열쇠에 이미 있으면 덮어쓰지 않고 실패한다.
     *
     * @throws OriginalStoreException 두지 못했을 때
     */
    void put(String key, byte[] content);

    /** 그 열쇠의 원문. 없으면 비어 있다. */
    Optional<byte[]> get(String key);

    /**
     * 그 열쇠의 원문 파일이 있는가. 내용을 읽지 않는다 (지문은 보지 않는다): 있는지만 본다.
     *
     * @throws OriginalStoreException 보관하는 곳을 읽지 못했을 때
     */
    boolean exists(String key);

    /** 그 열쇠의 원문을 치운다 (등록이 실패했을 때의 정리). 없으면 아무 일도 없다. */
    void remove(String key);
}
