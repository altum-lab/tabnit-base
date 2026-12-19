package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * AI 도우미가 모델에게 주는 지침의 글 (카드 N-15). 모델이 지침을 듣는지는 여기서 볼 수 없다 (실제 모델로 돌려 본다:
 * {@code bash verify/assist-trial.sh}). 여기서는 실제 모델에서 본 설명의 꼴의 문제마다 지침에 그 줄이 있는지, 그리고 지침이 화면과
 * 묻는 사람에 따라 달라지는 곳이 그대로인지를 본다. 모든 이름과 값은 지어낸 것이다.
 */
class AssistantInstructionsTest {

    private static String instructions(String packId, String asOf, String focusId) {
        return AssistantController.instructions(new AssistantController.Question("화면-하나", packId, asOf, focusId, List.of(), "물음", null),
                "묻는-사람", "화면 하나의 설명");
    }

    @Test
    void 설명의_꼴을_이르는_줄이_있다() {
        String text = instructions("pack-하나", "2026-01-01", "K-1");
        // 화면은 글자 그대로 보인다: 꾸미는 기호를 쓰지 않게 한다.
        assertThat(text).contains("마크다운").contains("별표");
        // 자료의 항목의 영어 이름을 답에 적지 않게 한다.
        assertThat(text).contains("항목의 영어 이름");
        // 자료에 수로 적혀 있지 않은 것을 세지 않게 한다 (몇 번, 몇 건).
        assertThat(text).contains("몇 번").contains("세지 않습니다");
        // 따옴표 안에는 자료의 글자 그대로만: 풀어 적거나 줄여 적은 것에 따옴표를 치지 않게 한다.
        assertThat(text).contains("풀어 말할 때는 따옴표를 쓰지 않습니다").contains("줄여 적지 않습니다");
        // 이어서 물을 것: 한 줄에 하나, 읽어서 답할 수 있는 물음만 (바꾸는 일을 권하지 않는다).
        assertThat(text).contains("한 줄에 하나씩").contains(AssistantController.FOLLOW_UP_MARK + " ").contains("바꾸는 일은 권하지 않습니다");
    }

    @Test
    void 화면과_묻는_사람과_열어_둔_것에_따라_달라지는_곳은_그대로다() {
        String text = instructions("pack-하나", "2026-01-01", "K-1");
        assertThat(text).contains("지금 보는 화면: 화면 하나의 설명").contains("Pack 의 식별자 (packId): pack-하나").contains("조회 시점: 2026-01-01")
            .contains("화면에 열어 둔 것의 식별자: K-1").contains("묻는 사람의 로그인 이름: 묻는-사람");
        assertThat(instructions("pack-하나", null, null)).doesNotContain("조회 시점").doesNotContain("열어 둔 것의 식별자");
    }

    @Test
    void 지침의_줄의_번호는_1_부터_빠짐없이_이어진다() {
        List<String> numbers = instructions("pack-하나", null, null).lines().filter(line -> line.matches("[0-9]+\\. .*"))
            .map(line -> line.substring(0, line.indexOf('.'))).toList();
        assertThat(numbers).isNotEmpty();
        for (int i = 0; i < numbers.size(); i++) {
            assertThat(numbers.get(i)).isEqualTo(String.valueOf(i + 1));
        }
    }

    @Test
    void 꾸미는_표시만_떼고_글자는_그대로_둔다() {
        assertThat(AssistantController.plain("**굵게** 와 `글자` 입니다.")).isEqualTo("굵게 와 글자 입니다.");
        assertThat(AssistantController.plain("# 제목\n  ### 작은 제목\n글")).isEqualTo("제목\n  작은 제목\n글");
        // 줄 머리의 - 와 1. 은 글로 읽어도 자연스럽다: 그대로 둔다. 줄 가운데의 # 과 별표 하나도 그대로다.
        assertThat(AssistantController.plain("- 하나\n1. 둘\nA #3 과 2 * 3")).isEqualTo("- 하나\n1. 둘\nA #3 과 2 * 3");
        assertThat(AssistantController.plain("")).isEmpty();
        assertThat(AssistantController.plain("표시 없는 글\n\n둘째 줄")).isEqualTo("표시 없는 글\n\n둘째 줄");
    }
}
