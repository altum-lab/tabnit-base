package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.altumlab.tabnit.common.AuditLog;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * C-37 수용 기준 (D2 AD-558 의 (7), AD-562, D7 5절 "읽지 못한 행"): 읽지 못해 건너뛴 행이 목록에 보이고, 확인으로 닫거나
 * 같은 입력 자료에 새 전체 판이 들어오면 닫힌다. 규격은 docs/api/openapi.yaml 의 listUnreadableRows,
 * acknowledgeUnreadableRow 다. 권한의 줄은 RolesApiTests 가 본다.
 *
 * <p>시험용 Pack 의 사본을 쓴다. 시험마다 Pack 의 식별자를 바꾼다. 모든 이름과 값은 지어낸 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class UnreadableRowsApiTests {

	/** 2행: 읽힌다. 3행: 점검 주기가 수가 아니다. 4행: 키가 비었다. */
	private static final String UNREADABLE = """
			지침번호,제목,점검주기일
			G-01,방문 건강 관리 운영 기준,30
			G-02,감염병 대응 교육 운영 기준,많음
			,이름 없는 기준,10
			""";

	private static final String FIXED = """
			지침번호,제목,점검주기일
			G-01,방문 건강 관리 운영 기준,30
			G-02,감염병 대응 교육 운영 기준,60
			""";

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
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context).build();
	}

	@Test
	void 읽지_못한_행이_까닭과_함께_목록에_보이고_확인하면_닫히며_새_전체_판이_들어오면_남은_것이_닫힌다() throws Exception {
		String packId = "ur-api-flow";
		PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		upload(packId, "2026-01-01", UNREADABLE).andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("ACCEPTED"));
		String edition = packId + "|guideline|1";

		// 행 번호 순이다. 까닭은 그 판의 알림과 같은 코드와 문구다. 이름표는 Pack 의 것이다.
		this.mvc.perform(get("/api/v1/unreadable-rows").param("packId", packId)).andExpect(status().isOk())
			.andExpect(jsonPath("$.packId").value(packId))
			.andExpect(jsonPath("$.status").doesNotExist())
			.andExpect(jsonPath("$.total").value(2))
			.andExpect(jsonPath("$.rows", hasSize(2)))
			.andExpect(jsonPath("$.rows[0].id").value(edition + "|3"))
			.andExpect(jsonPath("$.rows[0].inputSourceId").value("guideline"))
			.andExpect(jsonPath("$.rows[0].inputSourceLabel").isNotEmpty())
			.andExpect(jsonPath("$.rows[0].editionId").value(edition))
			.andExpect(jsonPath("$.rows[0].editionNo").value(1))
			.andExpect(jsonPath("$.rows[0].effectiveDate").value("2026-01-01"))
			.andExpect(jsonPath("$.rows[0].rowNo").value(3))
			.andExpect(jsonPath("$.rows[0].status").value("PENDING"))
			.andExpect(jsonPath("$.rows[0].canAcknowledge").value(true))
			.andExpect(jsonPath("$.rows[0].acknowledgedBy").doesNotExist())
			.andExpect(jsonPath("$.rows[0].reasons", hasSize(1)))
			.andExpect(jsonPath("$.rows[0].reasons[0].kind").value("SKIPPED_ROW"))
			.andExpect(jsonPath("$.rows[0].reasons[0].code").value("INVALID_VALUE"))
			.andExpect(jsonPath("$.rows[0].reasons[0].detail").value("많음"))
			.andExpect(jsonPath("$.rows[0].reasons[0].message", containsString("3")))
			.andExpect(jsonPath("$.rows[1].rowNo").value(4))
			.andExpect(jsonPath("$.rows[1].reasons[0].code").value("BLANK_KEY"));

		// 확인한다: 누가, 언제, 사유가 남는다. 감사 기록에는 사유가 남지 않는다.
		long mark = this.audit.lastId();
		acknowledge("{ \"unreadableRowId\": \"" + edition + "|3\", \"note\": \"원본을 고쳐 다음 판에 넣는다\" }").andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("ACKNOWLEDGED"))
			.andExpect(jsonPath("$.acknowledgedBy").value("ur-reviewer"))
			.andExpect(jsonPath("$.acknowledgedAt").isNotEmpty())
			.andExpect(jsonPath("$.note").value("원본을 고쳐 다음 판에 넣는다"))
			.andExpect(jsonPath("$.canAcknowledge").value(false));
		assertThat(this.audit.after(mark).stream().map(row -> row.action() + " " + row.target() + " " + row.detail()).toList())
			.anySatisfy(line -> assertThat(line).startsWith("acknowledgeUnreadableRow").contains(edition + "|3").contains("packId=" + packId)
				.contains("status=ACKNOWLEDGED").doesNotContain("원본을 고쳐"));
		// 두 번 확인할 수 없다.
		acknowledge("{ \"unreadableRowId\": \"" + edition + "|3\" }").andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("UNREADABLE_ROW_ALREADY_CLOSED"))
			.andExpect(jsonPath("$.detail", containsString("ACKNOWLEDGED")));
		// 상태로 거른다.
		this.mvc.perform(get("/api/v1/unreadable-rows").param("packId", packId).param("status", "PENDING")).andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("PENDING"))
			.andExpect(jsonPath("$.total").value(1))
			.andExpect(jsonPath("$.rows[0].rowNo").value(4));

		// 고친 전체 판이 들어온다: 판정하지 않은 4행이 닫힌다. 확인한 3행은 확인한 채다.
		upload(packId, "2026-03-01", FIXED).andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("ACCEPTED"));
		this.mvc.perform(get("/api/v1/unreadable-rows").param("packId", packId)).andExpect(status().isOk())
			.andExpect(jsonPath("$.total").value(2))
			.andExpect(jsonPath("$.rows[0].status").value("ACKNOWLEDGED"))
			.andExpect(jsonPath("$.rows[1].status").value("SUPERSEDED"))
			.andExpect(jsonPath("$.rows[1].closedByEditionId").value(packId + "|guideline|2"))
			.andExpect(jsonPath("$.rows[1].canAcknowledge").value(false));
		acknowledge("{ \"unreadableRowId\": \"" + edition + "|4\" }").andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("UNREADABLE_ROW_ALREADY_CLOSED"))
			.andExpect(jsonPath("$.detail", containsString("SUPERSEDED")));
	}

	@Test
	void 틀린_요청은_어느_항목이_틀렸는지와_함께_거부한다() throws Exception {
		String packId = "ur-api-bad";
		PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		upload(packId, "2026-01-01", UNREADABLE).andExpect(status().isOk());
		String id = packId + "|guideline|1|3";

		this.mvc.perform(get("/api/v1/unreadable-rows")).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MISSING_PACK_ID"));
		this.mvc.perform(get("/api/v1/unreadable-rows").param("packId", "ur-api-none")).andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("PACK_NOT_FOUND"));
		this.mvc.perform(get("/api/v1/unreadable-rows").param("packId", packId).param("status", "APPROVED"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_STATUS"))
			.andExpect(jsonPath("$.field").value("status"));
		this.mvc.perform(get("/api/v1/unreadable-rows").param("packId", packId).param("limit", "0")).andExpect(status().isBadRequest());

		acknowledge("{}").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MISSING_UNREADABLE_ROW_ID"));
		acknowledge("{ \"unreadableRowId\": 3 }").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MISSING_UNREADABLE_ROW_ID"));
		acknowledge("{ \"unreadableRowId\": \"" + id + "\", \"note\": 3 }").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_NOTE"));
		acknowledge("{ \"unreadableRowId\": \"" + id + "\", \"note\": \"" + "가".repeat(1001) + "\" }").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_NOTE"));
		// 없는 행, 읽힌 행 (건너뛴 것이 아니다), 모양이 틀린 id.
		for (String missing : new String[] { packId + "|guideline|1|9", packId + "|guideline|1|2", packId + "|guideline|7|3", "모양이-틀림" }) {
			acknowledge("{ \"unreadableRowId\": \"" + missing + "\" }").andExpect(status().isNotFound())
				.andExpect(jsonPath("$.code").value("UNREADABLE_ROW_NOT_FOUND"));
		}
		// 아무것도 바뀌지 않았다.
		this.mvc.perform(get("/api/v1/unreadable-rows").param("packId", packId).param("status", "PENDING")).andExpect(status().isOk())
			.andExpect(jsonPath("$.total").value(2));
	}

	private ResultActions upload(String packId, String effectiveDate, String csv) throws Exception {
		return this.mvc.perform(multipart("/api/v1/editions")
			.file(new MockMultipartFile("file", "guideline.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8)))
			.param("packId", packId)
			.param("inputSourceId", "guideline")
			.param("effectiveDate", effectiveDate));
	}

	private ResultActions acknowledge(String body) throws Exception {
		return this.mvc.perform(post("/api/v1/unreadable-row-acknowledgements").contentType(MediaType.APPLICATION_JSON)
			.content(body)
			.principal(new TestingAuthenticationToken("ur-reviewer", "x")));
	}

}
