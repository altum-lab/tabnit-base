package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.altumlab.tabnit.common.AuditLog;
import com.altumlab.tabnit.common.AuditRecord;
import com.altumlab.tabnit.pack.PackLoader;
import com.altumlab.tabnit.rules.Action;
import com.altumlab.tabnit.rules.ActionRecords;
import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * B-34 의 수용 기준 (D2 AD-508, D7 7절 "모의 발송함"): 설치 설정으로 메일의 모의 발송을 켜면 알림마다 받는 사람, 제목,
 * 내용, 보낸 때가 모의 발송함에 남고 상태가 "모의 발송됨"이다. 끈 쪽 (설정을 적지 않은 쪽)은 ActionAssigneeApiTests 가 본다.
 *
 * <p>시험용 Pack 의 사본에 배정 표를 더해 쓴다. 아이디는 지어낸 것이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "tabnit.mail.mock-delivery=true")
class MockMailApiTests {

	private static final String[][] EDITIONS = { { "program", "program-v1.csv", "2026-01-01" },
			{ "guideline", "guideline-v1.csv", "2026-01-01" },
			{ "guideline-program", "guideline-program-v1.csv", "2026-01-01" },
			{ "partner-health", "partner-health-v1.csv", "2026-01-01" },
			{ "partner-private", "partner-private-v1.csv", "2026-01-01" }, { "team", "team-v1.csv", "2026-01-01" },
			{ "guideline", "guideline-v2.csv", "2026-03-01" } };

	private static final String RULE_END = "tabnit:dueInDays 14 .";

	private static final String RULE_WITH_ROLE = "tabnit:dueInDays 14 ;\n    tabnit:assigneeRole \"사업 점검\" .";

	@Autowired
	WebApplicationContext context;

	@Autowired
	DataSource dataSource;

	@Autowired
	EditionProcessing processing;

	@Autowired
	AuditLog audit;

	@TempDir
	Path temp;

	MockMvc mvc;

	@BeforeEach
	void setUp() {
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
	}

	@Test
	void 켜면_수신함의_알림마다_모의_발송됨과_보낸_때가_있고_상태를_바꿔_생긴_알림도_같다() throws Exception {
		String packId = "mock-mail-inbox";
		List<Action> made = prepare(packId, "mmi-officer");
		// 한 쪽 (200건)에 다 들어오는 수다.
		assertThat(made).isNotEmpty().hasSizeLessThanOrEqualTo(200);

		String inbox = as("mmi-officer", TestRoles.OFFICER_NAMES, get("/api/v1/notifications").param("limit", "200"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.total").value(made.size()))
			.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		List<Map<String, Object>> items = JsonPath.read(inbox, "$.notifications");
		assertThat(items).hasSize(made.size()).allSatisfy(item -> {
			assertThat(item.get("mailStatus")).isEqualTo("MOCK_SENT");
			// 보낸 때는 그 일이 일어난 때다.
			assertThat(item.get("mailSentAt")).isNotNull().isEqualTo(item.get("createdAt"));
		});

		// 다른 사람이 확정한다: 담당자에게 가는 알림도 모의로 보낸 것이다.
		as("mmi-boss", TestRoles.OFFICER_NAMES, post("/api/v1/action-decisions").contentType(MediaType.APPLICATION_JSON)
			.content("{\"actionId\": \"" + made.get(0).id().replace("\\", "\\\\").replace("\"", "\\\"")
					+ "\", \"decision\": \"CONFIRM\", \"expectedRevision\": " + made.get(0).revision() + "}"))
			// 거부되면 까닭이 보이게 답의 글을 먼저 본다.
			.andExpect(result -> assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).doesNotContain("\"code\""))
			.andExpect(status().isOk());
		as("mmi-officer", TestRoles.OFFICER_NAMES, get("/api/v1/notifications").param("limit", "1")).andExpect(status().isOk())
			.andExpect(jsonPath("$.notifications[0].kind").value("CONFIRMED"))
			.andExpect(jsonPath("$.notifications[0].mailStatus").value("MOCK_SENT"))
			.andExpect(jsonPath("$.notifications[0].mailSentAt").isString());
	}

	@Test
	void 모의_발송함은_시스템_운영자에게_모든_모의_발송의_받는_사람과_제목과_내용과_보낸_때를_준다() throws Exception {
		String packId = "mock-mail-box";
		List<Action> made = prepare(packId, "mmb-officer");
		long before = this.audit.lastId();

		// 나눠 받아 잇는다: 다른 시험이 만든 것도 섞여 있으므로 이 시험의 받는 사람의 것만 고른다.
		List<Map<String, Object>> all = new ArrayList<>();
		int total = -1;
		for (int offset = 0; total < 0 || offset < total; offset += 200) {
			String page = as("mmb-operator", new String[] { "SYSTEM_OPERATOR" },
					get("/api/v1/mock-mails").param("offset", String.valueOf(offset)).param("limit", "200"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.enabled").value(true))
				.andExpect(jsonPath("$.offset").value(offset))
				.andExpect(jsonPath("$.limit").value(200))
				.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
			total = JsonPath.read(page, "$.total");
			all.addAll(JsonPath.<List<Map<String, Object>>>read(page, "$.mails"));
		}
		assertThat(all).hasSize(total);
		assertThat(all).extracting(item -> item.get("id")).doesNotHaveDuplicates();
		List<Map<String, Object>> mine = all.stream().filter(item -> "mmb-officer".equals(item.get("recipient"))).toList();
		// 알림마다 하나다: 배정된 조치마다 알림이 하나였다.
		assertThat(mine).hasSize(made.size());
		assertThat(mine).extracting(item -> item.get("actionId"))
			.containsExactlyInAnyOrderElementsOf(made.stream().map(Action::id).toList());
		assertThat(mine).allSatisfy(item -> {
			assertThat(item.get("mailStatus")).isEqualTo("MOCK_SENT");
			assertThat(item.get("kind")).isEqualTo("ASSIGNED");
			assertThat(item.get("packId")).isEqualTo(packId);
			assertThat((String) item.get("title")).contains("배정");
			assertThat((String) item.get("body")).contains("기한");
			assertThat((String) item.get("sentAt")).isNotBlank();
		});
		// 차례: 보낸 때의 내림차순, 같으면 번호의 내림차순.
		for (int i = 1; i < all.size(); i++) {
			Instant left = Instant.parse((String) all.get(i - 1).get("sentAt"));
			Instant right = Instant.parse((String) all.get(i).get("sentAt"));
			assertThat(left).isAfterOrEqualTo(right);
			if (left.equals(right)) {
				assertThat(((Number) all.get(i - 1).get("id")).longValue()).isGreaterThan(((Number) all.get(i).get("id")).longValue());
			}
		}

		// 본 것이 감사 기록에 남는다.
		List<AuditRecord> rows = this.audit.after(before).stream().filter(row -> row.action().equals("listMockMails")).toList();
		assertThat(rows).isNotEmpty();
		assertThat(rows).extracting(AuditRecord::actor).containsOnly("mmb-operator");
	}

	@Test
	void 모의_발송함은_시스템_권한이_없으면_볼_수_없고_틀린_입력은_거부한다() throws Exception {
		// 남의 알림의 내용이 들어 있다: 담당자는 볼 수 없다.
		as("mmx-officer", TestRoles.OFFICER_NAMES, get("/api/v1/mock-mails")).andExpect(status().isForbidden());
		as("mmx-rule", new String[] { "RULE_MANAGER" }, get("/api/v1/mock-mails")).andExpect(status().isForbidden());
		this.mvc.perform(get("/api/v1/mock-mails")).andExpect(status().isUnauthorized());

		String[] operator = { "SYSTEM_OPERATOR" };
		as("mmx-operator", operator, get("/api/v1/mock-mails").param("limit", "0")).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_LIMIT"));
		as("mmx-operator", operator, get("/api/v1/mock-mails").param("offset", "-1")).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_OFFSET"));
		as("mmx-operator", operator, get("/api/v1/mock-mails").param("offset", "999999999")).andExpect(status().isOk())
			.andExpect(jsonPath("$.mails").isEmpty());
	}

	private ResultActions as(String loginId, String[] roles, MockHttpServletRequestBuilder request) throws Exception {
		return this.mvc.perform(request.with(user(loginId).roles(roles)).with(csrf()));
	}

	/** 시험용 Pack 의 사본에 배정 표와 역할을 더해 적재하고 판을 올려 조치를 만든다. 배정된 조치만 돌려준다. */
	private List<Action> prepare(String packId, String assignee) throws Exception {
		Path pack = PackCopies.copyInto(this.temp.resolve(packId + "-copy"), packId, text -> text.replace(RULE_END, RULE_WITH_ROLE));
		assertThat(Files.readString(pack.resolve("rules/rules.ttl"), StandardCharsets.UTF_8)).contains("tabnit:assigneeRole");
		Files.writeString(pack.resolve("assignments.ttl"), """
				@prefix tabnit: <urn:tabnit:vocab:> .
				@prefix ex: <urn:tabnit:pack:%s:> .
				ex:배정-1 a tabnit:Assignment ; tabnit:role "사업 점검" ; tabnit:assignee "%s" .
				""".formatted(packId, assignee), StandardCharsets.UTF_8);
		new PackLoader(this.dataSource).load(pack, Instant.parse("2026-07-01T00:00:00Z"));
		for (String[] edition : EDITIONS) {
			this.processing.submit(packId, edition[0], edition[1], Files.readAllBytes(pack.resolve("data/" + edition[1])),
					LocalDate.parse(edition[2]));
		}
		return new ActionRecords(this.dataSource).packActions(packId, null, null).stream()
			.filter(action -> assignee.equals(action.assignee())).toList();
	}
}
