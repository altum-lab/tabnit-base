package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.altumlab.tabnit.common.AuditEntry;
import com.altumlab.tabnit.common.AuditLog;
import com.altumlab.tabnit.common.AuditOutcome;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * 한 번에 내보내는 행의 한도 (기본 10만 행, {@code tabnit.exports.max-rows})만큼을 내보낼 때의 시간과 메모리를 잰다
 * (카드 D-21 의 남은 것, D2 AD-544). 그 한도는 재어 보고 잡은 값이 아니었다.
 *
 * <p><b>시험이 아니라 재는 것이다</b>: 보통의 빌드에서는 돌지 않는다. 환경 변수 {@code TABNIT_MEASURE_EXPORT=yes} 를 주고
 * 이 클래스만 돌린다. 잰 값을 적을 뿐 느리다고 실패로 끝나지 않는다. 실패로 끝나는 것은 재지 못했을 때다 (내보내기가
 * 거부됐다, 줄의 수가 넣은 수와 다르다).
 *
 * <p>감사 기록의 내보내기로 잰다: 한도와 파일을 만드는 코드 ({@code ListExports})는 관계, 조치, 감사 기록의 내보내기가
 * 함께 쓰고, 감사 기록은 공개 API 로 줄을 넣을 수 있다. 줄의 모양에 따라 값은 달라진다: 관계와 조치의 내보내기는 따로 재지
 * 않았다. 메모리는 시험을 돌리는 JVM 의 힙이 그 요청 동안 가장 높이 오른 값이다 (앞에 쓰레기 수집을 청한 뒤의 값을 뺀다.
 * 정확한 값이 아니라 크기의 어림이다). 모든 이름과 값은 지어낸 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "TABNIT_MEASURE_EXPORT", matches = "yes")
class ExportMeasure {

	private static final RequestPostProcessor OPERATOR = user("em-operator").roles("SYSTEM_OPERATOR");

	/** 넣는 줄의 수. 한도의 기본값과 같다: 한도에 꼭 닿는 내보내기를 잰다. */
	private static final int ROWS = 100_000;

	private static final String ACTOR = "em-actor";

	@Autowired
	WebApplicationContext context;

	@Autowired
	AuditLog audit;

	MockMvc mvc;

	@BeforeEach
	void setUp() {
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
	}

	@Test
	void 한도만큼의_줄을_내보내는_시간과_메모리를_잰다() throws Exception {
		Instant at = Instant.parse("2026-03-02T00:00:00Z");
		long insertStarted = System.nanoTime();
		for (int i = 0; i < ROWS; i++) {
			this.audit.record(new AuditEntry(at.plusSeconds(i), ACTOR, "listRelations",
					"packId=em-pack, entityId=em-pack|unit|U-" + i, null, AuditOutcome.SUCCESS, 200, "count=" + (i % 50), null));
		}
		double insertSeconds = (System.nanoTime() - insertStarted) / 1e9;

		List<String> report = new ArrayList<>();
		report.add("내보내기를 잰 값 (감사 기록 " + ROWS + "줄, 한도의 기본값과 같은 수)");
		report.add("JVM 의 힙의 한도: " + Runtime.getRuntime().maxMemory() / (1024 * 1024) + "MB");
		report.add(String.format("줄을 넣는 데 든 시간 (재는 것의 준비다): %.1f초", insertSeconds));
		for (String format : List.of("csv", "json")) {
			// 두 번씩 잰다: 첫 번은 클래스를 읽고 데우는 시간이 섞인다.
			for (int turn = 1; turn <= 2; turn++) {
				System.gc();
				long before = heapUsed();
				resetPeaks();
				long started = System.nanoTime();
				MockHttpServletResponse response = this.mvc
					.perform(get("/api/v1/audit-record-exports").with(OPERATOR).param("format", format).param("actor", ACTOR))
					.andReturn()
					.getResponse();
				double seconds = (System.nanoTime() - started) / 1e9;
				long peak = heapPeak();
				assertThat(response.getStatus()).as("내보내기가 거부됐다: %s", response.getContentAsString(StandardCharsets.UTF_8)
					.substring(0, Math.min(300, response.getContentAsByteArray().length))).isEqualTo(200);
				byte[] body = response.getContentAsByteArray();
				if (format.equals("csv")) {
					long lines = new String(body, StandardCharsets.UTF_8).lines().count();
					assertThat(lines).as("머리 행과 넣은 줄").isEqualTo(ROWS + 1L);
				}
				report.add(String.format("%s %d번째: %.1f초, 파일 %.1fMB, 그 동안 힙이 오른 만큼 약 %dMB", format, turn, seconds,
						body.length / (1024.0 * 1024.0), Math.max(0, peak - before) / (1024 * 1024)));
			}
		}
		Path out = Path.of("build", "export-measure.txt");
		Files.createDirectories(out.getParent());
		Files.write(out, report, StandardCharsets.UTF_8);
		report.forEach(System.out::println);
	}

	private static long heapUsed() {
		return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
	}

	private static void resetPeaks() {
		for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
			pool.resetPeakUsage();
		}
	}

	/** 힙의 풀마다 가장 높았던 값의 합. 풀마다 높았던 때가 달라 실제의 가장 높은 값보다 클 수 있다. */
	private static long heapPeak() {
		long sum = 0;
		for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
			if (pool.getType() == MemoryType.HEAP) {
				sum += pool.getPeakUsage().getUsed();
			}
		}
		return sum;
	}

}
