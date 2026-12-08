package com.altumlab.tabnit.document;

import java.util.List;

/**
 * 문서 통합의 선언 (documents.ttl)을 읽지 못했다. 어느 항목이 왜 틀렸는지를 모두 담는다.
 */
public class BindingInvalidException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** 문제 하나: 어느 항목이 왜 틀렸고 어떻게 하면 되는지. */
    public record Problem(String item, String message) {
    }

    private final transient List<Problem> problems;

    public BindingInvalidException(List<Problem> problems) {
        super("문서 통합의 선언에 문제가 " + problems.size() + "건 있습니다.");
        this.problems = List.copyOf(problems);
    }

    public List<Problem> problems() {
        return problems;
    }
}
