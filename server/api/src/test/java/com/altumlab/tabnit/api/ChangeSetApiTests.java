package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.altumlab.tabnit.link.ChangeEvent;
import com.altumlab.tabnit.link.ChangeEventStatus;
import com.altumlab.tabnit.link.ChangeEvents;
import com.altumlab.tabnit.link.EditionKind;
import com.altumlab.tabnit.link.EditionRecords;
import com.altumlab.tabnit.link.IngestOutcome;
import com.altumlab.tabnit.rules.Action;
import com.altumlab.tabnit.rules.ActionRecords;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.yaml.snakeyaml.Yaml;

/**
 * C-19 수용 기준: 변경 묶음 하나가 판 비교, 변동 이벤트, 영향 범위, 조치로 이어지는 것을 시험용 Pack 에서 확인한다
 * (D3 6절 "변경 묶음", D7 5절, D2 AD-494).
 *
 * <p>시험용 Pack 의 시나리오를 두 번 돌린다: 한 번은 모두 전체 판으로, 한 번은 운영지침의 둘째 판과 셋째 판을 같은 내용의
 * 변경 묶음으로 바꿔서. 판마다의 변동 이벤트, 영향 대상, 조치가 같아야 한다. 묶음의 행은 그 Pack 의 예시 파일에서 바뀐
 * 행만 옮긴 것이다. 시험마다 Pack 의 식별자를 바꾼 사본을 적재한다. 모든 이름과 값은 지어낸 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class ChangeSetApiTests {

	private static final Path PACK = Path.of("../../packs/test-mini");

	private static final Instant START = Instant.parse("2026-07-01T00:00:00Z");

	/** 운영지침의 둘째 판 (7단계)을 묶음으로 적은 것: G-01 을 고치고, G-03 을 지우고, G-04 를 더한다. G-02 는 담지 않는다. */
	private static final String GUIDELINE_SET_2 = """
			지침번호,제목,점검주기일,tabnit_change
			G-01,방문 건강 관리 운영 기준,14,
			G-03,,,REMOVE
			G-04,이동 검진 운영 기준,60,UPSERT
			""";

	/** 운영지침의 셋째 판 (10단계)을 묶음으로 적은 것: G-01 의 제목과 G-04 의 점검 주기. */
	private static final String GUIDELINE_SET_3 = """
			지침번호,제목,점검주기일,tabnit_change
			G-01,방문 건강 관리와 상담 운영 기준,14,
			G-04,이동 검진 운영 기준,45,
			""";

	@Autowired
	WebApplicationContext context;

	@Autowired
	DataSource dataSource;

	@TempDir
	Path temp;

	MockMvc mvc;

	@BeforeEach
	void setUp() {
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context).build();
	}

	// ── 묶음이 조치까지 이어진다 ───────────────────────────────────

	@Test
	void 시나리오의_판을_같은_내용의_변경_묶음으로_바꿔_넣어도_변동_이벤트와_영향_대상과_조치가_같다() throws Exception {
		Map<Integer, String> whole = run("c19-full", Map.of());
		Map<Integer, String> partial = run("c19-partial", Map.of(7, GUIDELINE_SET_2, 10, GUIDELINE_SET_3));

		EditionRecords editions = new EditionRecords(this.dataSource);
		ActionRecords actions = new ActionRecords(this.dataSource);
		assertThat(new ChangeEvents(this.dataSource).unprocessed("c19-partial")).isEmpty();
		int comparedActions = 0;
		for (int step : whole.keySet()) {
			List<ChangeEvent> expected = editions.changeEvents(whole.get(step));
			List<ChangeEvent> found = editions.changeEvents(partial.get(step));
			assertThat(shape(found, "c19-partial")).as("단계 %s 의 변동 이벤트", step).isEqualTo(shape(expected, "c19-full"));
			for (int i = 0; i < expected.size(); i++) {
				assertThat(found.get(i).status()).isEqualTo(ChangeEventStatus.PROCESSED);
				List<String> expectedActions = lines(actions.actions(expected.get(i).id()), "c19-full");
				assertThat(lines(actions.actions(found.get(i).id()), "c19-partial"))
					.as("단계 %s, 항목 %s 의 조치", step, expected.get(i).itemKey())
					.isEqualTo(expectedActions);
				assertThat(String.valueOf(actions.impactScope(found.get(i).id()).orElseThrow()).replace("c19-partial", "PACK"))
					.as("단계 %s, 항목 %s 의 영향 범위", step, expected.get(i).itemKey())
					.isEqualTo(String.valueOf(actions.impactScope(expected.get(i).id()).orElseThrow()).replace("c19-full", "PACK"));
				comparedActions += expectedActions.size();
			}
		}
		// 묶음으로 넣은 두 단계에 변동과 조치가 있었다: 아무것도 견주지 않은 채 통과하지 않는다.
		assertThat(editions.changeEvents(partial.get(7))).hasSize(3);
		assertThat(editions.changeEvents(partial.get(10))).hasSize(2);
		assertThat(comparedActions).isPositive();
		// 판의 종류가 남는다. 조치의 근거의 판은 그 묶음이다.
		assertThat(editions.findEdition(partial.get(7)).orElseThrow().kind()).isEqualTo(EditionKind.PARTIAL);
		assertThat(editions.findEdition(whole.get(7)).orElseThrow().kind()).isEqualTo(EditionKind.FULL);
		// 담지 않은 G-02 는 묶음의 판에도 항목으로 이어져 있다.
		assertThat(editions.items(partial.get(7))).extracting(item -> item.itemKey()).containsExactly("G-01", "G-02", "G-04");
	}

	// ── 판 올리기의 종류 (HTTP) ───────────────────────────────────

	@Test
	void 판_올리기에_종류를_PARTIAL_로_주면_변경_묶음으로_받고_답과_목록에_종류가_실린다() throws Exception {
		String packId = "c19-http";
		Path pack = PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		upload(packId, "guideline", "2026-01-01", null, Files.readAllBytes(pack.resolve("data/guideline-v1.csv")))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.kind").value("FULL"));

		upload(packId, "guideline", "2026-03-01", "PARTIAL", GUIDELINE_SET_2.getBytes(StandardCharsets.UTF_8))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.outcome").value("ACCEPTED"))
			.andExpect(jsonPath("$.editionId").value(packId + "|guideline|2"))
			.andExpect(jsonPath("$.kind").value("PARTIAL"))
			.andExpect(jsonPath("$.itemCount").value(3))
			.andExpect(jsonPath("$.changes", hasSize(3)))
			.andExpect(jsonPath("$.changes[0].itemKey").value("G-01"))
			.andExpect(jsonPath("$.changes[0].kind").value("CHANGED"))
			.andExpect(jsonPath("$.changes[1].itemKey").value("G-03"))
			.andExpect(jsonPath("$.changes[1].kind").value("REMOVED"))
			.andExpect(jsonPath("$.changes[2].itemKey").value("G-04"))
			.andExpect(jsonPath("$.changes[2].kind").value("ADDED"));
		// 같은 날의 묶음도 받는다. 바꾸는 것이 없는 묶음은 판을 만들지 않는다.
		upload(packId, "guideline", "2026-03-01", "PARTIAL",
				"지침번호,제목,점검주기일,tabnit_change\nG-02,감염병 대응 교육 운영 기준,90,\n".getBytes(StandardCharsets.UTF_8))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.outcome").value("UNCHANGED"))
			.andExpect(jsonPath("$.editionId").value(packId + "|guideline|2"))
			.andExpect(jsonPath("$.itemCount").value(0))
			.andExpect(jsonPath("$.notices", hasSize(0)));
		// 판을 만들지 않은 묶음의 건너뛴 행도 답에는 알린다 (저장하지 않는다).
		upload(packId, "guideline", "2026-03-01", "PARTIAL",
				"지침번호,제목,점검주기일,tabnit_change\nG-99,,,REMOVE\nG-02,,,remove\n".getBytes(StandardCharsets.UTF_8))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.outcome").value("UNCHANGED"))
			.andExpect(jsonPath("$.editionId").value(packId + "|guideline|2"))
			// 판을 만들지 않았다: 받아들인 항목의 수는 0 이고 바뀐 항목이 없다.
			.andExpect(jsonPath("$.itemCount").value(0))
			.andExpect(jsonPath("$.changes", hasSize(0)))
			.andExpect(jsonPath("$.notices", hasSize(2)))
			.andExpect(jsonPath("$.notices[0].code").value("REMOVE_UNKNOWN_KEY"))
			.andExpect(jsonPath("$.notices[0].rowNo").value(2))
			.andExpect(jsonPath("$.notices[1].code").value("INVALID_CHANGE_MARK"))
			.andExpect(jsonPath("$.notices[1].message").isNotEmpty());
		assertThat(new EditionRecords(this.dataSource).notices(packId + "|guideline|2")).isEmpty();
		// 변경 묶음으로 올린 것이 감사 기록에 남는다.
		assertThat(new org.springframework.jdbc.core.JdbcTemplate(this.dataSource).queryForList(
				"select detail from audit_log where action = 'submitEdition' and target like ? and detail is not null order by id",
				String.class, "packId=" + packId + ";%"))
			.contains("kind=PARTIAL; outcome=ACCEPTED; editionId=" + packId + "|guideline|2")
			.contains("outcome=ACCEPTED; editionId=" + packId + "|guideline|1");
		// 목록에 종류가 실린다.
		this.mvc.perform(get("/api/v1/editions").param("packId", packId))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.editions", hasSize(2)))
			.andExpect(jsonPath("$.editions[0].editionNo").value(2))
			.andExpect(jsonPath("$.editions[0].kind").value("PARTIAL"))
			.andExpect(jsonPath("$.editions[1].kind").value("FULL"));
	}

	@Test
	void 틀린_종류와_거부되는_묶음은_무엇을_하면_되는지와_함께_거부한다() throws Exception {
		String packId = "c19-reject";
		Path pack = PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		byte[] first = Files.readAllBytes(pack.resolve("data/guideline-v1.csv"));

		// 모르는 종류: 판을 만들지 않는다.
		for (String wrong : new String[] { "partial", "DELTA", "" }) {
			upload(packId, "guideline", "2026-01-01", wrong, first).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_EDITION"))
				.andExpect(jsonPath("$.field").value("kind"));
		}
		assertThat(new EditionRecords(this.dataSource).latestEdition(packId, "guideline")).isEmpty();
		// 앞 판이 없는데 바꾸는 것도 없는 묶음.
		upload(packId, "guideline", "2026-01-01", "PARTIAL", "지침번호,제목,점검주기일\n".getBytes(StandardCharsets.UTF_8))
			.andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.code").value("EDITION_REJECTED"))
			.andExpect(jsonPath("$.reasonCode").value("NOTHING_TO_CHANGE"))
			.andExpect(jsonPath("$.detail").isNotEmpty());
		// 모든 행이 건너뛰어져 넣을 것이 없으면 건너뛴 수와 처음 건너뛴 행을 알린다.
		upload(packId, "guideline", "2026-01-01", "PARTIAL",
				"지침번호,제목,점검주기일,tabnit_change\nG-01,방문 건강 관리 운영 기준,30,upsert\n,키가 없다,30,\n"
					.getBytes(StandardCharsets.UTF_8))
			.andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reasonCode").value("NOTHING_TO_CHANGE"))
			.andExpect(jsonPath("$.reasonDetail").value("skipped=2; first=2:INVALID_CHANGE_MARK"));
		// 받는 범위의 첫 날의 묶음은 받지 않는다 (변동의 영향은 전날도 본다). 판도 투입 기록도 남지 않는다.
		upload(packId, "guideline", "0001-01-01", "PARTIAL", GUIDELINE_SET_2.getBytes(StandardCharsets.UTF_8))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_EDITION"))
			.andExpect(jsonPath("$.field").value("effectiveDate"));
		assertThat(new EditionRecords(this.dataSource).latestEdition(packId, "guideline")).isEmpty();
		// 앞 판보다 앞선 적용일의 묶음.
		upload(packId, "guideline", "2026-03-01", null, first).andExpect(status().isOk());
		upload(packId, "guideline", "2026-02-28", "PARTIAL", GUIDELINE_SET_2.getBytes(StandardCharsets.UTF_8))
			.andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.code").value("EDITION_REJECTED"))
			.andExpect(jsonPath("$.reasonCode").value("EFFECTIVE_DATE_BEFORE_PREVIOUS"))
			.andExpect(jsonPath("$.reasonDetail").value("2026-03-01"))
			.andExpect(jsonPath("$.detail").isNotEmpty());
		// 지운다고 적은 키가 앞 판에 없으면 건너뛰고 알린다: 문구가 있다.
		upload(packId, "guideline", "2026-04-01", "PARTIAL",
				"지침번호,제목,점검주기일,tabnit_change\nG-99,,,REMOVE\nG-01,방문 건강 관리 운영 기준,7,\nG-02,,,지움\n"
					.getBytes(StandardCharsets.UTF_8))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.outcome").value("ACCEPTED"))
			.andExpect(jsonPath("$.notices[?(@.code == 'REMOVE_UNKNOWN_KEY')].message").isNotEmpty())
			.andExpect(jsonPath("$.notices[?(@.code == 'INVALID_CHANGE_MARK')].message").isNotEmpty())
			.andExpect(jsonPath("$.changes", hasSize(1)));
	}

	// ── 도우미 ──────────────────────────────────────────────────

	/**
	 * 시험용 Pack 의 사본을 적재하고 시나리오의 단계를 차례로 넣는다.
	 *
	 * @param sets 단계의 번호에서 그 단계를 대신할 변경 묶음의 내용
	 * @return 단계의 번호에서 그 단계가 만든 판의 식별자
	 */
	private Map<Integer, String> run(String packId, Map<Integer, String> sets) throws IOException {
		Path pack = PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		EditionProcessing processing = new EditionProcessing(this.dataSource, new TickingClock());
		Map<Integer, String> editionOfStep = new TreeMap<>();
		for (Map<String, Object> step : steps()) {
			int no = (Integer) step.get("step");
			String set = sets.get(no);
			EditionProcessingResult result = set == null
					? processing.submit(packId, (String) step.get("inputSource"), null,
							Files.readAllBytes(pack.resolve((String) step.get("file"))), date(step.get("effectiveDate")))
					: processing.submit(packId, (String) step.get("inputSource"), null, set.getBytes(StandardCharsets.UTF_8),
							date(step.get("effectiveDate")), EditionKind.PARTIAL);
			assertThat(result.ingest().outcome()).as("%s 의 단계 %s", packId, no).isEqualTo(IngestOutcome.ACCEPTED);
			assertThat(result.processingNotStarted()).isFalse();
			editionOfStep.put(no, result.ingest().editionId());
		}
		return editionOfStep;
	}

	private ResultActions upload(String packId, String inputSourceId, String effectiveDate, String kind, byte[] content)
			throws Exception {
		var request = multipart("/api/v1/editions").file(new MockMultipartFile("file", "자료.csv", "text/csv", content))
			.param("packId", packId)
			.param("inputSourceId", inputSourceId)
			.param("effectiveDate", effectiveDate);
		if (kind != null) {
			request.param("kind", kind);
		}
		return this.mvc.perform(request);
	}

	/** 변동의 모양: Pack 의 식별자를 뺀 것. */
	private static List<String> shape(List<ChangeEvent> events, String packId) {
		return events.stream()
			.map(e -> (e.itemKey() + " " + e.kind() + " " + e.primaryEntityId() + " " + e.targetEntityIds() + " "
					+ e.changedAttributes() + " " + e.changedRelationTypes() + " " + e.changedValues())
				.replace(packId + "|", ""))
			.toList();
	}

	/** 조치의 모양: 규칙, 우선순위, 대상, 기한, 근거 조항과 그 판. 엔진이 저장한 차례 그대로다. */
	private static List<String> lines(List<Action> actions, String packId) {
		List<String> lines = new ArrayList<>();
		for (Action action : actions) {
			lines.add(String.join(" / ", action.ruleNo(), String.valueOf(action.priority()), action.targetEntityId(),
					action.dueDate().toString(), action.basisEntityId(), action.basisInputSourceId(),
					String.valueOf(action.basisEditionNo()), action.status().name())
				.replace(packId + "|", ""));
		}
		return lines;
	}

	@SuppressWarnings("unchecked")
	private static List<Map<String, Object>> steps() {
		try {
			Map<String, Object> file = new Yaml()
				.load(Files.readString(PACK.resolve("questions/S-01.yaml"), StandardCharsets.UTF_8));
			return (List<Map<String, Object>>) ((Map<String, Object>) file.get("scenario")).get("steps");
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static LocalDate date(Object value) {
		return value instanceof java.util.Date date ? date.toInstant().atZone(ZoneOffset.UTC).toLocalDate()
				: LocalDate.parse(String.valueOf(value));
	}

	/** 읽을 때마다 1초씩 가는 시계. 받은 때가 투입한 차례대로 늘어난다. */
	private static final class TickingClock extends Clock {

		private final java.util.concurrent.atomic.AtomicLong seconds = new java.util.concurrent.atomic.AtomicLong();

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return START.plusSeconds(this.seconds.incrementAndGet());
		}

	}

}
