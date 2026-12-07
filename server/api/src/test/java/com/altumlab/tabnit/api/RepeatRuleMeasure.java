package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.ObjectMapper;

/**
 * A-25: 규칙 워크벤치가 더한 것의 시간을 잰다 (D2 AD-573). 시험이 아니라 재는 것이다. 보통의 빌드에서는 돌지 않는다.
 * 돌리는 법 (저장소의 server 폴더에서):
 *
 * <pre>TABNIT_MEASURE=repeat ./gradlew :api:test --rerun --tests '*RepeatRuleMeasure*'</pre>
 *
 * <p>재는 것 셋:
 * <ol>
 * <li>되풀이를 적은 규칙 (D2 AD-570)이 있는 Pack 에서, 변동마다 그 주 개체의 지난 변동을 읽는 질의
 * (link 의 ChangeEvents.changeDatesOf)의 실행 계획과, 판 하나를 처리하는 시간이 변동 이벤트가 쌓일수록 느는가.
 * 되풀이 규칙이 없는 같은 Pack 과 견준다. 그 질의가 쓰는 색인 (V55: primary_entity_id, edition_id)이 없다면 계획이 어떻게
 * 달라지는가 (되돌리는 트랜잭션 안에서 본다).</li>
 * <li>사전 점검 (checkRuleDraft: 저장된 변동 500건을 두 정의로 다시 평가)의 시간.</li>
 * <li>섀도로 건 동안의 판 하나의 처리 시간 (D2 AD-569).</li>
 * </ol>
 *
 * <p>행의 수는 TABNIT_MEASURE_ROWS (없으면 2000), 판의 수는 TABNIT_MEASURE_EDITIONS (없으면 20)로 정한다. 시험용 Pack 의
 * 사본에 지어낸 운영지침을 행의 수만큼 넣고, 판마다 모든 행의 값을 바꿔 올린다 (판마다 행의 수만큼의 변동 이벤트).
 * 결과는 build/measure/repeat-rule.txt 에 남는다. 질의의 글은 link 의 ChangeEvents.changeDatesOf 에서 옮겨 적은 것이다:
 * 그쪽을 고치면 여기도 고친다. 모든 이름과 값은 지어낸 것이다. 걸린 시간은 잰 곳마다 다르다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "TABNIT_MEASURE", matches = "repeat")
class RepeatRuleMeasure {

	private static final String[][] FIRST = { { "program", "program-v1.csv" }, { "guideline", "guideline-v1.csv" },
			{ "guideline-program", "guideline-program-v1.csv" }, { "team", "team-v1.csv" } };

	private static final String DATES = """
			select d.effective_date
			  from edition d
			 where d.pack_id = ? and d.effective_date <= ?
			   and exists (select 1 from change_event e
			                where e.edition_id = d.id and e.primary_entity_id = ?
			                  and (e.status <> 'WITHDRAWN' or e.id = ?))
			 order by d.effective_date, d.id collate "C"
			""";

	private static final RequestPostProcessor ADMIN = user("rm-admin").roles(TestRoles.ADMIN_NAMES);

	private static final RequestPostProcessor AUTHOR = user("rm-author").roles("RULE_MANAGER");

	@Autowired
	WebApplicationContext context;

	@Autowired
	DataSource dataSource;

	@Autowired
	ObjectMapper json;

	@TempDir
	Path temp;

	MockMvc mvc;

	private final StringBuilder report = new StringBuilder();

	@BeforeEach
	void setUp() {
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
	}

	@Test
	void 되풀이_규칙의_지난_변동_조회와_사전_점검과_섀도의_시간을_적는다() throws Exception {
		int rows = Integer.parseInt(System.getenv().getOrDefault("TABNIT_MEASURE_ROWS", "2000"));
		int editions = Integer.parseInt(System.getenv().getOrDefault("TABNIT_MEASURE_EDITIONS", "20"));
		String plain = "repeat-plain";
		String repeat = "repeat-rule";
		line("행의 수 (판마다의 변동 이벤트의 수): " + rows + ", 판의 수: " + editions);
		line("");
		line("── 판 하나를 처리하는 시간 (올리기부터 변동의 처리까지, 초). 되풀이 규칙이 없는 Pack 과 있는 Pack ──");
		List<Double> without = fill(plain, rows, editions, false);
		List<Double> with = fill(repeat, rows, editions, true);
		line("판의 차례: 되풀이 없음 / 되풀이 있음");
		for (int i = 0; i < editions; i++) {
			line(String.format(Locale.ROOT, "  %2d: %6.2f / %6.2f", i + 1, without.get(i), with.get(i)));
		}
		line(String.format(Locale.ROOT, "처음 다섯 판의 평균: %.2f / %.2f, 마지막 다섯 판의 평균: %.2f / %.2f",
				average(without, 0, 5), average(with, 0, 5), average(without, editions - 5, editions),
				average(with, editions - 5, editions)));

		String entity = repeat + "|운영지침|G-" + String.format(Locale.ROOT, "%06d", rows / 2);
		LocalDate last = LocalDate.of(2026, 2, 1).plusDays(editions - 1);
		try (Connection connection = this.dataSource.getConnection()) {
			connection.createStatement().execute("analyze");
			line("");
			line("변동 이벤트: 전체 " + count(connection, "select count(*) from change_event") + ", 그 Pack "
					+ count(connection, "select count(*) from change_event e join edition d on d.id = e.edition_id where d.pack_id = '"
							+ repeat + "'")
					+ ", 그 주 개체 " + count(connection, "select count(*) from change_event where primary_entity_id = '" + entity + "'"));
			explain(connection, "주 개체에 변동이 있었던 판의 적용일", DATES, repeat, last, entity, "");
			// 색인 (V55: primary_entity_id, edition_id)이 없다면. 되돌린다.
			connection.setAutoCommit(false);
			connection.createStatement().execute("drop index change_event_primary_entity_ix");
			explain(connection, "[색인이 없다면] 주 개체에 변동이 있었던 판의 적용일", DATES, repeat, last, entity, "");
			connection.rollback();
			connection.setAutoCommit(true);
		}

		// 사전 점검: 작업 사본을 만들어 규칙 하나의 기한을 바꾸고, 저장된 변동 500건을 두 정의로 다시 평가한다.
		line("");
		line("── 사전 점검 (checkRuleDraft: 저장된 변동의 가장 최근 500건을 지금의 규칙과 작업 사본의 규칙으로 다시 평가) ──");
		for (String packId : List.of(plain, repeat)) {
			String definition = this.mvc.perform(get("/api/v1/pack-definition").param("packId", packId).with(ADMIN))
				.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
			Map<String, Object> rule = new LinkedHashMap<>(JsonPath.<Map<String, Object>>read(definition, "$.rules[1]"));
			rule.put("dueInDays", (Integer) rule.get("dueInDays") + 1);
			call("/api/v1/rule-drafts", Map.of("packId", packId), AUTHOR);
			call("/api/v1/rule-draft-rules", Map.of("packId", packId, "rule", rule), AUTHOR);
			List<Double> taken = new ArrayList<>();
			String checks = null;
			for (int i = 0; i < 3; i++) {
				long started = System.nanoTime();
				checks = call("/api/v1/rule-draft-checks", Map.of("packId", packId), AUTHOR);
				taken.add((System.nanoTime() - started) / 1e9);
			}
			line(String.format(Locale.ROOT, "  %s: 세 번 %.2f, %.2f, %.2f 초. 다시 평가한 변동 %d건", packId, taken.get(0), taken.get(1),
					taken.get(2), JsonPath.<Integer>read(checks, "$.evaluatedChangeEvents")));
			// 섀도: 승인을 받아 걸고 판을 하나 더 올린다.
			String hash = JsonPath.read(call("/api/v1/rule-draft-submissions", Map.of("packId", packId), AUTHOR), "$.draft.contentHash");
			call("/api/v1/rule-draft-decisions", Map.of("packId", packId, "decision", "APPROVE", "contentHash", hash), ADMIN);
			call("/api/v1/rule-draft-shadows", Map.of("packId", packId), ADMIN);
			double shadowed = upload(packId, rows, editions);
			String evaluations = this.mvc
				.perform(get("/api/v1/rule-draft-shadow-evaluations").param("packId", packId).param("limit", "1").with(ADMIN))
				.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
			line(String.format(Locale.ROOT, "  %s: 섀도로 건 동안의 판 하나 %.2f 초 (섀도 평가 %d건이 적혔다)", packId, shadowed,
					JsonPath.<Integer>read(evaluations, "$.total")));
			call("/api/v1/rule-draft-discards", Map.of("packId", packId), AUTHOR);
		}

		Path out = Path.of("build/measure/repeat-rule.txt");
		Files.createDirectories(out.getParent());
		Files.writeString(out, this.report.toString(), StandardCharsets.UTF_8);
		System.out.println(this.report);
	}

	/** Pack 의 사본을 적재하고 처음 자료를 넣은 뒤, 지어낸 운영지침을 판마다 모두 바꿔 올린다. 판마다 걸린 초를 돌려준다. */
	private List<Double> fill(String packId, int rows, int editions, boolean repeat) throws Exception {
		Path pack = PackCopies.load(this.dataSource, this.temp, packId,
				text -> repeat ? text.replace("tabnit:ruleNo \"0001\" ;",
						"tabnit:ruleNo \"0001\" ;\n    tabnit:repeatWithinDays 30 ;\n    tabnit:repeatAtLeast 3 ;") : text);
		for (String[] first : FIRST) {
			Path file = pack.resolve("data/" + first[1]);
			send(packId, first[0], LocalDate.of(2026, 1, 1), first[1], Files.readAllBytes(file));
		}
		List<Double> taken = new ArrayList<>();
		for (int i = 0; i < editions; i++) {
			taken.add(upload(packId, rows, i));
		}
		return taken;
	}

	/** 판 하나: 모든 행의 점검 주기를 판의 차례에 따라 바꾼다. 걸린 초. */
	private double upload(String packId, int rows, int index) throws Exception {
		StringBuilder csv = new StringBuilder("지침번호,제목,점검주기일\n");
		for (int row = 1; row <= rows; row++) {
			csv.append(String.format(Locale.ROOT, "G-%06d,지어낸 운영 기준 %d,%d%n", row, row, 30 + index % 7));
		}
		long started = System.nanoTime();
		String body = send(packId, "guideline", LocalDate.of(2026, 2, 1).plusDays(index), "guideline-" + index + ".csv",
				csv.toString().getBytes(StandardCharsets.UTF_8));
		double seconds = (System.nanoTime() - started) / 1e9;
		assertThat(JsonPath.<String>read(body, "$.outcome")).as(body.substring(0, Math.min(300, body.length()))).isEqualTo("ACCEPTED");
		return seconds;
	}

	private String send(String packId, String inputSourceId, LocalDate effectiveDate, String fileName, byte[] content)
			throws Exception {
		return this.mvc.perform(multipart("/api/v1/editions").with(ADMIN).with(csrf()).param("packId", packId)
			.param("inputSourceId", inputSourceId)
			.param("effectiveDate", effectiveDate.toString())
			.file(new MockMultipartFile("file", fileName, "text/csv", content)))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString(StandardCharsets.UTF_8);
	}

	private String call(String path, Map<String, Object> body, RequestPostProcessor who) throws Exception {
		return this.mvc
			.perform(post(path).with(who).with(csrf()).contentType(MediaType.APPLICATION_JSON)
				.content(this.json.writeValueAsString(body)))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString(StandardCharsets.UTF_8);
	}

	private static double average(List<Double> values, int from, int to) {
		return values.subList(Math.max(0, from), Math.min(values.size(), to)).stream().mapToDouble(Double::doubleValue).average()
			.orElse(0);
	}

	private void explain(Connection connection, String title, String sql, Object... arguments) throws Exception {
		line("");
		line("── " + title + " ──");
		try (PreparedStatement statement = connection.prepareStatement("explain (analyze, buffers) " + sql)) {
			for (int i = 0; i < arguments.length; i++) {
				statement.setObject(i + 1, arguments[i]);
			}
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					line(rs.getString(1));
				}
			}
		}
	}

	private static int count(Connection connection, String sql) throws Exception {
		try (ResultSet rs = connection.createStatement().executeQuery(sql)) {
			rs.next();
			return rs.getInt(1);
		}
	}

	private void line(String text) {
		this.report.append(text).append('\n');
	}
}
