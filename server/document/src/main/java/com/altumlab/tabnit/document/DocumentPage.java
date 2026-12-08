package com.altumlab.tabnit.document;

import java.util.List;

/**
 * 문서의 목록의 한 쪽. 순서는 문서 번호의 글자 코드 순이고 같으면 식별자다.
 *
 * @param total 거른 뒤의 전체 수
 */
public record DocumentPage(int total, List<DocumentView> documents) {

    public DocumentPage {
        documents = List.copyOf(documents);
    }
}
