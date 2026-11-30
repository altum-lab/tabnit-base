package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 카드 C-24 수용 기준: 데이터베이스의 표 하나를 읽어 판으로 넣는다. 파일로 넣은 것과 결과가 같다 (D7 "소스에서 읽어 오기",
 * D2 AD-492). 규격은 docs/api/openapi.yaml 의 collectSource 다.
 *
 * <p>밖의 데이터베이스는 시험의 PostgreSQL 컨테이너다: 시험용 Pack 의 예시 입력 파일의 행을 그대로 옮긴 표를 둔다. 같은 파일을
 * 다른 Pack 의 사본에 파일로 올린 것과 견준다. 모든 이름과 값은 지어낸 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class SourceCollectionsApiTests {

	private static final RequestPostProcessor OPERATOR = user("col-operator").roles("SYSTEM_OPERATOR");

	private static final RequestPostProcessor DATA_MANAGER = user("col-data").roles("DATA_MANAGER");

	private static final String SECRET = "TABNIT_SOURCE_SECRET_";

	@Autowired
	WebApplicationContext context;

	@Autowired
	DataSource dataSource;

	@Autowired
	AuditLog audit;

	@Autowired
	PostgreSQLContainer postgres;

	@TempDir
	Path temp;

	MockMvc mvc;

	JdbcTemplate jdbc;

	@BeforeEach
	void setUp() {
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
		this.jdbc = new JdbcTemplate(this.dataSource);
		this.jdbc.execute("create schema if not exists c24api");
		// 설치 설정의 비밀 값과 그것을 보낼 수 있는 곳. 실제 설치에서는 환경 변수다.
		String target = "postgresql://" + this.postgres.getHost() + ":" + this.postgres.getMappedPort(5432);
		System.setProperty(SECRET + "COL_DB", this.postgres.getPassword());
		System.setProperty(SECRET + "COL_DB_TARGET", target);
		System.setProperty(SECRET + "COL_DB_WRONG", "wrong-made-up-secret-24");
		System.setProperty(SECRET + "COL_DB_WRONG_TARGET", target);
	}

	@AfterEach
	void clearSecrets() {
		for (String name : new String[] { "COL_DB", "COL_DB_TARGET", "COL_DB_WRONG", "COL_DB_WRONG_TARGET" }) {
			System.clearProperty(SECRET + name);
		}
	}

	/**
	 * CSV 파일의 행을 표로 옮긴다. 열은 모두 글자이고 열의 이름은 파일의 것 그대로다. 행을 넣는 차례는 파일과 거꾸로 해서,
	 * 읽는 차례가 넣은 차례에 기대지 않는 것을 본다.
	 */
	private void tableFrom(String table, Path csv) throws Exception {
		List<String> lines = Files.readAllLines(csv, StandardCharsets.UTF_8);
		List<String> columns = cells(lines.get(0));
		StringBuilder create = new StringBuilder("create table c24api." + table + " (");
		StringBuilder marks = new StringBuilder();
		for (String column : columns) {
			create.append(marks.isEmpty() ? "" : ", ").append('"').append(column).append("\" text");
			marks.append(marks.isEmpty() ? "?" : ", ?");
		}
		this.jdbc.execute("drop table if exists c24api." + table);
		this.jdbc.execute(create.append(")").toString());
		for (int i = lines.size() - 1; i >= 1; i--) {
			if (!lines.get(i).isBlank()) {
				this.jdbc.update("insert into c24api." + table + " values (" + marks + ")", cells(lines.get(i)).toArray());
			}
		}
	}

	/** CSV 의 한 줄을 칸으로 나눈다. 큰따옴표로 감싼 칸의 쉼표와, 둘로 적은 큰따옴표를 안다. 시험의 파일에는 칸 안의 줄바꿈이 없다. */
	private static List<String> cells(String line) {
		List<String> cells = new java.util.ArrayList<>();
		StringBuilder cell = new StringBuilder();
		boolean quoted = false;
		for (int i = 0; i < line.length(); i++) {
			char c = line.charAt(i);
			if (quoted) {
				if (c == '"' && i + 1 < line.length() && line.charAt(i + 1) == '"') {
					cell.append('"');
					i++;
				}
				else if (c == '"') {
					quoted = false;
				}
				else {
					cell.append(c);
				}
			}
			else if (c == '"') {
				quoted = true;
			}
			else if (c == ',') {
				cells.add(cell.toString());
				cell.setLength(0);
			}
			else {
				cell.append(c);
			}
		}
		cells.add(cell.toString());
		return cells;
	}

	private String sourceBody(String packId, String name, String table, String secretName, String orderColumns) {
		return "{ \"packId\": \"" + packId + "\", \"name\": \"" + name + "\", \"kind\": \"DATABASE\", \"databaseKind\": \"POSTGRESQL\","
				+ " \"host\": \"" + this.postgres.getHost() + "\", \"port\": " + this.postgres.getMappedPort(5432) + ", \"database\": \""
				+ this.postgres.getDatabaseName() + "\", \"table\": \"c24api." + table + "\", \"username\": \"" + this.postgres.getUsername()
				+ "\", \"secretName\": \"" + secretName + "\", \"inputSourceId\": \"program\""
				+ (orderColumns == null ? "" : ", \"orderColumns\": " + orderColumns) + " }";
	}

	private String register(String json) throws Exception {
		String body = this.mvc
			.perform(post("/api/v1/sources").contentType(MediaType.APPLICATION_JSON).content(json).with(OPERATOR).with(csrf()))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString();
		return JsonPath.read(body, "$.id");
	}

	private ResultActions collect(String sourceId, String effectiveDate, RequestPostProcessor who) throws Exception {
		return this.mvc.perform(post("/api/v1/source-collections").contentType(MediaType.APPLICATION_JSON)
			.content("{ \"sourceId\": \"" + sourceId + "\"" + (effectiveDate == null ? "" : ", \"effectiveDate\": \"" + effectiveDate + "\"")
					+ " }")
			.with(who)
			.with(csrf()));
	}

	private String upload(String packId, String effectiveDate, Path file) throws Exception {
		return this.mvc
			.perform(multipart("/api/v1/editions")
				.file(new MockMultipartFile("file", file.getFileName().toString(), "text/csv", Files.readAllBytes(file)))
				.param("packId", packId)
				.param("inputSourceId", "program")
				.param("effectiveDate", effectiveDate)
				.with(DATA_MANAGER)
				.with(csrf()))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString();
	}

	/** 그 Pack 에 저장된 것을 Pack 의 이름과 무관하게 적는다: 개체의 키와 유형, 속성 값, 관계. 차례가 정해져 있다. */
	private List<String> stored(String packId) {
		List<String> all = new java.util.ArrayList<>(this.jdbc.queryForList("""
				select 'entity ' || e.entity_type || ' ' || e.entity_key from entity e where e.pack_id = ? order by 1
				""", String.class, packId));
		all.addAll(this.jdbc.queryForList("""
				select 'value ' || e.entity_key || ' ' || v.attribute_name || ' = ' || v.value || ' [' || v.valid_from || ', ' || coalesce(v.valid_to::text, '') || ')'
				  from attribute_value v join entity e on e.id = v.entity_id
				 where e.pack_id = ? order by 1
				""", String.class, packId));
		all.addAll(this.jdbc.queryForList("""
				select 'relation ' || s.entity_key || ' -' || r.relation_type || '-> ' || t.entity_key || ' [' || r.valid_from || ', ' || coalesce(r.valid_to::text, '') || ')'
				  from relation r join entity s on s.id = r.source_entity_id join entity t on t.id = r.target_entity_id
				 where s.pack_id = ? order by 1
				""", String.class, packId));
		return all.stream().map(line -> line.replace(packId, "PACK")).toList();
	}

	// ── 수용 기준: 표 하나를 읽어 판으로 넣는다. 파일로 넣은 것과 결과가 같다 ────────────────

	@Test
	void 표에서_읽어_넣은_판은_같은_내용의_파일을_올린_판과_결과가_같다() throws Exception {
		String byFile = "col-file";
		String bySource = "col-source";
		Path pack = PackCopies.load(this.dataSource, this.temp.resolve("a"), byFile, text -> text);
		PackCopies.load(this.dataSource, this.temp.resolve("b"), bySource, text -> text);
		tableFrom("program_same", pack.resolve("data/program-v1.csv"));
		String sourceId = register(sourceBody(bySource, "program-table", "program_same", "COL_DB", "[\"사업코드\"]"));

		String uploaded = upload(byFile, "2026-01-01", pack.resolve("data/program-v1.csv"));
		String collected = collect(sourceId, "2026-01-01", DATA_MANAGER).andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString();

		assertThat(JsonPath.<String>read(collected, "$.outcome")).isEqualTo("ACCEPTED").isEqualTo(JsonPath.read(uploaded, "$.outcome"));
		assertThat(JsonPath.<Integer>read(collected, "$.editionNo")).isEqualTo(1);
		assertThat(JsonPath.<Integer>read(collected, "$.itemCount")).isEqualTo(JsonPath.<Integer>read(uploaded, "$.itemCount"))
			.isPositive();
		assertThat(JsonPath.<List<?>>read(collected, "$.notices")).hasSameSizeAs(JsonPath.<List<?>>read(uploaded, "$.notices"));
		// 저장된 개체, 속성 값, 관계가 파일로 넣은 것과 같다.
		assertThat(stored(bySource)).isNotEmpty().isEqualTo(stored(byFile));
		// 판의 기록에 소스의 이름이 남는다.
		this.mvc.perform(get("/api/v1/editions").param("packId", bySource).with(DATA_MANAGER))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.editions[0].fileName").value("program-table.csv"));

		// 표가 그대로이면 다시 읽어 와도 판이 생기지 않는다: 같은 표는 같은 글자로 적힌다.
		collect(sourceId, "2026-02-01", DATA_MANAGER).andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("UNCHANGED"));

		// 둘째 판: 표를 둘째 파일의 내용으로 바꾸고 읽어 온 것이 둘째 파일을 올린 것과 같다.
		tableFrom("program_same", pack.resolve("data/program-v2.csv"));
		String uploaded2 = upload(byFile, "2026-03-01", pack.resolve("data/program-v2.csv"));
		String collected2 = collect(sourceId, "2026-03-01", DATA_MANAGER).andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString();
		assertThat(JsonPath.<Integer>read(collected2, "$.editionNo")).isEqualTo(2);
		assertThat(JsonPath.<List<?>>read(collected2, "$.changes")).isNotEmpty().hasSameSizeAs(JsonPath.<List<?>>read(uploaded2, "$.changes"));
		assertThat(JsonPath.<List<String>>read(collected2, "$.changes[*].itemKey"))
			.isEqualTo(JsonPath.<List<String>>read(uploaded2, "$.changes[*].itemKey"));
		assertThat(stored(bySource)).isEqualTo(stored(byFile));
	}

	@Test
	void 읽어_오기는_판_올리기_권한이_지키고_감사_기록에_남는다() throws Exception {
		String packId = "col-audit";
		Path pack = PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		tableFrom("program_audit", pack.resolve("data/program-v1.csv"));
		String sourceId = register(sourceBody(packId, "audited", "program_audit", "COL_DB", "[\"사업코드\"]"));
		long before = this.audit.lastId();

		// 시스템 운영자는 소스를 등록하지만 판을 올리지는 못한다.
		collect(sourceId, "2026-01-01", OPERATOR).andExpect(status().isForbidden());
		collect(sourceId, "2026-01-01", DATA_MANAGER).andExpect(status().isOk());

		AuditRecord done = this.audit.after(before)
			.stream()
			.filter(row -> "collectSource".equals(row.action()) && row.outcome() == AuditOutcome.SUCCESS)
			.findFirst()
			.orElseThrow();
		assertThat(done.actor()).isEqualTo("col-data");
		assertThat(done.target()).contains("sourceId=" + sourceId).contains("effectiveDate=2026-01-01");
		assertThat(done.detail()).contains("rows=").contains("outcome=ACCEPTED").contains("editionId=");
		// 읽어 온 값은 감사 기록에 없다.
		assertThat(done.target() + done.detail()).doesNotContain("P-01").doesNotContain(this.postgres.getPassword() + "-");
		assertThat(this.audit.after(before)).anyMatch(row -> "col-operator".equals(row.actor()) && row.outcome() == AuditOutcome.DENIED);
	}

	// ── 읽어 오지 못하는 경우 ───────────────────────────────────────────────

	@Test
	void 읽어_오지_못하면_까닭을_알리고_판을_만들지_않는다() throws Exception {
		String packId = "col-fail";
		Path pack = PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		tableFrom("program_fail", pack.resolve("data/program-v1.csv"));
		String noOrder = register(sourceBody(packId, "no-order", "program_fail", "COL_DB", null));
		String wrongColumn = register(sourceBody(packId, "wrong-column", "program_fail", "COL_DB", "[\"없는열\"]"));
		String notUnique = register(sourceBody(packId, "not-unique", "program_fail", "COL_DB", "[\"운영여부\"]"));
		String wrongSecret = register(sourceBody(packId, "wrong-secret", "program_fail", "COL_DB_WRONG", "[\"사업코드\"]"));
		String missingTable = register(sourceBody(packId, "missing-table", "no_such_table_24", "COL_DB", "[\"사업코드\"]"));
		long before = this.audit.lastId();

		collect(noOrder, "2026-01-01", DATA_MANAGER).andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.code").value("COLLECTION_ORDER_COLUMNS_MISSING"));
		collect(wrongColumn, "2026-01-01", DATA_MANAGER).andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.code").value("COLLECTION_ORDER_COLUMN_NOT_FOUND"));
		collect(notUnique, "2026-01-01", DATA_MANAGER).andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.code").value("COLLECTION_DUPLICATE_ORDER_KEY"));
		String wrong = collect(wrongSecret, "2026-01-01", DATA_MANAGER).andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.code").value("COLLECTION_AUTH_FAILED"))
			.andReturn()
			.getResponse()
			.getContentAsString();
		assertThat(wrong).doesNotContain("wrong-made-up-secret-24");
		collect(missingTable, "2026-01-01", DATA_MANAGER).andExpect(status().isUnprocessableContent())
			.andExpect(jsonPath("$.code").value("COLLECTION_NOT_FOUND"));

		// 판은 하나도 생기지 않았다. 까닭의 코드가 감사 기록에 남는다.
		this.mvc.perform(get("/api/v1/editions").param("packId", packId).with(DATA_MANAGER))
			.andExpect(jsonPath("$.editions.length()").value(0));
		assertThat(this.audit.after(before)).anyMatch(row -> "collectSource".equals(row.action()) && row.detail() != null
				&& row.detail().contains("collection=DUPLICATE_ORDER_KEY"));
	}

	@Test
	void 틀린_요청과_읽어_올_수_없는_소스는_거부한다() throws Exception {
		String packId = "col-invalid";
		Path pack = PackCopies.load(this.dataSource, this.temp.resolve("csv"), packId, text -> text);
		tableFrom("program_invalid", pack.resolve("data/program-v1.csv"));
		String sourceId = register(sourceBody(packId, "ok", "program_invalid", "COL_DB", "[\"사업코드\"]"));

		collect("999999994", "2026-01-01", DATA_MANAGER).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("SOURCE_NOT_FOUND"));
		collect(sourceId, null, DATA_MANAGER).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MISSING_EFFECTIVE_DATE"));
		collect(sourceId, "2026-02-30", DATA_MANAGER).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_EFFECTIVE_DATE"));
		this.mvc.perform(post("/api/v1/source-collections").contentType(MediaType.APPLICATION_JSON).content("{}").with(DATA_MANAGER).with(csrf()))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MISSING_SOURCE_ID"));
		this.mvc.perform(post("/api/v1/source-collections").contentType(MediaType.APPLICATION_JSON)
			.content("{ \"sourceId\": \"" + sourceId + "\", \"effectiveDate\": \"2026-01-01\", \"table\": \"pg_shadow\" }")
			.with(DATA_MANAGER)
			.with(csrf())).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_COLLECTION"));

		// REST API 의 소스는 매핑이 JSON 인 입력 자료에만 넣는다 (이 입력 자료의 매핑은 CSV 다).
		String rest = JsonPath.read(this.mvc
			.perform(post("/api/v1/sources").contentType(MediaType.APPLICATION_JSON)
				.content("{ \"packId\": \"" + packId + "\", \"name\": \"rest\", \"kind\": \"REST_API\", \"url\": \"https://api.example.invalid/rows\","
						+ " \"inputSourceId\": \"program\" }")
				.with(OPERATOR)
				.with(csrf()))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString(), "$.id");
		collect(rest, "2026-01-01", DATA_MANAGER).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("SOURCE_FORMAT_MISMATCH"));

		// 쓰지 않는 소스에서는 읽어 오지 않는다.
		this.mvc.perform(post("/api/v1/source-updates").contentType(MediaType.APPLICATION_JSON)
			.content(sourceBody(packId, "ok", "program_invalid", "COL_DB", "[\"사업코드\"]").replace("{ ",
					"{ \"id\": \"" + sourceId + "\", \"version\": 0, \"enabled\": false, "))
			.with(OPERATOR)
			.with(csrf())).andExpect(status().isOk()).andExpect(jsonPath("$.orderColumns[0]").value("사업코드"));
		collect(sourceId, "2026-01-01", DATA_MANAGER).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SOURCE_DISABLED"));

		// 매핑이 CSV 를 받지 않는 입력 자료에는 넣지 못한다.
		String jsonPack = "col-json";
		PackCopies.load(this.dataSource, this.temp.resolve("json"), jsonPack,
				text -> text.replace("tabnit:fileFormat tabnit:Csv ;", "tabnit:fileFormat tabnit:Json ;"));
		String jsonSource = register(sourceBody(jsonPack, "json-mapping", "program_invalid", "COL_DB", "[\"사업코드\"]"));
		collect(jsonSource, "2026-01-01", DATA_MANAGER).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("SOURCE_FORMAT_MISMATCH"));
	}

	@Test
	void 차례를_정하는_열은_등록하고_고칠_때_적고_틀린_꼴은_거부한다() throws Exception {
		String packId = "col-order";
		PackCopies.load(this.dataSource, this.temp, packId, text -> text);

		this.mvc.perform(post("/api/v1/sources").contentType(MediaType.APPLICATION_JSON)
			.content(sourceBody(packId, "two", "t", "COL_DB", "[\"사업코드\", \"사업명\"]"))
			.with(OPERATOR)
			.with(csrf()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.orderColumns.length()").value(2))
			.andExpect(jsonPath("$.orderColumns[1]").value("사업명"));
		// 적지 않으면 빈 목록이다 (등록은 된다. 읽어 오려면 있어야 한다).
		this.mvc.perform(post("/api/v1/sources").contentType(MediaType.APPLICATION_JSON)
			.content(sourceBody(packId, "none", "t", "COL_DB", null))
			.with(OPERATOR)
			.with(csrf())).andExpect(status().isOk()).andExpect(jsonPath("$.orderColumns.length()").value(0));
		for (String wrong : new String[] { "\"사업코드\"", "[1]", "[\"a,b\"]", "[\"a\", \"a\"]", "[\"\"]" }) {
			this.mvc.perform(post("/api/v1/sources").contentType(MediaType.APPLICATION_JSON)
				.content(sourceBody(packId, "wrong", "t", "COL_DB", wrong))
				.with(OPERATOR)
				.with(csrf()))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_SOURCE"))
				.andExpect(jsonPath("$.field").value("orderColumns"));
		}
		this.mvc.perform(get("/api/v1/sources").param("packId", packId).with(DATA_MANAGER))
			.andExpect(jsonPath("$.sources.length()").value(2))
			.andExpect(jsonPath("$.sources[1].orderColumns[0]").value("사업코드"));
	}
}
