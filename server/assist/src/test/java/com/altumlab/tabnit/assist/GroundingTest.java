package com.altumlab.tabnit.assist;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** 모델의 글을 읽은 자료와 대조하는 규칙 (D2 AD-624, 카드 N-09). 업무 영역의 말은 지어낸 것이다. */
class GroundingTest {

    /** 읽은 자료의 값들. 값 하나가 원소 하나다. */
    private static final List<String> MATERIAL = List.of("pk|조치|A-17", "0003", "2026-03-08", "1", "10", "1234", "0.5",
            "지침의 점검 일정을 다시 잡는다", "방문 건강 관리 운영 기준", "승인하지 않음", "2026-12-14T09:52:24Z", "kim-officer", "R-12");

    @Test
    void 자료에_있는_값만_쓴_글은_걸리지_않는다() {
        assertThat(Grounding.unverified("조치 pk|조치|A-17 은 규칙 0003 이 만들었습니다. 기한은 2026년 3월 8일 (2026-03-08)이고 변동이 난 날에서"
                + " 10일 뒤입니다. 우선순위는 1 입니다. 할 일은 \"지침의 점검 일정을 다시 잡는다\" 입니다. 담당자는 kim-officer 입니다.", MATERIAL))
            .isEmpty();
        // 줄 머리의 차례 번호는 값이 아니다. 쉼표가 든 수와 끝이 0 인 소수는 같은 수로 본다. 따옴표의 글은 값의 낱말의 경계에서 맞는다.
        assertThat(Grounding.unverified("1. 전체는 1,234 건입니다.\n2) 비율은 0.50 입니다.\n 3. 대상은 '방문 건강 관리  운영 기준' 이고 \"운영 기준\" 입니다.",
                MATERIAL)).isEmpty();
        // 날짜의 다른 꼴과 해가 없는 날, 식별자의 통째인 토막, 굵게 적은 것, 표의 칸.
        assertThat(Grounding.unverified("기한은 2026.3.8 (3월 8일)입니다. **A-17** 과 `R-12`, |A-17| 입니다. 식별자의 끝은 A-17.", MATERIAL)).isEmpty();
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
    }

    @Test
    void 자료의_값의_한_토막은_그_값이_아니다() {
        // 식별자: A-17 이 있다고 A-1 이 있는 것이 아니다. 0003 이 있다고 003 이, R-12 가 있다고 R-1 이 있는 것이 아니다.
        assertThat(Grounding.unverified("조치 A-1 은 규칙 003 과 R-1 이 만들었습니다.", MATERIAL)).containsExactly("A-1", "003", "R-1");
        // 수: 1234 가 있다고 123 이, 날짜 2026-03-08 이 있다고 8 이나 2026 이, 번호 0003 이 있다고 3 이 있는 것이 아니다.
        assertThat(Grounding.unverified("전체는 123 건입니다.", MATERIAL)).containsExactly("123");
        assertThat(Grounding.unverified("8건이고 2026 건입니다.", MATERIAL)).containsExactly("8", "2026");
        assertThat(Grounding.unverified("조치는 3건입니다.", List.of("0003"))).containsExactly("3");
        // 날짜의 한 토막. 자료의 일시에서 떼어 적은 시각 (시:분)은 받는다 (카드 N-14 에서 풀었다. D2 AD-637: 앞서는 걸렸다).
        assertThat(Grounding.unverified("09:52 에 2026-03 에 확정했습니다.", MATERIAL)).containsExactly("2026-03");
        assertThat(Grounding.unverified("52:24 에 확정했습니다.", MATERIAL)).containsExactly("52:24");
        // 따옴표의 글: 값의 낱말의 한 토막 (뜻이 뒤집힌다), 두 값을 이어야 맞는 글.
        assertThat(Grounding.unverified("사유는 \"승인\" 입니다.", MATERIAL)).containsExactly("승인");
        assertThat(Grounding.unverified("\"다시 잡는다 방문 건강\" 입니다.", MATERIAL)).containsExactly("다시 잡는다 방문 건강");
    }

    @Test
    void 수를_적는_여러_꼴을_놓치지_않는다() {
        // 천의 자리의 쉼표: 1,000 은 1 과 000 이 아니라 1000 이다.
        assertThat(Grounding.unverified("전체는 1,000건입니다.", List.of("0003", "1"))).containsExactly("1000");
        assertThat(Grounding.unverified("전체는 1,000건입니다.", List.of("1000"))).isEmpty();
        // 쉼표로 늘어놓은 수, 빼기 표가 붙은 수, 점으로 시작하는 수: 모두 본다.
        assertThat(Grounding.unverified("우선순위 1,2,3 입니다.", MATERIAL)).containsExactly("2", "3");
        assertThat(Grounding.unverified("-5일, .7 입니다.", MATERIAL)).containsExactly("5", "7");
        // 점이 둘인 것은 수가 아니라 식별자다 (2.0.5 가 2 로 읽히지 않는다).
        assertThat(Grounding.unverified("버전 2.0.5 입니다.", List.of("2"))).containsExactly("2.0.5");
        // 전각 숫자와 동그라미 숫자.
        assertThat(Grounding.unverified("기한은 ２０２６-０４-０１, ３건, ⑦건입니다.", MATERIAL)).containsExactly("2026-04-01", "3", "7");
        // 해가 없는 날: 자료의 어느 날짜의 달과 날이어야 한다 (낱낱의 수 3 과 10 이 있어도 3월 10일은 없다).
        assertThat(Grounding.unverified("기한은 3월 10일입니다.", List.of("2026-03-08", "3", "10"))).containsExactly("03-10");
        // 다른 꼴의 날짜.
        assertThat(Grounding.unverified("2026/4/1 과 2026.04.02 입니다.", MATERIAL)).containsExactly("2026-04-01", "2026-04-02");
    }

    @Test
    void 숫자나_이음표가_없는_영어_낱말은_보지_않는다() {
        assertThat(Grounding.unverified("Pack 의 AI 도우미가 CSV 로 답합니다.", MATERIAL)).isEmpty();
        // 문장의 끝의 마침표는 식별자의 것이 아니다.
        assertThat(Grounding.unverified("규칙은 0003. 조치는 pk|조치|A-17.", MATERIAL)).isEmpty();
    }

    @Test
    void 식별자의_역빗금이_둘로_겹쳐_적혀도_같은_식별자다() {
        // 카드 N-14: 모델에 주는 자료가 JSON 이라 식별자 안의 역빗금이 둘로 적혀 있고, 모델이 그대로 옮긴다.
        List<String> material = List.of("pk|guideline-program|2|G-03\\|P-03", "pk|조치|A-17");
        assertThat(Grounding.unverified("변동 pk|guideline-program|2|G-03\\\\|P-03 입니다.", material)).isEmpty();
        assertThat(Grounding.unverified("변동 pk|guideline-program|2|G-03\\|P-03 입니다.", material)).isEmpty();
        // 다른 식별자는 역빗금을 어떻게 적어도 걸린다.
        assertThat(Grounding.unverified("변동 pk|guideline-program|2|G-04\\\\|P-03 입니다.", material)).hasSize(1);
    }

    @Test
    void 자료의_일시에서_떼어_적은_시각은_받고_자료에_없는_시각은_걸린다() {
        // 카드 N-14: 받은 때 (2026-07-01T00:00:12.920Z)에서 시각만, 또는 초나 분까지만 적은 것.
        List<String> material = List.of("2026-07-01T00:00:12.920Z", "2026-07-01T09:30:00Z");
        assertThat(Grounding.unverified("2026-07-01 의 00:00:12.920 과 00:00:12, 00:00 에 받았습니다. 다음은 09:30 입니다.", material)).isEmpty();
        assertThat(Grounding.unverified("2026-07-01T00:00:12.920Z 에 받았습니다.", material)).isEmpty();
        // 반올림한 시각, 자료에 없는 시각, 시각의 뒤 토막은 걸린다.
        assertThat(Grounding.unverified("00:00:13 에 받았습니다.", material)).containsExactly("00:00:13");
        assertThat(Grounding.unverified("10:45 에 받았습니다.", material)).containsExactly("10:45");
        assertThat(Grounding.unverified("00:12 에 받았습니다.", material)).containsExactly("00:12");
        // 시각이 아닌 자료의 값 속의 숫자는 시각의 근거가 아니다.
        assertThat(Grounding.unverified("09:30 입니다.", List.of("비율 09:30 의 값", "0930"))).containsExactly("09:30");
    }

    @Test
    void 따옴표의_글은_낱말이_모두_자료가_아닌_낱말의_바탕에_있을_때만_더_받는다() {
        // 카드 N-14 (대표가 정했다): 따옴표 안의 글이 자료의 글 그대로가 아니어도, 낱말이 모두 낱말의 바탕 (항목의 이름, 지침의 글)에
        // 있으면 받는다. 자료의 값의 낱말로는 풀지 않는다. 조사와 기호는 보지 않는다.
        List<String> material = List.of("입력 자료 guideline 의 3판에서 변동 2건이 감지됐습니다", "분담률", "0.5", "방문 건강 관리", "승인하지 않음");
        List<String> vocabulary = List.of("rules", "dueInDays", "읽은 자료에 답이 없으면 \"제품의 자료에서 찾지 못했습니다\"라고 합니다. 변동, 영향 범위, 조치");
        // 제품의 낱말, 항목의 이름, 지침의 글귀에 따옴표를 친 것: 받는다. 조사가 붙어도 같다.
        assertThat(Grounding.unverified("이것은 \"변동\" 입니다. \"rules\" 와 \"dueInDays\" 에 있습니다.", material, vocabulary)).isEmpty();
        assertThat(Grounding.unverified("\"제품의 자료에서 찾지 못했습니다\". \"영향 범위와 조치\" 를 봅니다.", material, vocabulary)).isEmpty();
        // 자료의 값의 낱말로는 풀지 않는다: 뜻이 뒤집히는 토막, 자료의 글을 풀어 적은 글, 두 값의 낱말을 이은 글.
        assertThat(Grounding.unverified("사유는 \"승인\" 입니다.", material, vocabulary)).containsExactly("승인");
        assertThat(Grounding.unverified("\"입력 자료 guideline 의 3판에서 2건의 변동이 감지됐습니다\" 라는 알림입니다.", material, vocabulary))
            .hasSize(1);
        assertThat(Grounding.unverified("\"분담률 ≥ 0.5\" 인 기관입니다. \"방문 분담률\" 입니다.", material, vocabulary))
            .containsExactly("분담률 ≥ 0.5", "방문 분담률");
        // 낱말의 바탕에도 없는 낱말이 든 글: 지어낸 이름, 한자가 섞인 이름, 모르는 영어 낱말.
        assertThat(Grounding.unverified("사업 \"야간 응급 진료\" 입니다. \"변동 건康管理\" 입니다. \"deadline\" 입니다.", material, vocabulary))
            .containsExactly("야간 응급 진료", "변동 건康管理", "deadline");
        // 낱말의 바탕을 주지 않으면 앞과 같다: 자료의 값 하나 안에 낱말의 경계에서 그대로 있어야 한다 ("변동"과 "분담률"은 있다).
        assertThat(Grounding.unverified("\"변동\" 과 \"rules\" 와 \"분담률\" 과 \"영향 범위\" 입니다.", material))
            .containsExactly("rules", "영향 범위");
        // 따옴표 안의 수는 따로 견준다. 기호와 숫자뿐인 글은 낱말의 바탕으로 받지 않는다.
        assertThat(Grounding.unverified("\"변동 7건\" 입니다.", material, vocabulary)).containsExactly("7");
        assertThat(Grounding.unverified("\"≥ 9\" 입니다.", material, vocabulary)).containsExactly("≥ 9", "9");
        // 낱말의 앞의 두 글자만 낱말의 바탕에 있는 긴 낱말은 걸린다.
        assertThat(Grounding.unverified("\"변동관리위원회장\" 입니다.", material, vocabulary)).containsExactly("변동관리위원회장");
    }

    @Test
    void 주소의_경로는_머리의_빗금과_중괄호의_변수까지_통째로_한_식별자다() {
        // 데이터 계약 화면 (카드 N-17): 자료의 값이 API 의 경로다. 지어낸 경로들이다.
        List<String> material = List.of("/api/v9/made-things", "/api/v9/made-things/{thingId}/parts", "GET");
        assertThat(Grounding.unverified("GET /api/v9/made-things 가 있습니다.", material)).isEmpty();
        assertThat(Grounding.unverified("GET /api/v9/made-things/{thingId}/parts 입니다.", material)).isEmpty();
        // 자료에 없는 경로, 경로의 앞 토막만 적은 것 (그런 주소는 없다), 변수의 이름을 바꾼 것은 걸린다.
        assertThat(Grounding.unverified("/api/v9/other-things 가 있습니다.", material)).containsExactly("/api/v9/other-things");
        assertThat(Grounding.unverified("/api/v9/made-things/{thingId} 가 있습니다.", material))
            .containsExactly("/api/v9/made-things/{thingId}");
        assertThat(Grounding.unverified("/api/v9/made-things/{partId}/parts 입니다.", material))
            .containsExactly("/api/v9/made-things/{partId}/parts");
        // 머리의 빗금을 뺀 것은 그 값의 토막이라 걸린다 (통째로 견준다). 식별자 뒤에 붙은 닫는 중괄호는 식별자가 아니다.
        assertThat(Grounding.unverified("api/v9/made-things 입니다.", material)).containsExactly("api/v9/made-things");
        assertThat(Grounding.unverified("{K-17} 입니다.", List.of("K-17"))).isEmpty();
        // 한글 뒤에 빗금으로 가른 식별자는 그 식별자다. 자료에 없으면 걸린다.
        assertThat(Grounding.unverified("사업/K-17 입니다.", List.of("K-17"))).isEmpty();
        assertThat(Grounding.unverified("사업/K-18 입니다.", List.of("K-17"))).containsExactly("/K-18");
    }
}
