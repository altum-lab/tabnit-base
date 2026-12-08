package com.altumlab.tabnit.document;

import java.util.List;

/**
 * 원문에서 글자를 뽑은 결과 (기능 6-3).
 *
 * @param outcome 뽑았는가
 * @param reason 뽑지 못한 까닭의 코드. 뽑았으면 null
 * @param fragments 조각들. 원문에 나온 차례다
 */
public record TextExtraction(Outcome outcome, String reason, List<DocumentFragment> fragments) {

    /**
     * DONE 뽑았다. EMPTY 읽었는데 글자가 없다 (그림만 든 원문일 수 있다). UNSUPPORTED 글자를 뽑지 않는 종류의 파일이다.
     * FAILED 읽지 못했다.
     */
    public enum Outcome {
        DONE, EMPTY, UNSUPPORTED, FAILED
    }

    public TextExtraction {
        fragments = List.copyOf(fragments);
    }

    static TextExtraction of(List<DocumentFragment> fragments) {
        return fragments.isEmpty() ? new TextExtraction(Outcome.EMPTY, null, List.of()) : new TextExtraction(Outcome.DONE, null, fragments);
    }

    static TextExtraction failed(Outcome outcome, String reason) {
        return new TextExtraction(outcome, reason, List.of());
    }
}
