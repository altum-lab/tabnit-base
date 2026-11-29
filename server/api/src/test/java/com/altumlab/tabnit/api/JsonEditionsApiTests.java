package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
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

/**
 * C-18 수용 기준: JSON 으로 받는 입력 자료에 표 모양의 JSON 파일을 올리면 판이 되고, 같은 내용의 CSV 판과 같은 결과를 낸다.
 * 틀린 곳은 어느 항목인지 알린다 (D6 7절 "JSON 파일", D7 5절, D2 AD-478, AD-482).
 *
 * <p>시험용 Pack 의 사본에서 입력 자료 하나의 매핑을 JSON 으로 바꿔 쓴다. JSON 파일은 그 Pack 의 CSV 자료를 옮겨 이
 * 시험이 만든다. 견주는 CSV 의 결과는 고치지 않은 사본에 같은 자료를 올린 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class JsonEditionsApiTests {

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
	void JSON_두_판을_올리면_판이_되고_같은_내용의_CSV_두_판과_바뀐_항목과_값이_같다() throws Exception {
		Path pack = loadWithJsonGuideline("js-up");
		PackCopies.load(this.dataSource, this.temp.resolve("csv"), "js-csv", text -> text);

		upload("js-up", "2026-01-01", "guideline-v1.json", fromCsv(pack.resolve("data/guideline-v1.csv"), false))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.outcome").value("ACCEPTED"))
			.andExpect(jsonPath("$.editionNo").value(1))
			.andExpect(jsonPath("$.itemCount").value(3))
			.andExpect(jsonPath("$.notices", hasSize(0)));
		String json = upload("js-up", "2026-02-01", "guideline-v2.json", fromCsv(pack.resolve("data/guideline-v2.csv"), false))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.editionNo").value(2))
			.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

		upload("js-csv", "2026-01-01", "guideline-v1.csv", Files.readAllBytes(pack.resolve("data/guideline-v1.csv")))
			.andExpect(status().isOk());
		String csv = upload("js-csv", "2026-02-01", "guideline-v2.csv", Files.readAllBytes(pack.resolve("data/guideline-v2.csv")))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

		// 항목의 키, 종류, 값의 앞뒤가 CSV 로 올린 것과 같다. 변동 이벤트의 식별자는 Pack 이 달라 견주지 않는다.
		for (String path : List.of("$.itemCount", "$.changes[*].itemKey", "$.changes[*].kind",
				"$.changes[*].changedValues[*].attribute", "$.changes[*].changedValues[*].before",
				"$.changes[*].changedValues[*].after", "$.notices")) {
			assertThat(JsonPath.<Object>read(json, path)).as(path).isEqualTo(JsonPath.<Object>read(csv, path));
		}
		assertThat(JsonPath.<List<Object>>read(json, "$.changes")).hasSize(3);
	}

	@Test
	void 수를_수로_적은_JSON_도_글자로_적은_것과_같은_판이_된다() throws Exception {
		Path pack = loadWithJsonGuideline("js-typed");

		upload("js-typed", "2026-01-01", "a.json", fromCsv(pack.resolve("data/guideline-v1.csv"), false)).andExpect(status().isOk());
		// 둘째 판: 같은 내용인데 수를 따옴표 없이 적었다. 파일의 바이트가 달라 새 판이지만 바뀐 항목은 없다.
		upload("js-typed", "2026-02-01", "b.json", fromCsv(pack.resolve("data/guideline-v1.csv"), true))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.outcome").value("ACCEPTED"))
			.andExpect(jsonPath("$.notices", hasSize(0)))
			.andExpect(jsonPath("$.changes", hasSize(0)));
	}

	@Test
	void 틀린_행은_건너뛰고_어느_항목인지_알린다() throws Exception {
		loadWithJsonGuideline("js-rows");

		upload("js-rows", "2026-01-01", "a.json",
				("[{\"지침번호\":\"G-91\",\"제목\":\"지어낸 기준 하나\",\"점검주기일\":30},"
						+ "{\"지침번호\":\"G-92\",\"제목\":\"지어낸 기준 둘\",\"점검주기일\":[30]},"
						+ "\"객체가 아니다\","
						+ "{\"지침번호\":\"G-94\",\"제목\":\"지어낸 기준 넷\",\"제목\":\"겹친 이름\",\"점검주기일\":30}]")
					.getBytes(StandardCharsets.UTF_8))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.itemCount").value(1))
			.andExpect(jsonPath("$.notices", hasSize(3)))
			.andExpect(jsonPath("$.notices[*].kind").value(org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.is("SKIPPED_ROW"))))
			.andExpect(jsonPath("$.notices[?(@.rowNo == 2)].code").value("NESTED_VALUE"))
			.andExpect(jsonPath("$.notices[?(@.rowNo == 2)].message").value(org.hamcrest.Matchers.hasItem(containsString("점검주기일"))))
			.andExpect(jsonPath("$.notices[?(@.rowNo == 3)].code").value("NOT_AN_OBJECT"))
			.andExpect(jsonPath("$.notices[?(@.rowNo == 4)].code").value("DUPLICATE_NAME"))
			.andExpect(jsonPath("$.notices[?(@.rowNo == 4)].message").value(org.hamcrest.Matchers.hasItem(containsString("제목"))));
	}

	@Test
	void JSON_으로_받는_입력_자료에_다른_파일을_올리면_받아들이지_않고_무엇을_하면_되는지_알린다() throws Exception {
		Path pack = loadWithJsonGuideline("js-wrong");

		upload("js-wrong", "2026-01-01", "guideline-v1.csv", Files.readAllBytes(pack.resolve("data/guideline-v1.csv")))
			.andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.code").value("EDITION_REJECTED"))
			.andExpect(jsonPath("$.reasonCode").value("NOT_JSON"))
			.andExpect(jsonPath("$.detail").value(containsString("JSON")));
		upload("js-wrong", "2026-01-01", "a.json", "{\"items\":[]}".getBytes(StandardCharsets.UTF_8))
			.andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reasonCode").value("JSON_NOT_A_LIST"))
			.andExpect(jsonPath("$.detail").value(containsString("목록")));
		upload("js-wrong", "2026-01-01", "a.json", "[]".getBytes(StandardCharsets.UTF_8))
			.andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reasonCode").value("JSON_NO_ROWS"));
		// 매핑이 쓰는 열이 어느 객체에도 없으면 없는 열을 알린다.
		upload("js-wrong", "2026-01-01", "a.json", "[{\"지침번호\":\"G-91\"}]".getBytes(StandardCharsets.UTF_8))
			.andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.reasonCode").value("MISSING_COLUMN"));
	}

	@Test
	void 입력_자료의_목록과_Pack_의_정의가_파일의_종류를_JSON_으로_알린다() throws Exception {
		loadWithJsonGuideline("js-list");

		this.mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/pack-definition")
				.param("packId", "js-list"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.inputSources[?(@.inputSourceId == 'guideline')].fileFormat").value("JSON"));
	}

	// ── 도우미 ───────────────────────────────────────────────────

	/** 시험용 Pack 의 사본을 적재한다. 입력 자료 guideline 의 매핑만 JSON 으로 받게 고친다. */
	private Path loadWithJsonGuideline(String packId) throws IOException {
		String csv = "tabnit:fileFormat tabnit:Csv ;";
		return PackCopies.load(this.dataSource, this.temp, packId, text -> {
			if (!text.contains("tabnit:inputSourceId \"guideline\" ;")) {
				return text;
			}
			if (!text.contains(csv)) {
				throw new IllegalStateException("시험용 Pack 의 guideline 매핑에 \"" + csv + "\" 가 없습니다. 이 시험이 고칠 곳이 없어졌습니다.");
			}
			return text.replace(csv, "tabnit:fileFormat tabnit:Json ;");
		});
	}

	private ResultActions upload(String packId, String effectiveDate, String fileName, byte[] content) throws Exception {
		return this.mvc.perform(multipart("/api/v1/editions").file(new MockMultipartFile("file", fileName, "application/json", content))
			.param("packId", packId)
			.param("inputSourceId", "guideline")
			.param("effectiveDate", effectiveDate));
	}

	/**
	 * 쉼표와 따옴표가 없는 단순한 CSV 를 표 모양의 JSON 으로 옮긴다.
	 *
	 * @param numbers 숫자만 든 값을 따옴표 없이 수로 적는가
	 */
	private static byte[] fromCsv(Path csv, boolean numbers) throws IOException {
		List<String> lines = Files.readAllLines(csv, StandardCharsets.UTF_8).stream().filter(line -> !line.isBlank()).toList();
		String[] names = lines.get(0).split(",", -1);
		StringBuilder out = new StringBuilder("[");
		for (int r = 1; r < lines.size(); r++) {
			String[] cells = lines.get(r).split(",", -1);
			out.append(r == 1 ? "" : ",").append("\n  {");
			for (int c = 0; c < names.length; c++) {
				boolean number = numbers && !cells[c].isEmpty() && cells[c].chars().allMatch(ch -> ch >= '0' && ch <= '9');
				out.append(c == 0 ? "" : ", ").append('"').append(names[c]).append("\": ")
					.append(number ? cells[c] : "\"" + cells[c] + "\"");
			}
			out.append('}');
		}
		return out.append("\n]\n").toString().getBytes(StandardCharsets.UTF_8);
	}
}
