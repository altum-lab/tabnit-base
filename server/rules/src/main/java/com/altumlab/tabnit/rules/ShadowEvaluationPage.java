package com.altumlab.tabnit.rules;

import java.util.List;

/** 섀도 평가의 한 쪽과, 나누기 전의 전체 수. 둘은 한 시점의 것이다. */
public record ShadowEvaluationPage(List<ShadowEvaluation> evaluations, int total) {

    public ShadowEvaluationPage {
        evaluations = List.copyOf(evaluations);
    }
}
