package com.altumlab.tabnit.document;

import java.util.List;

/**
 * 문서 하나를 기준 날짜로 본 것.
 *
 * @param effective 기준 날짜에 유효한 개정: 유효 시작일이 기준 날짜와 같거나 앞인 확정된 개정 가운데 가장 뒤의 것. 없으면 null
 * @param revisions 그 문서의 모든 개정. 유효 시작일의 차례이고 같으면 개정 번호의 글자 코드 순이다
 */
public record DocumentView(Document document, DocumentRevision effective, List<DocumentRevision> revisions) {

    public DocumentView {
        revisions = List.copyOf(revisions);
    }
}
