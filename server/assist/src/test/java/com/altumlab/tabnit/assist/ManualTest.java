package com.altumlab.tabnit.assist;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 사용 설명서를 절로 나눠 찾는 것 (D2 AD-628, 카드 N-04). 글은 지어낸 것이다. */
class ManualTest {

    private static final String TEXT = """
            # 지어낸 설명서

            머리말. 절이 아니다.

            ## 1. 첫 화면에서 보는 것

            첫 화면은 목록을 보인다. 날짜를 고른다.

            ### 목록을 거른다

            목록을 거르려면 칸에 글자를 적는다. 목록, 목록.

            ## 2. 둘째 화면

            둘째 화면에서는 날짜를 바꾼다.
            """;

    @Test
    void 제목의_줄에서_절을_가르고_글은_적힌_그대로다() {
        Manual manual = new Manual(TEXT);
        assertThat(manual.sections()).extracting(Manual.Section::title).containsExactly("1. 첫 화면에서 보는 것", "목록을 거른다", "2. 둘째 화면");
        assertThat(manual.sections()).extracting(Manual.Section::no).containsExactly(1, 2, 3);
        assertThat(manual.sections().get(0).text()).isEqualTo("첫 화면은 목록을 보인다. 날짜를 고른다.");
        // 제목이 없는 글과 빈 글.
        assertThat(new Manual("제목이 없는 글").sections()).isEmpty();
        assertThat(new Manual("").sections()).isEmpty();
    }

    @Test
    void 찾을_말이_제목에_있는_절이_먼저이고_같으면_적힌_차례이며_없으면_주지_않는다() {
        Manual manual = new Manual(TEXT);
        // "목록": 제목에 있는 둘째 절이 먼저, 그다음 글에만 있는 첫 절. 셋째 절에는 없다.
        assertThat(manual.search("목록", 5)).extracting(Manual.Section::no).containsExactly(2, 1);
        // "날짜": 첫 절과 셋째 절에 한 번씩: 적힌 차례다.
        assertThat(manual.search("날짜", 5)).extracting(Manual.Section::no).containsExactly(1, 3);
        // 한도, 여러 낱말, 한 글자의 낱말은 보지 않는다, 없는 말.
        assertThat(manual.search("날짜", 1)).extracting(Manual.Section::no).containsExactly(1);
        assertThat(manual.search("둘째 화면 을", 5)).extracting(Manual.Section::no).containsExactly(3, 1);
        assertThat(manual.search("을", 5)).isEmpty();
        assertThat(manual.search("없는말", 5)).isEmpty();
        assertThat(manual.search("", 5)).isEmpty();
        // 찾을 말이 통째로 제목에 든 절이 먼저다: 낱말 하나 ("화면")가 글에 더 많이 나오는 절에 밀리지 않는다.
        Manual crowded = new Manual("## 화면 화면 화면\n\n화면, 화면, 화면, 화면. 둘째도 있다.\n\n## 둘째 화면: 날짜를 바꾼다\n\n글.\n");
        assertThat(crowded.search("둘째 화면", 5)).extracting(Manual.Section::title).containsExactly("둘째 화면: 날짜를 바꾼다", "화면 화면 화면");
        // 같은 물음에는 같은 답이다.
        assertThat(manual.search("목록 날짜", 5)).isEqualTo(manual.search("목록 날짜", 5));
    }
}
