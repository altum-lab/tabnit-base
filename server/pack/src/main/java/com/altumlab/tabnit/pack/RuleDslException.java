package com.altumlab.tabnit.pack;

import java.util.List;

/** 규칙의 한국어 DSL 을 읽지 못했을 때 (카드 B-39). 문제 전부를 담는다. */
public class RuleDslException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** @param line 몇째 줄인가 (1 부터). 줄을 가리킬 수 없는 문제 (있어야 하는 절이 없다)는 0 */
    public record Problem(int line, String message) {
    }

    private final transient List<Problem> problems;

    public RuleDslException(List<Problem> problems) {
        super("규칙의 글을 읽지 못했습니다. 문제 " + problems.size() + "건.");
        this.problems = List.copyOf(problems);
    }

    public List<Problem> problems() {
        return problems;
    }
}
