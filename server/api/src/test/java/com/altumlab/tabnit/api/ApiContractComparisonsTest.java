package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 견준 결과를 잠시 기억하는 곳 (카드 N-19, D2 AD-641). 데이터베이스가 아니라 앱의 메모리다: 사람마다 마지막 하나, 30분.
 * 모든 이름과 값은 지어낸 것이다.
 */
class ApiContractComparisonsTest {

    private static final Instant NOW = Instant.parse("2026-07-01T00:00:00Z");

    private static ApiContractController.Comparison compared(String verdict, String afterVersion) {
        return new ApiContractController.Comparison(null, verdict, "UPLOADED", "1.0.0", afterVersion, 0, 0, List.of(), List.of(), List.of());
    }

    @Test
    void 견준_사람만_번호로_읽고_30분이_지나면_읽지_못한다() {
        ApiContractComparisons memory = new ApiContractComparisons();
        String id = memory.keep("가", compared("PASS", "1.1.0"), NOW);
        assertThat(id).matches("[0-9a-f]{32}");
        assertThat(memory.find("가", id, NOW).orElseThrow().comparisonId()).isEqualTo(id);
        assertThat(memory.find("가", id, NOW).orElseThrow().afterVersion()).isEqualTo("1.1.0");
        // 남의 번호, 없는 번호, 빈 번호는 읽지 못한다.
        assertThat(memory.find("나", id, NOW)).isEmpty();
        assertThat(memory.find("가", "0".repeat(32), NOW)).isEmpty();
        assertThat(memory.find("가", null, NOW)).isEmpty();
        // 30분의 끝은 제외다: 29분 59초에는 읽고 30분에는 읽지 못한다. 지난 것은 지운다.
        assertThat(memory.find("가", id, NOW.plusSeconds(30 * 60 - 1))).isPresent();
        assertThat(memory.find("가", id, NOW.plusSeconds(30 * 60))).isEmpty();
        assertThat(memory.find("가", id, NOW)).isEmpty();
    }

    @Test
    void 사람마다_마지막_하나만_두고_같은_결과에는_같은_번호다() {
        ApiContractComparisons memory = new ApiContractComparisons();
        String first = memory.keep("가", compared("PASS", "1.1.0"), NOW);
        String second = memory.keep("가", compared("WARNING", "2.0.0"), NOW.plusSeconds(60));
        assertThat(second).isNotEqualTo(first);
        assertThat(memory.find("가", first, NOW.plusSeconds(61))).isEmpty();
        assertThat(memory.find("가", second, NOW.plusSeconds(61))).isPresent();
        // 다른 사람의 것은 따로다. 같은 결과를 다시 견주면 같은 번호다 (사람이 다르면 번호도 다르다).
        String other = memory.keep("나", compared("WARNING", "2.0.0"), NOW.plusSeconds(62));
        assertThat(other).isNotEqualTo(second);
        assertThat(memory.find("가", second, NOW.plusSeconds(63))).isPresent();
        assertThat(memory.keep("가", compared("WARNING", "2.0.0"), NOW.plusSeconds(64))).isEqualTo(second);
        // 지난 것은 새로 둘 때 치운다: 기억하는 것이 사람의 수를 넘지 않는다.
        memory.keep("다", compared("PASS", "3.0.0"), NOW.plusSeconds(3 * 60 * 60));
        assertThat(memory.size()).isEqualTo(1);
    }
}
