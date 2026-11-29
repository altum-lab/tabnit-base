package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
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
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * 카드 B-20: 규칙이 조치의 기한을 대상의 날짜 속성에서 센다 (D8 2절, 4절, D7, D2 AD-437). 입력에서 출력까지 본다:
 * Pack 을 적재하고, 판을 올리고, Pack 정의와 조치의 API 가 주는 것을 본다.
 *
 * <p>시험용 Pack 의 사본을 쓴다: 규칙 0002 (협력기관에 안내) 의 기한을 고친다. 기대하는 기한은 입력 파일의 날짜에서 따로
 * 센다. 모든 이름과 값은 지어낸 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class DueFromApiTests {

	private static final RequestPostProcessor OFFICER = user("due-officer").roles(TestRoles.OFFICER_NAMES);

	/** 시험용 Pack 의 규칙 0002 의 기한. 규칙 파일에 한 번 있어야 한다. */
	private static final String DUE = "tabnit:dueInDays 30 .";

	/** 시험용 Pack 의 처음 자료. 시나리오의 앞 여섯 단계와 같다. */
	private static final String[][] FIRST = { { "program", "program-v1.csv" }, { "guideline", "guideline-v1.csv" },
			{ "guideline-program", "guideline-program-v1.csv" }, { "partner-health", "partner-health-v1.csv" },
			{ "partner-private", "partner-private-v1.csv" }, { "team", "team-v1.csv" } };

	@Autowired
	WebApplicationContext context;

	@Autowired
	DataSource dataSource;

	@TempDir
	Path temp;

	MockMvc mvc;

	@BeforeEach
	void setUp() {
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
	}

	@Test
	void 영향_대상의_날짜에서_거꾸로_센_기한이_조치에_담기고_Pack_정의에_세는_곳이_보인다() throws Exception {
		String packId = "due-from-target";
		Path pack = load(packId, "tabnit:dueInDays -7 ;\n    tabnit:dueFromSubject tabnit:ImpactTarget ;\n"
				+ "    tabnit:dueFromProperty ex:협약일 .");

		upload(packId, "guideline", "2026-03-01", pack.resolve("data/guideline-v2.csv")).andExpect(status().isOk());
		upload(packId, "guideline-program", "2026-03-01", pack.resolve("data/guideline-program-v2.csv"))
			.andExpect(status().isOk());

		// Pack 정의: 고친 규칙에는 세는 곳이, 고치지 않은 규칙에는 없다.
		this.mvc.perform(get("/api/v1/pack-definition").param("packId", packId).with(OFFICER))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.rules[?(@.ruleNo == '0002')].dueInDays").value(-7))
			.andExpect(jsonPath("$.rules[?(@.ruleNo == '0002')].dueFromSubject").value("IMPACT_TARGET"))
			.andExpect(jsonPath("$.rules[?(@.ruleNo == '0002')].dueFromProperty").value("협약일"))
			.andExpect(jsonPath("$.rules[?(@.ruleNo == '0001')].dueInDays").value(14))
			// 세는 곳이 없으면 두 항목은 null 로 온다 (빠지지 않는다).
			.andExpect(jsonPath("$.rules[?(@.ruleNo == '0001' && @.dueFromSubject == null)]", hasSize(1)))
			.andExpect(jsonPath("$.rules[?(@.ruleNo == '0001' && @.dueFromProperty == null)]", hasSize(1)))
			.andExpect(jsonPath("$.rules[?(@.ruleNo == '0002' && @.dueFromSubject == null)]", hasSize(0)));

		// 조치: 규칙 0002 의 기한은 그 협력기관의 협약일의 7일 전이다. 판의 적용일(2026-03-01)보다 앞이어도 그대로다.
		Map<String, LocalDate> agreedOn = agreedOn(pack);
		String body = this.mvc
			.perform(get("/api/v1/actions").param("packId", packId).param("limit", "200")
				.with(OFFICER))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString(StandardCharsets.UTF_8);
		List<Map<String, Object>> actions = JsonPath.read(body, "$.actions[?(@.ruleNo == '0002')]");
		assertThat(actions).isNotEmpty();
		for (Map<String, Object> action : actions) {
			@SuppressWarnings("unchecked")
			String key = (String) ((Map<String, Object>) action.get("target")).get("entityKey");
			assertThat(agreedOn).as("협약일을 모르는 대상 %s", key).containsKey(key);
			assertThat(action.get("dueDate")).as("대상 %s 의 기한", key).isEqualTo(agreedOn.get(key).minusDays(7).toString());
			assertThat(LocalDate.parse((String) action.get("dueDate"))).isBefore(LocalDate.parse("2026-03-01"));
		}
		// 고치지 않은 규칙은 판의 적용일에서 센다.
		List<String> plain = JsonPath.read(body, "$.actions[?(@.ruleNo == '0001')].dueDate");
		assertThat(plain).isNotEmpty().containsOnly("2026-03-15");
	}

	@Test
	void 세는_날짜에_값이_없으면_그_변동은_처리되지_않고_까닭이_보인다() throws Exception {
		String packId = "due-from-missing";
		// 변동 대상(운영지침)에는 협약일이 없다.
		Path pack = load(packId, "tabnit:dueInDays -7 ;\n    tabnit:dueFromSubject tabnit:ChangeTarget ;\n"
				+ "    tabnit:dueFromProperty ex:협약일 .");

		upload(packId, "guideline", "2026-03-01", pack.resolve("data/guideline-v2.csv")).andExpect(status().isOk());

		String body = this.mvc.perform(get("/api/v1/unprocessed-changes").param("packId", packId).with(OFFICER))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString(StandardCharsets.UTF_8);
		List<Map<String, Object>> failures = JsonPath.read(body, "$.changes[*].processing.failures[*]");
		assertThat(failures).isNotEmpty().allSatisfy(failure -> {
			assertThat(failure.get("ruleNo")).isEqualTo("0002");
			assertThat(failure.get("code")).isEqualTo("DUE_DATE_SOURCE_MISSING");
			assertThat(failure.get("attributeName")).isEqualTo("협약일");
			// 값이 없는 것은 변동 대상인 운영지침이다.
			assertThat((String) failure.get("entityId")).contains("운영지침");
		});
		// 실패한 변동의 조치는 하나도 저장되지 않는다.
		List<String> unprocessed = JsonPath.read(body, "$.changes[*].changeEventId");
		String actions = this.mvc
			.perform(get("/api/v1/actions").param("packId", packId).param("limit", "200")
				.with(OFFICER))
			.andReturn()
			.getResponse()
			.getContentAsString(StandardCharsets.UTF_8);
		List<String> stored = JsonPath.read(actions, "$.actions[*].changeEventId");
		assertThat(stored).doesNotContainAnyElementsOf(unprocessed);
	}

	/** 규칙 0002 의 기한을 고친 사본을 적재하고 처음 자료를 넣는다. */
	private Path load(String packId, String due) throws Exception {
		String rules = Files.readString(PackCopies.SOURCE.resolve("rules/rules.ttl"), StandardCharsets.UTF_8);
		assertThat(rules).as("시험용 Pack 의 규칙 파일에 고칠 곳이 한 번 있어야 한다: " + DUE).containsOnlyOnce(DUE);
		Path pack = PackCopies.load(this.dataSource, this.temp, packId, text -> text.replace(DUE, due));
		for (String[] first : FIRST) {
			upload(packId, first[0], "2026-01-01", pack.resolve("data/" + first[1])).andExpect(status().isOk());
		}
		return pack;
	}

	/** 협력기관의 키와 협약일. 입력 파일에서 따로 읽는다 (yyyy.M.d). */
	private static Map<String, LocalDate> agreedOn(Path pack) throws Exception {
		DateTimeFormatter pattern = DateTimeFormatter.ofPattern("uuuu.M.d");
		Map<String, LocalDate> byKey = new TreeMap<>();
		for (String file : new String[] { "partner-health-v1.csv", "partner-private-v1.csv" }) {
			List<String> lines = Files.readAllLines(pack.resolve("data/" + file), StandardCharsets.UTF_8);
			List<String> header = List.of(lines.get(0).split(",", -1));
			for (String line : lines.subList(1, lines.size())) {
				String[] cells = line.split(",", -1);
				byKey.put(cells[header.indexOf("기관코드")], LocalDate.parse(cells[header.indexOf("협약일")], pattern));
			}
		}
		return byKey;
	}

	private ResultActions upload(String packId, String inputSourceId, String effectiveDate, Path file) throws Exception {
		return this.mvc.perform(multipart("/api/v1/editions")
			.file(new MockMultipartFile("file", file.getFileName().toString(), "text/csv", Files.readAllBytes(file)))
			.param("packId", packId)
			.param("inputSourceId", inputSourceId)
			.param("effectiveDate", effectiveDate)
			.with(OFFICER)
			.with(csrf()));
	}

}
