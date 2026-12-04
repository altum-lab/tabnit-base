package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * 관계가 많이 저장된 Pack 에서 관계를 하나씩 등록하고 끝내는 데 드는 시간을 잰다 (카드 C-27, C-32, C-33 이 더한 질의의
 * 실행 계획을 개발 DB 에서 보지 못했다: 대신 큰 자료에서 시간을 잰다, D2 AD-549).
 *
 * <p><b>시험이 아니라 재는 것이다</b>: 보통의 빌드에서는 돌지 않는다. 환경 변수 {@code TABNIT_MEASURE_RELATIONS=yes} 를
 * 주고 이 클래스만 돌린다. 잰 값을 적을 뿐 느리다고 실패로 끝나지 않는다. 실패로 끝나는 것은 재지 못했을 때다 (요청이
 * 거부됐다).
 *
 * <p>시험용 Pack 의 사본 둘에 파일의 판으로 관계를 넣는다 (작은 것과 그 열 배). 지침마다 사업 마흔 개에 적용한다. 그 뒤에
 * 재는 것: 새 관계 하나의 등록, 같은 출발의 관계 마흔 개를 끝내는 "바꾸는 등록", 관계 하나의 끝내기, 그리고 등록과 끝내기가
 * 있은 뒤의 파일의 판 (한 줄을 뺀 것). 더 재는 모양 둘 (D2 AD-551): 한 개체에 관계가 몰린 것, 끝내기가 많이 쌓인 것. 잰 시간에는 그 변동을 영향 범위와 조치까지 처리하는 것이 들어 있다. 모든 이름과
 * 값은 지어낸 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "TABNIT_MEASURE_RELATIONS", matches = "yes")
class RelationRegistrationMeasure {

	/** 지침 하나가 적용되는 사업의 수. */
	private static final int PER_GUIDELINE = 40;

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

	@Test
	void 관계가_많을_때_등록과_끝내기에_드는_시간을_잰다() throws Exception {
		List<String> report = new ArrayList<>();
		if ("ends10k".equals(System.getenv("TABNIT_MEASURE_RELATIONS_ONLY"))) {
			// 끝내기를 1만 번 쌓는다 (D2 AD-554): 판을 넣을 때마다 그 Pack 의 등록의 기록을 모두 읽는 곳이 드러나는지 본다.
			report.add("끝내기를 1만 번 쌓았을 때 (시험용 Pack 의 사본, 지침 하나가 사업 " + PER_GUIDELINE + "개에 적용된다)");
			report.addAll(measureManyEnds("rm-ends10k", 500, 10_000));
			Path only = Path.of("build", "relation-registration-measure-ends10k.txt");
			Files.createDirectories(only.getParent());
			Files.write(only, report, StandardCharsets.UTF_8);
			report.forEach(System.out::println);
			return;
		}
		report.add("관계의 등록과 끝내기를 잰 값 (시험용 Pack 의 사본, 지침 하나가 사업 " + PER_GUIDELINE + "개에 적용된다)");
		for (int guidelines : "entities".equals(System.getenv("TABNIT_MEASURE_RELATIONS_ONLY")) ? List.<Integer>of() : List.of(50, 500)) {
			report.addAll(measure("rm-" + guidelines, guidelines));
		}
		if (!"entities".equals(System.getenv("TABNIT_MEASURE_RELATIONS_ONLY"))) {
			report.addAll(measureHub("rm-hub", 4_000));
			report.addAll(measureManyEnds("rm-ends", 500, 1_000));
		}
		report.addAll(measureManyEntities("rm-entities", 1_000));
		Path out = Path.of("build", "relation-registration-measure.txt");
		Files.createDirectories(out.getParent());
		Files.write(out, report, StandardCharsets.UTF_8);
		report.forEach(System.out::println);
	}

	private List<String> measure(String packId, int guidelines) throws Exception {
		int programs = guidelines * 2;
		PackCopies.load(this.dataSource, this.temp, packId, text -> text);

		StringBuilder programCsv = new StringBuilder("사업코드,사업명,운영여부,연간목표인원,연계사업코드\n");
		for (int p = 0; p < programs; p++) {
			programCsv.append("P-").append(p).append(",지어낸 사업 ").append(p).append(",예,100,\n");
		}
		StringBuilder guidelineCsv = new StringBuilder("지침번호,제목,점검주기일\n");
		for (int g = 0; g < guidelines; g++) {
			guidelineCsv.append("G-").append(g).append(",지어낸 지침 ").append(g).append(",30\n");
		}
		// 지침 g 는 사업 g, g+1, …, g+39 에 적용한다 (사업의 수로 나눈 나머지).
		List<String> pairs = new ArrayList<>();
		for (int g = 0; g < guidelines; g++) {
			for (int k = 0; k < PER_GUIDELINE; k++) {
				pairs.add("G-" + g + ",P-" + ((g + k) % programs));
			}
		}
		String relationCsv = "지침번호,사업코드\n" + String.join("\n", pairs) + "\n";

		double setUp = seconds(() -> {
			accepted(upload(packId, "program", "2026-01-01", programCsv.toString()));
			accepted(upload(packId, "guideline", "2026-01-01", guidelineCsv.toString()));
			accepted(upload(packId, "guideline-program", "2026-01-01", relationCsv));
		});

		List<String> lines = new ArrayList<>();
		lines.add("");
		lines.add(String.format("저장된 관계 %,d건 (지침 %,d, 사업 %,d). 파일의 판 셋을 넣는 데 %.1f초 (재는 것의 준비다)", pairs.size(),
				guidelines, programs, setUp));

		// 새 관계 하나: 지침 0 을 아직 적용하지 않는 사업 (40번째)에 적용한다.
		lines.add(String.format("  새 관계 하나의 등록: %.2f초", seconds(() -> created(json("/api/v1/relations",
				registration(packId, "G-0", "P-" + PER_GUIDELINE, false, "2026-02-01"))))));
		// 바꾸는 등록: 지침 1 은 이제 사업 하나에만 적용한다. 그 지침의 관계가 모두 끝난다.
		lines.add(String.format("  바꾸는 등록 (같은 출발의 관계 %d건을 끝낸다): %.2f초", PER_GUIDELINE, seconds(() -> created(
				json("/api/v1/relations", registration(packId, "G-1", "P-1", true, "2026-02-01"))))));
		// 끝내기 하나: 지침 2 의 사업 2 에의 적용을 끝낸다.
		lines.add(String.format("  관계 하나의 끝내기: %.2f초", seconds(() -> created(json("/api/v1/relation-ends",
				"{ \"packId\": \"" + packId + "\", \"relationType\": \"지침적용\", \"from\": { \"entityType\": \"운영지침\", \"key\": \"G-2\" },"
						+ " \"to\": { \"entityType\": \"의료사업\", \"key\": \"P-2\" }, \"effectiveDate\": \"2026-02-01\" }")))));
		// 그 뒤의 파일의 판: 맨 끝의 한 줄을 뺀 것. 등록과 끝내기가 막아 둔 관계를 가려내며 넣는다.
		String next = "지침번호,사업코드\n" + String.join("\n", pairs.subList(0, pairs.size() - 1)) + "\n";
		lines.add(String.format("  그 뒤의 파일의 판 (%,d줄, 한 줄을 뺐다): %.1f초", pairs.size() - 1,
				seconds(() -> accepted(upload(packId, "guideline-program", "2026-03-01", next)))));
		return lines;
	}

	/** 한 개체에 관계가 몰린 모양: 지침 하나가 사업 모두에 적용된다 (D2 AD-551). */
	private List<String> measureHub(String packId, int programs) throws Exception {
		PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		StringBuilder programCsv = new StringBuilder("사업코드,사업명,운영여부,연간목표인원,연계사업코드\n");
		List<String> pairs = new ArrayList<>();
		// 마지막 사업 하나는 적용하지 않고 남긴다: 새 관계의 등록에 쓴다.
		for (int p = 0; p < programs; p++) {
			programCsv.append("P-").append(p).append(",지어낸 사업 ").append(p).append(",예,100,\n");
			if (p < programs - 1) {
				pairs.add("G-0,P-" + p);
			}
		}
		double setUp = seconds(() -> {
			accepted(upload(packId, "program", "2026-01-01", programCsv.toString()));
			accepted(upload(packId, "guideline", "2026-01-01", "지침번호,제목,점검주기일\nG-0,지어낸 지침 0,30\n"));
			accepted(upload(packId, "guideline-program", "2026-01-01", "지침번호,사업코드\n" + String.join("\n", pairs) + "\n"));
		});
		List<String> lines = new ArrayList<>();
		lines.add("");
		lines.add(String.format("한 개체에 몰린 관계 %,d건 (지침 하나, 사업 %,d). 파일의 판 셋을 넣는 데 %.1f초 (재는 것의 준비다)", pairs.size(),
				programs, setUp));
		lines.add(String.format("  그 개체에서 새 관계 하나의 등록: %.2f초", seconds(() -> created(json("/api/v1/relations",
				registration(packId, "G-0", "P-" + (programs - 1), false, "2026-02-01"))))));
		lines.add(String.format("  그 개체의 관계 하나의 끝내기: %.2f초", seconds(() -> created(json("/api/v1/relation-ends",
				"{ \"packId\": \"" + packId + "\", \"relationType\": \"지침적용\", \"from\": { \"entityType\": \"운영지침\", \"key\": \"G-0\" },"
						+ " \"to\": { \"entityType\": \"의료사업\", \"key\": \"P-2\" }, \"effectiveDate\": \"2026-02-01\" }")))));
		lines.add(String.format("  바꾸는 등록 (그 개체의 관계 %,d건을 모두 끝낸다): %.1f초", pairs.size(), seconds(() -> created(
				json("/api/v1/relations", registration(packId, "G-0", "P-1", true, "2026-03-01"))))));
		return lines;
	}

	/** 끝내기가 많이 쌓인 뒤의 파일의 판: 끝내기를 하나씩 여러 번 한 뒤, 한 줄을 뺀 파일의 판을 넣는다 (D2 AD-551). */
	private List<String> measureManyEnds(String packId, int guidelines, int ends) throws Exception {
		int programs = guidelines * 2;
		PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		StringBuilder programCsv = new StringBuilder("사업코드,사업명,운영여부,연간목표인원,연계사업코드\n");
		for (int p = 0; p < programs; p++) {
			programCsv.append("P-").append(p).append(",지어낸 사업 ").append(p).append(",예,100,\n");
		}
		StringBuilder guidelineCsv = new StringBuilder("지침번호,제목,점검주기일\n");
		List<String> pairs = new ArrayList<>();
		for (int g = 0; g < guidelines; g++) {
			guidelineCsv.append("G-").append(g).append(",지어낸 지침 ").append(g).append(",30\n");
			for (int k = 0; k < PER_GUIDELINE; k++) {
				pairs.add("G-" + g + ",P-" + ((g + k) % programs));
			}
		}
		accepted(upload(packId, "program", "2026-01-01", programCsv.toString()));
		accepted(upload(packId, "guideline", "2026-01-01", guidelineCsv.toString()));
		accepted(upload(packId, "guideline-program", "2026-01-01", "지침번호,사업코드\n" + String.join("\n", pairs) + "\n"));

		// 지침마다 앞의 관계 몇을 끝낸다 (지침 g 의 사업 g, g+1, …): 끝내기의 수를 지침의 수로 나눈 만큼씩이다.
		int perGuideline = ends / guidelines;
		double first = 0;
		double last = 0;
		double middle = 0;
		long started = System.nanoTime();
		for (int i = 0; i < ends; i++) {
			int g = i / perGuideline;
			int p = (g + i % perGuideline) % programs;
			String body = "{ \"packId\": \"" + packId + "\", \"relationType\": \"지침적용\", \"from\": { \"entityType\": \"운영지침\","
					+ " \"key\": \"G-" + g + "\" }, \"to\": { \"entityType\": \"의료사업\", \"key\": \"P-" + p
					+ "\" }, \"effectiveDate\": \"2026-02-01\" }";
			double one = seconds(() -> created(json("/api/v1/relation-ends", body)));
			if (i < 10) {
				first += one;
			}
			if (i >= ends - 10) {
				last += one;
			}
			if (i >= ends / 2 - 5 && i < ends / 2 + 5) {
				middle += one;
			}
		}
		double all = (System.nanoTime() - started) / 1e9;
		List<String> lines = new ArrayList<>();
		lines.add("");
		lines.add(String.format("저장된 관계 %,d건에서 끝내기를 하나씩 %,d번 (모두 %.1f초)", pairs.size(), ends, all));
		lines.add(String.format("  처음 열 번의 평균: %.3f초, 가운데 열 번의 평균: %.3f초, 마지막 열 번의 평균: %.3f초", first / 10,
				middle / 10, last / 10));
		// 느는 까닭을 수로 본다: 끝내기마다 등록의 입력 자료에 판이 하나 생기고, 그 판은 앞 판의 항목을 모두 이어 적는다.
		// 재는 것이라 link 의 표를 바로 센다 (제품의 코드는 이렇게 읽지 않는다).
		org.springframework.jdbc.core.JdbcTemplate jdbc = new org.springframework.jdbc.core.JdbcTemplate(this.dataSource);
		String direct = "direct-relation:%";
		lines.add(String.format("  등록의 입력 자료에 생긴 판 %,d개, 그 판들의 항목 %,d줄, 항목이 만든 것 %,d줄",
				jdbc.queryForObject("select count(*) from edition where pack_id = ? and input_source_id like ?", Long.class, packId,
						direct),
				jdbc.queryForObject("select count(*) from edition_item i join edition e on e.id = i.edition_id"
						+ " where e.pack_id = ? and e.input_source_id like ?", Long.class, packId, direct),
				jdbc.queryForObject("select count(*) from edition_item_output o join edition e on e.id = o.edition_id"
						+ " where e.pack_id = ? and e.input_source_id like ?", Long.class, packId, direct)));
		String next = "지침번호,사업코드\n" + String.join("\n", pairs.subList(0, pairs.size() - 1)) + "\n";
		lines.add(String.format("  그 뒤의 파일의 판 (%,d줄, 한 줄을 뺐다. 끝낸 %,d건은 파일에 그대로 있다): %.1f초", pairs.size() - 1, ends,
				seconds(() -> accepted(upload(packId, "guideline-program", "2026-03-01", next)))));
		return lines;
	}

	/** 개체를 하나씩 여러 번 등록한다 (D2 AD-553): 관계의 등록과 같은 변경 묶음의 길이다. */
	private List<String> measureManyEntities(String packId, int entities) throws Exception {
		PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		double first = 0;
		double last = 0;
		long started = System.nanoTime();
		for (int i = 0; i < entities; i++) {
			String body = "{ \"packId\": \"" + packId + "\", \"entityType\": \"의료사업\", \"key\": \"P-" + i
					+ "\", \"values\": { \"사업명\": \"지어낸 사업 " + i + "\" }, \"effectiveDate\": \"2026-02-01\" }";
			double one = seconds(() -> created(json("/api/v1/entities", body)));
			if (i < 10) {
				first += one;
			}
			if (i >= entities - 10) {
				last += one;
			}
		}
		double all = (System.nanoTime() - started) / 1e9;
		org.springframework.jdbc.core.JdbcTemplate jdbc = new org.springframework.jdbc.core.JdbcTemplate(this.dataSource);
		List<String> lines = new ArrayList<>();
		lines.add("");
		lines.add(String.format("빈 Pack 에 개체를 하나씩 %,d번 등록 (모두 %.1f초)", entities, all));
		lines.add(String.format("  처음 열 번의 평균: %.3f초, 마지막 열 번의 평균: %.3f초", first / 10, last / 10));
		lines.add(String.format("  등록의 입력 자료에 생긴 판 %,d개, 그 판들의 항목 %,d줄, 항목이 만든 것 %,d줄",
				jdbc.queryForObject("select count(*) from edition where pack_id = ? and input_source_id like 'direct:%'", Long.class,
						packId),
				jdbc.queryForObject("select count(*) from edition_item i join edition e on e.id = i.edition_id"
						+ " where e.pack_id = ? and e.input_source_id like 'direct:%'", Long.class, packId),
				jdbc.queryForObject("select count(*) from edition_item_output o join edition e on e.id = o.edition_id"
						+ " where e.pack_id = ? and e.input_source_id like 'direct:%'", Long.class, packId)));
		return lines;
	}

	private static String registration(String packId, String guideline, String program, boolean replace, String date) {
		return "{ \"packId\": \"" + packId + "\", \"relationType\": \"지침적용\", \"from\": { \"entityType\": \"운영지침\", \"key\": \""
				+ guideline + "\" }, \"to\": { \"entityType\": \"의료사업\", \"key\": \"" + program + "\" }, \"replaceExisting\": "
				+ replace + ", \"effectiveDate\": \"" + date + "\" }";
	}

	private interface Step {

		void run() throws Exception;

	}

	private static double seconds(Step step) throws Exception {
		long started = System.nanoTime();
		step.run();
		return (System.nanoTime() - started) / 1e9;
	}

	private MockHttpServletResponse json(String path, String body) throws Exception {
		return this.mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().getResponse();
	}

	private MockHttpServletResponse upload(String packId, String inputSourceId, String effectiveDate, String csv)
			throws Exception {
		return this.mvc
			.perform(multipart("/api/v1/editions")
				.file(new MockMultipartFile("file", "자료.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8)))
				.param("packId", packId)
				.param("inputSourceId", inputSourceId)
				.param("effectiveDate", effectiveDate))
			.andReturn()
			.getResponse();
	}

	private static void created(MockHttpServletResponse response) throws Exception {
		assertThat(response.getStatus()).as(head(response)).isIn(200, 201);
	}

	private static void accepted(MockHttpServletResponse response) throws Exception {
		assertThat(response.getStatus()).as(head(response)).isEqualTo(200);
		assertThat(response.getContentAsString(StandardCharsets.UTF_8)).as(head(response)).contains("\"outcome\":\"ACCEPTED\"");
	}

	private static String head(MockHttpServletResponse response) throws Exception {
		String body = response.getContentAsString(StandardCharsets.UTF_8);
		return body.substring(0, Math.min(400, body.length()));
	}

}
