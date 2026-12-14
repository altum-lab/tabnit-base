package com.altumlab.tabnit.assist;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** 모델의 글을 읽은 자료와 대조하는 규칙 (D2 AD-624, 카드 N-04). 업무 영역의 말은 지어낸 것이다. */
class GroundingTest {

    private static final List<String> MATERIAL = List.of("{\"id\":\"pk|조치|A-17\",\"ruleNo\":\"0003\",\"dueDate\":\"2026-03-08\",\"priority\":1,"
            + "\"dueInDays\":10,\"total\":1234,\"ratio\":0.5,\"actionText\":\"지침의 점검 일정을 다시 잡는다\",\"target\":\"방문 건강 관리 운영 기준\"}",
            "이 조치는 왜 생겼나요?", "pk", "kim-officer");

    @Test
    void 자료에_있는_값만_쓴_글은_걸리지_않는다() {
        assertThat(Grounding.unverified("조치 pk|조치|A-17 은 규칙 0003 이 만들었습니다. 기한은 2026년 3월 8일 (2026-03-08)이고 변동이 난 날에서"
                + " 10일 뒤입니다. 우선순위는 1 입니다. 할 일은 \"지침의 점검 일정을 다시 잡는다\" 입니다. 담당자는 kim-officer 입니다.", MATERIAL))
            .isEmpty();
        // 줄 머리의 차례 번호는 값이 아니다. 쉼표가 든 수와 끝이 0 인 소수는 같은 수로 본다.
        assertThat(Grounding.unverified("1. 전체는 1,234 건입니다.\n2) 비율은 0.50 입니다.\n 3. 대상은 '방문 건강 관리  운영 기준' 입니다.", MATERIAL))
            .isEmpty();
        // 값이 없는 글.
        assertThat(Grounding.unverified("자료에서 찾지 못했습니다. 조치 화면에서 확인하세요.", MATERIAL)).isEmpty();
        assertThat(Grounding.unverified("", List.of())).isEmpty();
    }

    @Test
    void 자료에_없는_식별자와_수와_날짜와_따옴표의_글은_걸린다() {
        assertThat(Grounding.unverified("조치 A-18 은 규칙 0004 가 만들었습니다.", MATERIAL)).containsExactly("A-18", "0004");
        assertThat(Grounding.unverified("기한은 2026-03-09 이고 14일 뒤입니다.", MATERIAL)).containsExactly("2026-03-09", "14");
        assertThat(Grounding.unverified("2026년 4월 1일까지 3건을 처리합니다.", MATERIAL)).containsExactly("2026-04-01", "3");
        assertThat(Grounding.unverified("할 일은 \"지침을 고쳐 쓴다\" 입니다.", MATERIAL)).containsExactly("지침을 고쳐 쓴다");
        assertThat(Grounding.unverified("담당자는 lee-officer 입니다. 같은 값은 한 번만: lee-officer.", MATERIAL)).containsExactly("lee-officer");
        // 자료의 수의 한 토막은 그 수가 아니다 (1234 가 있다고 123 이 있는 것이 아니다).
        assertThat(Grounding.unverified("전체는 123 건입니다.", MATERIAL)).containsExactly("123");
        // 자료의 번호 0003 은 수 3 이 아니다.
        assertThat(Grounding.unverified("조치는 3건입니다.", List.of("{\"ruleNo\":\"0003\"}"))).containsExactly("3");
        // 자료의 날짜의 숫자는 수가 아니다 (2026-03-08 이 있다고 8 이 있는 것이 아니다).
        assertThat(Grounding.unverified("8건입니다.", MATERIAL)).containsExactly("8");
    }

    @Test
    void 숫자나_이음표가_없는_영어_낱말은_보지_않는다() {
        assertThat(Grounding.unverified("Pack 의 AI 도우미가 CSV 로 답합니다.", MATERIAL)).isEmpty();
        // 문장의 끝의 마침표는 식별자의 것이 아니다.
        assertThat(Grounding.unverified("규칙은 0003. 조치는 pk|조치|A-17.", MATERIAL)).isEmpty();
    }
}
