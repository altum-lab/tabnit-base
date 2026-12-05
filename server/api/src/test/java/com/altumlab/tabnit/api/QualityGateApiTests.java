package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.altumlab.tabnit.core.AttributeValueQuery;
import com.altumlab.tabnit.core.EntityQuery;
import com.altumlab.tabnit.link.ChangeEventStatus;
import com.altumlab.tabnit.link.EditionKind;
import com.altumlab.tabnit.link.EditionRecords;
import com.altumlab.tabnit.link.QuarantineStatus;
import com.altumlab.tabnit.link.QuarantinedRows;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDate;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * C-22 수용 기준: Pack 이 정한 산식으로 점수를 매겨 기준에 못 미치는 행은 넣지 않고 격리한다. 관리자가 판정한다. 풀린
 * 행은 변경 묶음으로 들어온다 (D7 5절 "품질 게이트와 격리", D2 AD-471, AD-496). 규격은 docs/api/openapi.yaml 의
 * listQuarantinedRows, decideQuarantinedRow 다.
 *
 * <p>시험용 Pack 의 사본에 격리의 기준 하나를 적어 적재한다 (운영지침 목록에 0.85). 그 Pack 의 제약: 운영지침은 제목이
 * 있어야 하고 점검 주기는 1 이상이다. 시험마다 Pack 의 식별자를 바꾼다. 모든 이름과 값은 지어낸 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class QualityGateApiTests {

	/** 2행: 지켰다. 3행: 점검 주기가 0 이다 (0.50). 4행: 제목이 없고 점검 주기가 0 이다 (0.00). */
	private static final String DEFECTS = """
			지침번호,제목,점검주기일
			G-01,방문 건강 관리 운영 기준,30
			G-02,감염병 대응 교육 운영 기준,0
			G-03,,0
			""";

	@Autowired
	WebApplicationContext context;

	@Autowired
	DataSource dataSource;

	@Autowired
	com.altumlab.tabnit.common.UserAccounts accounts;

	@Autowired
	com.altumlab.tabnit.rules.ActionNotifications notifications;

	@TempDir
	Path temp;

	MockMvc mvc;

	@BeforeEach
	void setUp() {
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context).build();
	}

	// ── 격리와 판정 ─────────────────────────────────────────────

	@Test
	void 기준에_못_미치는_행은_격리되고_승인하면_변경_묶음으로_들어와_변동이_처리되며_반려하면_들어오지_않는다() throws Exception {
		String packId = "qg-flow";
		load(packId);

		// Pack 의 정의에 기준이 보인다. 적지 않은 입력 자료는 null 이다.
		this.mvc.perform(get("/api/v1/pack-definition").param("packId", packId))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.inputSources[?(@.inputSourceId == 'guideline')].qualityThreshold").value(0.85))
			.andExpect(jsonPath("$.inputSources[?(@.inputSourceId == 'team')].qualityThreshold").value((Object) null));
		// 돌려 보기: 올리면 격리될 행과 점수가 보인다. 저장하지 않는다.
		this.mvc
			.perform(multipart("/api/v1/mapping-tests").file(file(DEFECTS))
				.param("packId", packId)
				.param("inputSourceId", "guideline")
				.param("effectiveDate", "2026-01-01"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.outcome").value("WOULD_ACCEPT"))
			.andExpect(jsonPath("$.itemCount").value(1))
			.andExpect(jsonPath("$.quarantinedRows", hasSize(2)))
			.andExpect(jsonPath("$.quarantinedRows[0].rowNo").value(3))
			.andExpect(jsonPath("$.quarantinedRows[0].score").value(0.5))
			.andExpect(jsonPath("$.quarantinedRows[1].rowNo").value(4))
			.andExpect(jsonPath("$.quarantinedRows[1].score").value(0.0));
		assertThat(new QuarantinedRows(this.dataSource).count(packId, null)).isZero();

		// 올린다: 한 행만 들어가고 두 행은 격리된다.
		upload(packId, "2026-01-01", DEFECTS).andExpect(status().isOk())
			.andExpect(jsonPath("$.outcome").value("ACCEPTED"))
			.andExpect(jsonPath("$.itemCount").value(1))
			.andExpect(jsonPath("$.quarantinedRows", hasSize(2)))
			.andExpect(jsonPath("$.quarantinedRows[0].rowNo").value(3))
			.andExpect(jsonPath("$.quarantinedRows[0].itemKey").value("G-02"))
			.andExpect(jsonPath("$.quarantinedRows[0].score").value(0.5))
			.andExpect(jsonPath("$.quarantinedRows[0].threshold").value(0.85))
			.andExpect(jsonPath("$.quarantinedRows[0].failedAttributes", hasSize(1)))
			.andExpect(jsonPath("$.quarantinedRows[0].failedAttributes[0].name").value("점검주기일"))
			.andExpect(jsonPath("$.quarantinedRows[0].failedAttributes[0].label").isNotEmpty())
			.andExpect(jsonPath("$.quarantinedRows[1].itemKey").value("G-03"))
			.andExpect(jsonPath("$.quarantinedRows[1].failedAttributes", hasSize(2)))
			.andExpect(jsonPath("$.notices", hasSize(2)))
			.andExpect(jsonPath("$.notices[0].kind").value("QUARANTINED_ROW"))
			.andExpect(jsonPath("$.notices[0].code").value("BELOW_THRESHOLD"))
			.andExpect(jsonPath("$.notices[0].message", containsString("격리")))
			// 문구는 사람이 읽는 글이다: 값의 적는 법 (score=…)이 그대로 들지 않는다.
			.andExpect(jsonPath("$.notices[0].message", containsString("점수 0.50, 기준 0.85, 제약을 어긴 속성: 점검주기일")))
			.andExpect(jsonPath("$.notices[1].message", containsString("제약을 어긴 속성: 점검주기일, 지침제목")))
			.andExpect(jsonPath("$.notices[0].message", org.hamcrest.Matchers.not(containsString("score="))));
		assertThat(new EntityQuery(this.dataSource).find(packId + "|운영지침|G-02")).isEmpty();
		// 지난 판을 다시 열어도 격리한 행이 보인다.
		this.mvc.perform(get("/api/v1/edition").param("editionId", packId + "|guideline|1"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.quarantinedRows", hasSize(2)))
			.andExpect(jsonPath("$.quarantinedRows[1].score").value(0.0));

		// 목록: 행의 칸과 지금 내릴 수 있는 판정.
		this.mvc.perform(get("/api/v1/quarantined-rows").param("packId", packId))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.packId").value(packId))
			.andExpect(jsonPath("$.status").value((Object) null))
			.andExpect(jsonPath("$.total").value(2))
			.andExpect(jsonPath("$.rows", hasSize(2)))
			.andExpect(jsonPath("$.rows[0].id").value(packId + "|guideline|1|3"))
			.andExpect(jsonPath("$.rows[0].inputSourceId").value("guideline"))
			.andExpect(jsonPath("$.rows[0].inputSourceLabel").value("운영지침 목록"))
			.andExpect(jsonPath("$.rows[0].editionNo").value(1))
			.andExpect(jsonPath("$.rows[0].effectiveDate").value("2026-01-01"))
			.andExpect(jsonPath("$.rows[0].status").value("PENDING"))
			.andExpect(jsonPath("$.rows[0].cells", hasSize(3)))
			.andExpect(jsonPath("$.rows[0].cells[2].column").value("점검주기일"))
			.andExpect(jsonPath("$.rows[0].cells[2].value").value("0"))
			.andExpect(jsonPath("$.rows[0].decidedBy").value((Object) null))
			.andExpect(jsonPath("$.rows[0].allowedDecisions", hasSize(2)));

		// 승인: 그 판의 적용일로 변경 묶음 하나가 되어 들어오고, 변동이 처리된다.
		this.accounts.create("qg-watcher", "qg-password-0123456789", java.util.Set.of(com.altumlab.tabnit.common.Role.RULE_MANAGER),
				java.time.Instant.parse("2026-07-01T00:00:00Z"));
		decide("{ \"quarantinedRowId\": \"qg-flow|guideline|1|3\", \"decision\": \"APPROVE\", \"note\": \"현장에서 확인했다\" }")
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.row.status").value("APPROVED"))
			.andExpect(jsonPath("$.row.decidedBy").value("qg-reviewer"))
			.andExpect(jsonPath("$.row.decidedAt").isNotEmpty())
			.andExpect(jsonPath("$.row.note").value("현장에서 확인했다"))
			.andExpect(jsonPath("$.row.releasedEditionId").value(packId + "|guideline|2"))
			.andExpect(jsonPath("$.row.allowedDecisions", hasSize(0)))
			.andExpect(jsonPath("$.released.outcome").value("ACCEPTED"))
			.andExpect(jsonPath("$.released.editionId").value(packId + "|guideline|2"))
			.andExpect(jsonPath("$.released.changeEventIds", hasSize(1)))
			.andExpect(jsonPath("$.released.processingNotStarted").value(false));
		// 승인해 넣은 판에서 변동이 나왔다: 판 올리기와 같게 규칙 관리자에게 알린다 (카드 E-35, D2 AD-560).
		assertThat(this.notifications.inbox("qg-watcher", false, 0, 200).items())
			.filteredOn(item -> (packId + "|guideline|2").equals(item.editionId()))
			.singleElement()
			.satisfies(item -> {
				assertThat(item.kind()).isEqualTo(com.altumlab.tabnit.rules.ActionNotification.Kind.CHANGE_DETECTED);
				assertThat(item.actor()).isEqualTo("qg-reviewer");
			});
		EditionRecords editions = new EditionRecords(this.dataSource);
		assertThat(editions.findEdition(packId + "|guideline|2").orElseThrow().kind()).isEqualTo(EditionKind.PARTIAL);
		assertThat(editions.findEdition(packId + "|guideline|2").orElseThrow().effectiveDate()).isEqualTo(LocalDate.parse("2026-01-01"));
		assertThat(editions.changeEvents(packId + "|guideline|2")).singleElement()
			.satisfies(event -> assertThat(event.status()).isEqualTo(ChangeEventStatus.PROCESSED));
		assertThat(new AttributeValueQuery(this.dataSource)
			.valueAsOf(packId + "|운영지침|G-02", "점검주기일", LocalDate.parse("2026-01-01"))
			.orElseThrow()
			.value()).isEqualTo("0");

		// 반려: 들어오지 않는다. 사유는 적지 않아도 된다.
		decide("{ \"quarantinedRowId\": \"qg-flow|guideline|1|4\", \"decision\": \"REJECT\" }").andExpect(status().isOk())
			.andExpect(jsonPath("$.row.status").value("REJECTED"))
			.andExpect(jsonPath("$.row.note").value((Object) null))
			.andExpect(jsonPath("$.released").value((Object) null));
		assertThat(new EntityQuery(this.dataSource).find(packId + "|운영지침|G-03")).isEmpty();
		// 두 번 판정하지 못한다.
		for (String again : new String[] { "qg-flow|guideline|1|3", "qg-flow|guideline|1|4" }) {
			decide("{ \"quarantinedRowId\": \"" + again + "\", \"decision\": \"APPROVE\" }").andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("QUARANTINE_ALREADY_DECIDED"))
				.andExpect(jsonPath("$.field").value("quarantinedRowId"));
		}
		assertThat(editions.latestEdition(packId, "guideline").orElseThrow().editionNo()).isEqualTo(2);
		// 상태로 거른다.
		this.mvc.perform(get("/api/v1/quarantined-rows").param("packId", packId).param("status", "PENDING"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("PENDING"))
			.andExpect(jsonPath("$.total").value(0))
			.andExpect(jsonPath("$.rows", hasSize(0)));
		this.mvc.perform(get("/api/v1/quarantined-rows").param("packId", packId).param("status", "REJECTED").param("limit", "1"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.total").value(1))
			.andExpect(jsonPath("$.limit").value(1))
			.andExpect(jsonPath("$.rows[0].itemKey").value("G-03"));
		// 감사 기록: 누가 무엇을 판정했고 어느 판이 됐는가. 사유는 남기지 않는다.
		assertThat(new JdbcTemplate(this.dataSource).queryForList(
				"select detail from audit_log where action = 'decideQuarantinedRow' and target like ? order by id", String.class,
				"quarantinedRowId=" + packId + "|guideline|1|%"))
			.contains("decision=APPROVE; status=APPROVED; outcome=ACCEPTED; editionId=" + packId + "|guideline|2")
			.contains("decision=REJECT; status=REJECTED")
			.noneMatch(detail -> detail != null && detail.contains("현장에서"));
	}

	@Test
	void 새_판이_들어오면_앞_판의_격리는_닫혀_승인할_수_없고_기준이_없는_입력_자료는_격리하지_않는다() throws Exception {
		String packId = "qg-close";
		load(packId);
		upload(packId, "2026-01-01", DEFECTS).andExpect(status().isOk());

		// 새 판: G-02 가 고쳐져 왔다. G-03 은 그대로다 (새로 격리된다).
		upload(packId, "2026-02-01", "지침번호,제목,점검주기일\nG-01,방문 건강 관리 운영 기준,30\nG-02,감염병 대응 교육 운영 기준,90\nG-03,,0\n")
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.quarantinedRows", hasSize(1)))
			.andExpect(jsonPath("$.changes", hasSize(1)));

		decide("{ \"quarantinedRowId\": \"qg-close|guideline|1|3\", \"decision\": \"APPROVE\" }").andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("QUARANTINE_ALREADY_DECIDED"))
			.andExpect(jsonPath("$.detail", containsString("SUPERSEDED")));
		this.mvc.perform(get("/api/v1/quarantined-rows").param("packId", packId))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.rows", hasSize(3)))
			// 뒤의 판부터다.
			.andExpect(jsonPath("$.rows[0].id").value("qg-close|guideline|2|4"))
			.andExpect(jsonPath("$.rows[0].status").value("PENDING"))
			.andExpect(jsonPath("$.rows[1].status").value("SUPERSEDED"))
			.andExpect(jsonPath("$.rows[1].closedByEditionId").value("qg-close|guideline|2"))
			.andExpect(jsonPath("$.rows[1].allowedDecisions", hasSize(0)));
		assertThat(new AttributeValueQuery(this.dataSource)
			.valueAsOf(packId + "|운영지침|G-02", "점검주기일", LocalDate.parse("2026-02-01"))
			.orElseThrow()
			.value()).isEqualTo("90");

		// 기준을 적지 않은 사본: 제약을 어긴 행도 지금처럼 들어가고, 위반으로 보고된다 (D2 AD-92).
		PackCopies.load(this.dataSource, this.temp, "qg-open", text -> text);
		upload("qg-open", "2026-01-01", DEFECTS).andExpect(status().isOk())
			.andExpect(jsonPath("$.itemCount").value(3))
			.andExpect(jsonPath("$.quarantinedRows", hasSize(0)))
			.andExpect(jsonPath("$.notices", hasSize(0)));
		assertThat(new QuarantinedRows(this.dataSource).count("qg-open", QuarantineStatus.PENDING)).isZero();
		this.mvc.perform(get("/api/v1/constraint-violations").param("packId", "qg-open").param("asOf", "2026-01-01"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.violations", hasSize(3)));
	}

	// ── 틀린 요청 ────────────────────────────────────────────────

	@Test
	void 틀린_요청은_어느_항목이_틀렸는지와_함께_거부한다() throws Exception {
		String packId = "qg-bad";
		load(packId);
		upload(packId, "2026-01-01", DEFECTS).andExpect(status().isOk());
		String id = packId + "|guideline|1|3";

		// 판정.
		decide("{ \"decision\": \"APPROVE\" }").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MISSING_QUARANTINED_ROW_ID"))
			.andExpect(jsonPath("$.field").value("quarantinedRowId"));
		decide("{ \"quarantinedRowId\": 3, \"decision\": \"APPROVE\" }").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MISSING_QUARANTINED_ROW_ID"));
		for (String decision : new String[] { "\"approve\"", "\"HOLD\"", "null", "true" }) {
			decide("{ \"quarantinedRowId\": \"" + id + "\", \"decision\": " + decision + " }").andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_DECISION"))
				.andExpect(jsonPath("$.field").value("decision"));
		}
		decide("{ \"quarantinedRowId\": \"" + id + "\" }").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_DECISION"));
		for (String note : new String[] { "12", "[\"사유\"]", "\"" + "가".repeat(1001) + "\"", "\"가\\u0000나\"", "\"\\ud800\"" }) {
			decide("{ \"quarantinedRowId\": \"" + id + "\", \"decision\": \"REJECT\", \"note\": " + note + " }")
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_NOTE"))
				.andExpect(jsonPath("$.field").value("note"));
		}
		for (String missing : new String[] { packId + "|guideline|1|9", "없는 것", "가\\u0000나", "\\ud800", "x".repeat(1001) }) {
			decide("{ \"quarantinedRowId\": \"" + missing + "\", \"decision\": \"REJECT\" }").andExpect(status().isNotFound())
				.andExpect(jsonPath("$.code").value("QUARANTINED_ROW_NOT_FOUND"));
		}
		// 아무것도 바뀌지 않았다. 1,000자의 사유는 받는다.
		assertThat(new QuarantinedRows(this.dataSource).count(packId, QuarantineStatus.PENDING)).isEqualTo(2);
		decide("{ \"quarantinedRowId\": \"" + id + "\", \"decision\": \"REJECT\", \"note\": \"" + "가".repeat(1000) + "\" }")
			.andExpect(status().isOk());

		// 목록.
		this.mvc.perform(get("/api/v1/quarantined-rows")).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MISSING_PACK_ID"));
		this.mvc.perform(get("/api/v1/quarantined-rows").param("packId", "없는-pack")).andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("PACK_NOT_FOUND"));
		for (String status : new String[] { "pending", "HELD", "" }) {
			this.mvc.perform(get("/api/v1/quarantined-rows").param("packId", packId).param("status", status))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_STATUS"))
				.andExpect(jsonPath("$.field").value("status"));
		}
		this.mvc.perform(get("/api/v1/quarantined-rows").param("packId", packId).param("limit", "0"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_LIMIT"));
		this.mvc.perform(get("/api/v1/quarantined-rows").param("packId", packId).param("offset", "-1"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_OFFSET"));
		// 격리된 행이 없는 Pack: 빈 목록이다.
		PackCopies.load(this.dataSource, this.temp, "qg-empty", text -> text);
		this.mvc.perform(get("/api/v1/quarantined-rows").param("packId", "qg-empty"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.total").value(0))
			.andExpect(jsonPath("$.rows", hasSize(0)));
	}

	// ── 판정을 남겨 다음에 자동으로 처리한다 (카드 C-29, D7 5절 "남긴 판정", D2 AD-531) ───────────────

	@Test
	void 판정을_남기면_같은_행이_다시_왔을_때_자동으로_승인하거나_반려하고_어느_판정에서_왔는지_보이며_끄면_다시_격리한다()
			throws Exception {
		String packId = "qg-remember";
		load(packId);
		upload(packId, "2026-01-01", DEFECTS).andExpect(status().isOk());
		String approveId = packId + "|guideline|1|3";
		String rejectId = packId + "|guideline|1|4";

		// 승인을 남긴다, 반려를 남긴다. 답에 남긴 판정이 온다.
		String approved = decide("{ \"quarantinedRowId\": \"" + approveId + "\", \"decision\": \"APPROVE\", \"remember\": true }")
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.row.status").value("APPROVED"))
			.andExpect(jsonPath("$.rule.decision").value("APPROVED"))
			.andExpect(jsonPath("$.rule.itemKey").value("G-02"))
			.andExpect(jsonPath("$.rule.sourceRowId").value(approveId))
			.andExpect(jsonPath("$.rule.createdBy").value("qg-reviewer"))
			.andExpect(jsonPath("$.rule.active").value(true))
			.andExpect(jsonPath("$.rule.appliedCount").value(0))
			.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		int approveRule = com.jayway.jsonpath.JsonPath.read(approved, "$.rule.id");
		String rejected = decide("{ \"quarantinedRowId\": \"" + rejectId + "\", \"decision\": \"REJECT\", \"remember\": true }")
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.rule.decision").value("REJECTED"))
			.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		int rejectRule = com.jayway.jsonpath.JsonPath.read(rejected, "$.rule.id");
		// 남기지 않은 판정의 답에는 없다 (아래의 다른 시험이 본다: rule 은 null).

		// 남긴 판정의 목록: 최근에 남긴 것부터.
		this.mvc.perform(get("/api/v1/quarantine-rules").param("packId", packId))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.total").value(2))
			.andExpect(jsonPath("$.rules[0].id").value(rejectRule))
			.andExpect(jsonPath("$.rules[0].inputSourceId").value("guideline"))
			.andExpect(jsonPath("$.rules[0].inputSourceLabel").isString())
			.andExpect(jsonPath("$.rules[1].id").value(approveRule))
			.andExpect(jsonPath("$.rules[1].disabledBy").value(org.hamcrest.Matchers.nullValue()));

		// 다음 판: 두 행이 같은 값으로 다시 왔다 (첫 행만 고쳤다). 기다리는 줄이 생기지 않는다.
		String next = DEFECTS.replace("방문 건강 관리 운영 기준", "고친 운영 기준");
		upload(packId, "2026-02-01", next).andExpect(status().isOk())
			.andExpect(jsonPath("$.outcome").value("ACCEPTED"))
			.andExpect(jsonPath("$.quarantinedRows", hasSize(2)))
			.andExpect(jsonPath("$.quarantinedRows[0].itemKey").value("G-02"))
			.andExpect(jsonPath("$.quarantinedRows[0].status").value("AUTO_APPROVED"))
			.andExpect(jsonPath("$.quarantinedRows[0].ruleId").value(approveRule))
			.andExpect(jsonPath("$.quarantinedRows[1].status").value("AUTO_REJECTED"))
			.andExpect(jsonPath("$.quarantinedRows[1].ruleId").value(rejectRule));
		this.mvc.perform(get("/api/v1/quarantined-rows").param("packId", packId).param("status", "PENDING"))
			.andExpect(jsonPath("$.total").value(0));
		this.mvc.perform(get("/api/v1/quarantined-rows").param("packId", packId).param("status", "AUTO_APPROVED"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.total").value(1))
			.andExpect(jsonPath("$.rows[0].itemKey").value("G-02"))
			.andExpect(jsonPath("$.rows[0].ruleId").value(approveRule))
			.andExpect(jsonPath("$.rows[0].decidedBy").value(org.hamcrest.Matchers.nullValue()))
			.andExpect(jsonPath("$.rows[0].decidedAt").isString())
			// 자동으로 처리한 줄은 사람이 다시 판정하지 못한다.
			.andExpect(jsonPath("$.rows[0].allowedDecisions", hasSize(0)));
		this.mvc.perform(get("/api/v1/quarantine-rules").param("packId", packId))
			.andExpect(jsonPath("$.rules[0].appliedCount").value(1))
			.andExpect(jsonPath("$.rules[1].appliedCount").value(1));

		// 승인의 것을 끈다: 누가 언제 껐는지가 남는다. 두 번 끄지 못한다.
		update("{ \"ruleId\": " + approveRule + ", \"active\": false }").andExpect(status().isOk())
			.andExpect(jsonPath("$.id").value(approveRule))
			.andExpect(jsonPath("$.active").value(false))
			.andExpect(jsonPath("$.disabledBy").value("qg-reviewer"))
			.andExpect(jsonPath("$.disabledAt").isString());
		update("{ \"ruleId\": " + approveRule + ", \"active\": false }").andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("QUARANTINE_RULE_ALREADY_DISABLED"));

		// 그 다음 판: 끈 쪽의 행은 다시 격리되어 사람을 기다리고, 켜 둔 쪽은 여전히 자동으로 반려된다.
		upload(packId, "2026-03-01", next.replace("고친 운영 기준", "다시 고친 운영 기준")).andExpect(status().isOk())
			.andExpect(jsonPath("$.quarantinedRows[0].itemKey").value("G-02"))
			.andExpect(jsonPath("$.quarantinedRows[0].status").value("PENDING"))
			.andExpect(jsonPath("$.quarantinedRows[0].ruleId").value(org.hamcrest.Matchers.nullValue()))
			.andExpect(jsonPath("$.quarantinedRows[1].status").value("AUTO_REJECTED"));
	}

	@Test
	void 남긴_판정의_틀린_요청은_어느_항목이_틀렸는지와_함께_거부한다() throws Exception {
		String packId = "qg-remember-bad";
		load(packId);
		upload(packId, "2026-01-01", DEFECTS).andExpect(status().isOk());
		String id = packId + "|guideline|1|3";

		// 남길지는 참·거짓이다. 틀리면 판정하지 않는다.
		decide("{ \"quarantinedRowId\": \"" + id + "\", \"decision\": \"REJECT\", \"remember\": \"yes\" }")
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REMEMBER"))
			.andExpect(jsonPath("$.field").value("remember"));
		this.mvc.perform(get("/api/v1/quarantined-rows").param("packId", packId).param("status", "PENDING"))
			.andExpect(jsonPath("$.total").value(2));
		// 남기지 않은 판정의 답에는 남긴 판정이 없다.
		decide("{ \"quarantinedRowId\": \"" + id + "\", \"decision\": \"REJECT\" }").andExpect(status().isOk())
			.andExpect(jsonPath("$.rule").value(org.hamcrest.Matchers.nullValue()));
		this.mvc.perform(get("/api/v1/quarantine-rules").param("packId", packId)).andExpect(jsonPath("$.total").value(0))
			.andExpect(jsonPath("$.rules", hasSize(0)));

		this.mvc.perform(get("/api/v1/quarantine-rules")).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MISSING_PACK_ID"));
		this.mvc.perform(get("/api/v1/quarantine-rules").param("packId", "없는-pack")).andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("PACK_NOT_FOUND"));
		this.mvc.perform(get("/api/v1/quarantine-rules").param("packId", packId).param("limit", "0"))
			.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_LIMIT"));
		update("{ \"active\": false }").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_RULE_ID")).andExpect(jsonPath("$.field").value("ruleId"));
		update("{ \"ruleId\": \"1\", \"active\": false }").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_RULE_ID"));
		// 다시 켜는 길은 없다: 끄는 것만 받는다.
		update("{ \"ruleId\": 1, \"active\": true }").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_ACTIVE")).andExpect(jsonPath("$.field").value("active"));
		update("{ \"ruleId\": 1 }").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_ACTIVE"));
		update("{ \"ruleId\": 999999999, \"active\": false }").andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("QUARANTINE_RULE_NOT_FOUND"));
	}

	private ResultActions update(String body) throws Exception {
		return this.mvc.perform(post("/api/v1/quarantine-rule-updates").contentType(MediaType.APPLICATION_JSON)
			.content(body)
			.principal(new TestingAuthenticationToken("qg-reviewer", "x")));
	}

	// ── 도우미 ──────────────────────────────────────────────────

	/** 시험용 Pack 의 사본을, 운영지침 목록에 격리의 기준 0.85 를 적어 적재한다. */
	private void load(String packId) throws Exception {
		String at = "tabnit:inputSourceId \"guideline\" ;";
		PackCopies.load(this.dataSource, this.temp, packId, text -> text.replace(at, at + "\n    tabnit:qualityThreshold 0.85 ;"));
		assertThat(new com.altumlab.tabnit.pack.PackDefinitions(this.dataSource).find(packId)
			.orElseThrow()
			.mappings()
			.stream()
			.filter(mapping -> mapping.qualityThreshold() != null)
			.map(mapping -> mapping.inputSourceId())).containsExactly("guideline");
	}

	private static MockMultipartFile file(String csv) {
		return new MockMultipartFile("file", "자료.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));
	}

	private ResultActions upload(String packId, String effectiveDate, String csv) throws Exception {
		return this.mvc.perform(multipart("/api/v1/editions").file(file(csv))
			.param("packId", packId)
			.param("inputSourceId", "guideline")
			.param("effectiveDate", effectiveDate));
	}

	private ResultActions decide(String body) throws Exception {
		return this.mvc.perform(post("/api/v1/quarantine-decisions").contentType(MediaType.APPLICATION_JSON)
			.content(body)
			.principal(new TestingAuthenticationToken("qg-reviewer", "x")));
	}
}
