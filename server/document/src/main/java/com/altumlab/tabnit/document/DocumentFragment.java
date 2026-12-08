package com.altumlab.tabnit.document;

/**
 * 개정의 조각 (기능 6-3, D5 6-2절). 원문에서 뽑은 글자의 한 덩이다.
 *
 * @param seq 그 개정 안의 차례. 1 부터이고 원문에 나온 차례다
 * @param kind 조각의 종류
 * @param pageNo 쪽. 쪽이 없는 원문이면 null
 * @param locator 그 쪽 (또는 문서) 안의 자리의 글
 * @param text 그 조각의 글자
 */
public record DocumentFragment(int seq, Kind kind, Integer pageNo, String locator, String text) {

    /** 조각의 종류: 글, 표의 줄. */
    public enum Kind {
        TEXT, TABLE_ROW
    }
}
