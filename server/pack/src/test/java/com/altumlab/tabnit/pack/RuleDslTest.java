package com.altumlab.tabnit.pack;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * 규칙의 한국어 DSL 과 DRL 내보내기 (카드 B-39, D2 AD-567 의 (1), D8 의 부록). DSL 로 쓴 것을 다시 읽으면 같은 규칙이다.
 * 모든 이름과 값은 지어낸 것이다.
 */
class RuleDslTest {

    private static final Instant AT = Instant.parse("2026-01-01T00:00:00Z");

    @ParameterizedTest
    @ValueSource(strings = { "test-mini", "manufacturing-safety", "retirement-pension" })
    void Pack_의_규칙을_DSL_로_쓰고_다시_읽으면_같은_규칙이고_DRL_에_규칙마다_한_덩이가_있다(String packId) {
        PackDefinition pack = PackReader.read(Path.of("../../packs", packId), AT).definition();
        assertThat(pack.rules()).isNotEmpty();
        for (RuleDefinition rule : pack.rules()) {
            String text = RuleDsl.write(rule);
            assertThat(RuleDsl.parse(text)).as(text).isEqualTo(rule);
            assertThat(RuleDsl.write(RuleDsl.parse(text))).isEqualTo(text);
        }
        String drl = RuleDrl.write(pack.packId(), pack.rules());
        assertThat(drl.lines().filter(line -> line.startsWith("rule \"")).count()).isEqualTo(pack.rules().size());
        assertThat(drl.lines().filter(line -> line.equals("end")).count()).isEqualTo(pack.rules().size());
        assertThat(RuleDrl.write(pack.packId(), pack.rules())).isEqualTo(drl);
    }

    @Test
    void 조건의_모든_갈래와_빈칸이_든_이름과_따옴표가_든_글이_왕복한다() {
        RuleDefinition rule = new RuleDefinition("R-01", "이름에 \"따옴표\" 와 \\ 역슬래시", 3,
                List.of(RuleChangeKind.ADDED, RuleChangeKind.REMOVED), RuleSubject.CHANGE_TARGET, "유형 하나",
                List.of(new RuleCondition(RuleSubject.CHANGE_TARGET, "유형 하나", null, null, List.of()),
                        new RuleCondition(RuleSubject.IMPACT_TARGET, null, "속성-가", RuleOperator.IN, List.of("a b", "c,d", "e\"f")),
                        new RuleCondition(RuleSubject.IMPACT_TARGET, null, "속성-나", RuleOperator.HAS_NO_VALUE, List.of()),
                        new RuleCondition(RuleSubject.IMPACT_TARGET, null, "날짜", RuleOperator.LESS_THAN, List.of(),
                                RuleCompareTo.EFFECTIVE_DATE, null, null),
                        new RuleCondition(RuleSubject.IMPACT_TARGET, null, "수", RuleOperator.GREATER_THAN_OR_EQUAL, List.of(),
                                RuleCompareTo.ATTRIBUTE, RuleSubject.CHANGE_TARGET, "다른 수"),
                        new RuleCondition(RuleSubject.LINKED_TARGET, null, "속성-다", RuleOperator.NOT_EQUALS, List.of("-1.5"),
                                RuleCompareTo.VALUE, null, null, "이어진 관계"),
                        new RuleCondition(RuleSubject.LINKED_TARGET, "유형 둘", null, null, List.of(), RuleCompareTo.VALUE, null,
                                null, "이어진 관계")),
                "첫 줄\n둘째 줄", -45, List.of("자료 하나", "자료-둘"), List.of("속성-가"), List.of("관계 하나"),
                RuleSubject.IMPACT_TARGET, "날짜", false, "역할 하나", "속성-나", 30, 3);

        String text = RuleDsl.write(rule);

        assertThat(RuleDsl.parse(text)).isEqualTo(rule);
        // 한 줄이 한 절이다: 줄바꿈이 든 글도 한 줄에 적힌다.
        assertThat(text.lines().count()).isEqualTo(19);
    }

    @Test
    void 적지_않은_절은_기본값이고_빈_줄과_주석을_건너뛴다() {
        RuleDefinition rule = RuleDsl.parse("""
                # 주석
                규칙 0001 "가장 짧은 규칙"

                대상 영향대상 유형
                조치 "할 일"
                """);

        assertThat(rule).isEqualTo(new RuleDefinition("0001", "가장 짧은 규칙", 1,
                List.of(RuleChangeKind.ADDED, RuleChangeKind.CHANGED, RuleChangeKind.REMOVED), RuleSubject.IMPACT_TARGET, "유형",
                List.of(), "할 일", 0));
    }

    @Test
    void 틀린_글은_어느_줄이_왜_틀렸는지를_모두_알린다() {
        assertThatThrownBy(() -> RuleDsl.parse("""
                규칙 0001 "이름"
                우선순위 높음
                만약 영향대상 속성 ~= "x"
                모르는절 1
                조치 "할 일
                """)).isInstanceOfSatisfying(RuleDslException.class, e -> {
                    assertThat(e.problems()).extracting(RuleDslException.Problem::line).containsExactly(2, 3, 4, 5, 0);
                    assertThat(e.problems().get(3).message()).contains("따옴표");
                    // 줄이 없는 문제: 반드시 있어야 하는 절 (대상, 조치)이 없다.
                    assertThat(e.problems().get(4).message()).contains("대상");
                });
        assertThatThrownBy(() -> RuleDsl.parse("")).isInstanceOf(RuleDslException.class);
        // 켜고 끈 것도 한 번만 적는다: 꺼짐 뒤의 켜짐이 말없이 이기지 않는다.
        assertThatThrownBy(() -> RuleDsl.parse("규칙 1 \"가\"\n꺼짐\n켜짐\n대상 영향대상 유형\n조치 \"x\""))
            .isInstanceOf(RuleDslException.class);
        assertThat(RuleDsl.parse("규칙 1 \"가\"\n꺼짐\n대상 영향대상 유형\n조치 \"x\"").enabled()).isFalse();
        assertThatThrownBy(() -> RuleDsl.parse("규칙 1 \"가\"\n규칙 2 \"나\"\n대상 영향대상 유형\n조치 \"x\""))
            .isInstanceOfSatisfying(RuleDslException.class, e -> assertThat(e.problems().get(0).line()).isEqualTo(2));
    }

    @Test
    void 여러_개를_적는_자리는_정해진_차례로_읽고_줄의_끝과_문제의_수를_가리지_않고_읽는다() {
        RuleDefinition rule = RuleDsl.parse("\uFEFF규칙 0001 \"이름\"\r\n입력자료 \"나\", \"가\", \"나\"\r바뀐속성 b, a, a\r\n대상 영향대상 유형\n"
                + "만약 영향대상 속성 포함 \"z\", \"y\", \"z\"\n조치 \"할 일\"\n기한 1000000일\n");
        assertThat(rule.inputSources()).containsExactly("가", "나");
        assertThat(rule.changedAttributes()).containsExactly("a", "b");
        assertThat(rule.conditions().get(0).values()).containsExactly("y", "z");
        assertThat(rule.dueInDays()).isEqualTo(1_000_000);
        assertThat(RuleDsl.parse(RuleDsl.write(rule))).isEqualTo(rule);
        // 포함이 아닌 비교에 값이 여럿이면 받지 않는다.
        assertThatThrownBy(() -> RuleDsl.parse("규칙 1 \"가\"\n대상 영향대상 유형\n만약 영향대상 속성 = \"a\", \"b\"\n조치 \"x\""))
            .isInstanceOfSatisfying(RuleDslException.class, e -> assertThat(e.problems().get(0).line()).isEqualTo(3));
        // 틀린 줄이 아주 많아도 문제는 한도까지만 담고 나머지는 수로 알린다.
        assertThatThrownBy(() -> RuleDsl.parse("x\n".repeat(500)))
            .isInstanceOfSatisfying(RuleDslException.class, e -> {
                assertThat(e.problems()).hasSizeLessThanOrEqualTo(RuleDsl.MAX_PROBLEMS + 2);
                assertThat(e.problems().toString()).contains("그 밖에 450건");
            });
    }
}
