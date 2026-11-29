package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.altumlab.tabnit.common.AuditLog;
import com.altumlab.tabnit.common.AuditOutcome;
import com.altumlab.tabnit.common.AuditRecord;
import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * 카드 C-17 수용 기준: 파일을 쓰기 없이 매핑에 돌려, 행마다의 알림과 그 까닭을 본다. 결과가 실제로 넣었을 때와 같다
 * (D7, D2 AD-440). 규격은 docs/api/openapi.yaml 의 testMapping 이다.
 *
 * <p>시험용 Pack 의 사본을 쓴다. 돌려 본 답을 같은 파일을 실제로 올린 답과 견준다. 모든 이름과 값은 지어낸 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class MappingTestApiTests {

	private static final RequestPostProcessor OFFICER = user("mt-officer").roles(TestRoles.OFFICER_NAMES);

	/** 시험용 Pack 의 처음 자료. 시나리오의 앞 여섯 단계와 같다. */
	private static final String[][] FIRST = { { "program", "program-v1.csv" }, { "guideline", "guideline-v1.csv" },
			{ "guideline-program", "guideline-program-v1.csv" }, { "partner-health", "partner-health-v1.csv" },
			{ "partner-private", "partner-private-v1.csv" }, { "team", "team-v1.csv" } };

	@Autowired
	WebApplicationContext context;

	@Autowired
	DataSource dataSource;

	@Autowired
	AuditLog audit;

	@TempDir
	Path temp;

	MockMvc mvc;

	@BeforeEach
	void setUp() {
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
	}

	// ── 수용 기준: 돌려 본 것은 올린 것과 같고, 아무것도 남기지 않는다 ───────────────────

	@Test
	void 돌려_본_답은_같은_파일을_올린_답과_같고_저장소에는_아무것도_남지_않는다() throws Exception {
		String packId = "mt-same";
		Path pack = PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		// 처음 자료: 판마다 먼저 돌려 보고, 올려서 견준다. 참조로만 만들어진 개체의 알림이 있는 판이 들어 있다.
		for (String[] first : FIRST) {
			compare(packId, first[0], "2026-01-01", pack.resolve("data/" + first[1]), 1, null);
		}
		// 둘째 판: 앞 판과 견줘 바뀐 항목이 있다.
		compare(packId, "guideline", "2026-03-01", pack.resolve("data/guideline-v2.csv"), 2, packId + "|guideline|1");
		compare(packId, "program", "2026-04-01", pack.resolve("data/program-v2.csv"), 2, packId + "|program|1");
	}

	@Test
	void 돌려_본_것은_감사_기록에_남고_파일의_내용은_남지_않는다() throws Exception {
		String packId = "mt-audit";
		Path pack = PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		long before = this.audit.lastId();

		this.mvc.perform(test(packId, "guideline", "2026-01-01", pack.resolve("data/guideline-v1.csv")))
			.andExpect(status().isOk());

		List<AuditRecord> rows = this.audit.after(before).stream().filter(row -> "testMapping".equals(row.action())).toList();
		assertThat(rows).extracting(AuditRecord::outcome).containsExactly(AuditOutcome.STARTED, AuditOutcome.SUCCESS);
		assertThat(rows.get(1).actor()).isEqualTo("mt-officer");
		// 무엇에 대해서인지는 대상에, 어떻게 됐는지는 그 밖의 내용에 남는다. 파일의 이름과 내용은 어디에도 없다.
		assertThat(rows.get(1).target()).contains("packId=" + packId).contains("inputSourceId=guideline")
			.contains("effectiveDate=2026-01-01");
		assertThat(rows.get(1).detail()).contains("outcome=WOULD_ACCEPT");
		assertThat(rows.get(1).target() + rows.get(1).detail()).doesNotContain("guideline-v1.csv").doesNotContain("G-01");
	}

	// ── 받아들이지 않을 파일 ─────────────────────────────────────────────

	@Test
	void 앞_판과_내용이_같으면_바뀐_것이_없다고_답한다() throws Exception {
		String packId = "mt-unchanged";
		Path pack = PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		upload(packId, "guideline", "2026-01-01", pack.resolve("data/guideline-v1.csv"));
		List<Integer> before = stored(packId);

		this.mvc.perform(test(packId, "guideline", "2026-03-01", pack.resolve("data/guideline-v1.csv")))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.outcome").value("UNCHANGED"))
			.andExpect(jsonPath("$.previousEditionId").value(packId + "|guideline|1"))
			.andExpect(jsonPath("$.editionNo").doesNotExist())
			.andExpect(jsonPath("$.itemCount").value(0))
			.andExpect(jsonPath("$.notices").isEmpty())
			.andExpect(jsonPath("$.rejection").doesNotExist());

		assertThat(stored(packId)).isEqualTo(before);
	}

	@Test
	void 거부될_파일은_200_으로_거부된다고_답하고_까닭은_올렸을_때의_것과_같다() throws Exception {
		String packId = "mt-rejected";
		Path pack = PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		upload(packId, "guideline", "2026-03-01", pack.resolve("data/guideline-v1.csv"));
		List<Integer> before = stored(packId);
		Path wrongColumns = this.temp.resolve("wrong.csv");
		Files.writeString(wrongColumns, "지어낸열\n값\n", StandardCharsets.UTF_8);

		// 적용일이 앞 판보다 뒤가 아니다, 있어야 하는 열이 없다.
		Object[][] cases = { { "2026-03-01", pack.resolve("data/guideline-v2.csv") }, { "2026-04-01", wrongColumns } };
		for (Object[] one : cases) {
			String tested = this.mvc.perform(test(packId, "guideline", (String) one[0], (Path) one[1]))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.outcome").value("REJECTED"))
				.andExpect(jsonPath("$.itemCount").value(0))
				.andReturn()
				.getResponse()
				.getContentAsString(StandardCharsets.UTF_8);
			// 돌려 본 것은 투입 기록에도 남지 않는다.
			assertThat(stored(packId)).isEqualTo(before);

			String uploaded = this.mvc.perform(submit(packId, "guideline", (String) one[0], (Path) one[1]))
				.andExpect(status().isUnprocessableContent())
				.andReturn()
				.getResponse()
				.getContentAsString(StandardCharsets.UTF_8);
			assertThat(JsonPath.<String>read(tested, "$.rejection.code")).isEqualTo(JsonPath.read(uploaded, "$.reasonCode"));
			assertThat(JsonPath.<String>read(tested, "$.rejection.detail"))
				.isEqualTo(JsonPath.read(uploaded, "$.reasonDetail"));
			// 사람이 읽는 문구도 같다.
			assertThat(JsonPath.<String>read(tested, "$.rejection.message")).isEqualTo(JsonPath.read(uploaded, "$.detail"));
			// 실제로 올린 거부는 투입 기록에 한 줄 남는다: 다음 경우의 기준을 다시 잡는다.
			before = stored(packId);
		}
	}

	// ── 잘못 부른 것 ──────────────────────────────────────────────────

	@Test
	void 빠진_값과_없는_Pack_과_없는_입력_자료는_올릴_때와_같이_거부한다() throws Exception {
		String packId = "mt-wrong";
		Path pack = PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		Path file = pack.resolve("data/guideline-v1.csv");

		this.mvc.perform(test(null, "guideline", "2026-01-01", file))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MISSING_PACK_ID"));
		this.mvc.perform(test(packId, null, "2026-01-01", file))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MISSING_INPUT_SOURCE_ID"));
		this.mvc.perform(test(packId, "guideline", null, file))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MISSING_EFFECTIVE_DATE"));
		this.mvc.perform(test(packId, "guideline", "2026-3-1", file))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_EFFECTIVE_DATE"));
		this.mvc.perform(test(packId, "guideline", "2026-01-01", null))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MISSING_FILE"));
		this.mvc.perform(test("mt-no-such-pack", "guideline", "2026-01-01", file))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("PACK_NOT_FOUND"));
		this.mvc.perform(test(packId, "no-such-source", "2026-01-01", file))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("INPUT_SOURCE_NOT_FOUND"));
		assertThat(stored(packId)).isEqualTo(List.of(0, 0, 0, 0, 0));
	}

	@Test
	void 로그인해야_부른다() throws Exception {
		Path file = PackCopies.SOURCE.resolve("data/guideline-v1.csv");
		this.mvc
			.perform(multipart("/api/v1/mapping-tests")
				.file(new MockMultipartFile("file", "a.csv", "text/csv", Files.readAllBytes(file)))
				.param("packId", "mt-any")
				.param("inputSourceId", "guideline")
				.param("effectiveDate", "2026-01-01")
				.with(csrf()))
			.andExpect(status().isUnauthorized());
	}

	// ── 도우미 ──────────────────────────────────────────────────────

	/** 먼저 돌려 보고, 같은 파일을 올려, 두 답을 견준다. 돌려 본 것이 저장소를 바꾸지 않았는지도 본다. */
	private void compare(String packId, String source, String date, Path file, int editionNo, String previousEditionId)
			throws Exception {
		List<Integer> before = stored(packId);
		String tested = this.mvc.perform(test(packId, source, date, file))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString(StandardCharsets.UTF_8);
		assertThat(stored(packId)).as("돌려 본 뒤의 저장소 (%s)", file.getFileName()).isEqualTo(before);

		String uploaded = upload(packId, source, date, file);

		String what = file.getFileName().toString();
		assertThat(JsonPath.<String>read(tested, "$.outcome")).as(what).isEqualTo("WOULD_ACCEPT");
		assertThat(JsonPath.<String>read(uploaded, "$.outcome")).as(what).isEqualTo("ACCEPTED");
		assertThat(JsonPath.<String>read(tested, "$.packId")).isEqualTo(packId);
		assertThat(JsonPath.<String>read(tested, "$.inputSourceId")).isEqualTo(source);
		assertThat(JsonPath.<String>read(tested, "$.effectiveDate")).isEqualTo(date);
		assertThat(JsonPath.<Integer>read(tested, "$.editionNo")).as(what).isEqualTo(editionNo);
		assertThat(JsonPath.<Integer>read(uploaded, "$.editionNo")).as(what).isEqualTo(editionNo);
		assertThat(JsonPath.<String>read(tested, "$.previousEditionId")).as(what).isEqualTo(previousEditionId);
		// 받아들인 항목의 수와, 알림 (행, 종류, 코드, 내용, 문구) 이 같다.
		assertThat(JsonPath.<Integer>read(tested, "$.itemCount")).as(what)
			.isEqualTo(JsonPath.<Integer>read(uploaded, "$.itemCount"));
		List<Map<String, Object>> testedNotices = JsonPath.read(tested, "$.notices");
		List<Map<String, Object>> uploadedNotices = JsonPath.read(uploaded, "$.notices");
		assertThat(testedNotices).as(what).isEqualTo(uploadedNotices);
		// 앞 판과 견줘 바뀐 항목의 수가 종류마다 같다.
		for (String kind : new String[] { "ADDED", "CHANGED", "REMOVED" }) {
			List<Object> changes = JsonPath.read(uploaded, "$.changes[?(@.kind == '" + kind + "')]");
			assertThat(JsonPath.<Integer>read(tested, "$.changeCounts." + kind.toLowerCase(java.util.Locale.ROOT)))
				.as("%s 의 %s", what, kind)
				.isEqualTo(changes.size());
		}
	}

	private String upload(String packId, String source, String date, Path file) throws Exception {
		return this.mvc.perform(submit(packId, source, date, file))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString(StandardCharsets.UTF_8);
	}

	private MockMultipartHttpServletRequestBuilder test(String packId, String source, String date, Path file)
			throws Exception {
		return request("/api/v1/mapping-tests", packId, source, date, file);
	}

	private MockMultipartHttpServletRequestBuilder submit(String packId, String source, String date, Path file)
			throws Exception {
		return request("/api/v1/editions", packId, source, date, file);
	}

	private static MockMultipartHttpServletRequestBuilder request(String path, String packId, String source, String date,
			Path file) throws Exception {
		MockMultipartHttpServletRequestBuilder request = multipart(path);
		if (file != null) {
			request.file(new MockMultipartFile("file", file.getFileName().toString(), "text/csv", Files.readAllBytes(file)));
		}
		if (packId != null) {
			request.param("packId", packId);
		}
		if (source != null) {
			request.param("inputSourceId", source);
		}
		if (date != null) {
			request.param("effectiveDate", date);
		}
		request.with(OFFICER).with(csrf());
		return request;
	}

	/** 그 Pack 의 판, 투입 기록, 개체, 관계, 속성 값의 수. */
	private List<Integer> stored(String packId) {
		JdbcTemplate jdbc = new JdbcTemplate(this.dataSource);
		return List.of("edition", "ingest_record", "entity", "relation", "attribute_value")
			.stream()
			.map(table -> jdbc.queryForObject("select count(*) from " + table + " where pack_id = ?", Integer.class, packId))
			.toList();
	}

}
