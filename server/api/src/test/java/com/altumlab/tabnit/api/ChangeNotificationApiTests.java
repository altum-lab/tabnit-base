package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.altumlab.tabnit.common.Role;
import com.altumlab.tabnit.common.UserAccounts;
import com.altumlab.tabnit.pack.PackLoader;
import com.altumlab.tabnit.rules.Action;
import com.altumlab.tabnit.rules.ActionRecords;
import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * E-35 의 수용 기준 (D2 AD-558 의 (6), AD-560, D7 7절 "수신함"): 판을 올려 변동이 나오면 규칙 관리자와 데이터 관리자의
 * 역할을 가진 사용자에게 판마다 알림 하나가 가고, 조치가 완료되면 규칙 관리자에게도 알림이 간다.
 *
 * <p>시험용 Pack 의 사본을 쓴다. 아이디와 비밀번호는 지어낸 것이다. 계정은 다른 시험과 겹치지 않는 이름으로 만든다:
 * 수신함은 사람마다 하나라 다른 시험이 올린 판의 알림도 이 계정들에게 온다. 그래서 이 시험이 올린 판의 알림만 골라 본다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class ChangeNotificationApiTests {

	private static final String PASSWORD = "cn-password-0123456789";

	private static final Instant AT = Instant.parse("2026-07-01T00:00:00Z");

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
	UserAccounts accounts;

	@TempDir
	Path temp;

	MockMvc mvc;

	@BeforeEach
	void setUp() {
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
	}

	@Test
	void 판을_올려_변동이_나오면_규칙_관리자와_데이터_관리자에게_판마다_하나씩_알리고_올린_사람과_쓰지_않는_계정에는_알리지_않는다()
			throws Exception {
		String packId = "cn-detected";
		this.accounts.create("cnd-data", PASSWORD, Set.of(Role.DATA_MANAGER), AT);
		this.accounts.create("cnd-rule", PASSWORD, Set.of(Role.RULE_MANAGER), AT);
		this.accounts.create("cnd-officer", PASSWORD, Set.of(Role.FIELD_OFFICER), AT);
		this.accounts.create("cnd-uploader", PASSWORD, Set.of(Role.DATA_MANAGER), AT);
		this.accounts.create("cnd-inactive", PASSWORD, Set.of(Role.RULE_MANAGER), AT);
		this.accounts.setActive("cnd-inactive", false);
		Path pack = PackCopies.copyInto(this.temp.resolve(packId + "-copy"), packId, text -> text);
		new PackLoader(this.dataSource).load(pack, AT);

		// 전체 판의 첫 판은 변동을 만들지 않는다 (D2 AD-148): 알릴 것이 없다.
		String first = upload("cnd-uploader", packId, "program", pack.resolve("data/program-v1.csv"), "2026-01-01");
		assertThat(JsonPath.<List<Object>>read(first, "$.changes")).isEmpty();
		assertThat(detected("cnd-data", packId)).isEmpty();
		assertThat(detected("cnd-rule", packId)).isEmpty();

		// 둘째 판: 변동이 나온다.
		String second = upload("cnd-uploader", packId, "program", pack.resolve("data/program-v2.csv"), "2026-03-01");
		String editionId = JsonPath.read(second, "$.editionId");
		List<String> kinds = JsonPath.read(second, "$.changes[*].kind");
		assertThat(kinds).isNotEmpty();

		for (String recipient : List.of("cnd-data", "cnd-rule")) {
			List<Map<String, Object>> mine = detected(recipient, packId);
			assertThat(mine).as("%s 의 수신함", recipient).hasSize(1);
			Map<String, Object> item = mine.get(0);
			// 조치가 아니라 판을 가리킨다.
			assertThat(item.get("actionId")).isNull();
			assertThat(item.get("changeEventId")).isNull();
			assertThat(item.get("inputSourceId")).isEqualTo("program");
			assertThat(item.get("editionId")).isEqualTo(editionId);
			assertThat(item.get("actor")).isEqualTo("cnd-uploader");
			assertThat(item.get("readAt")).isNull();
			// 수는 그 판의 변동 이벤트를 종류로 센 것이다.
			assertThat((String) item.get("title")).contains("program").contains("2판").contains(kinds.size() + "건");
			assertThat((String) item.get("body")).contains("추가 " + count(kinds, "ADDED") + "건")
				.contains("변경 " + count(kinds, "CHANGED") + "건").contains("삭제 " + count(kinds, "REMOVED") + "건")
				.contains("2026-03-01");
		}
		// 올린 사람 자신, 그 역할이 없는 사람, 쓰지 않는 계정에는 가지 않는다.
		assertThat(detected("cnd-uploader", packId)).isEmpty();
		assertThat(detected("cnd-officer", packId)).isEmpty();
		assertThat(detected("cnd-inactive", packId)).isEmpty();

		// 같은 내용을 다시 올리면 판이 생기지 않는다: 알림도 생기지 않는다.
		this.mvc.perform(multipart("/api/v1/editions").with(user("cnd-uploader").roles("DATA_MANAGER")).with(csrf())
			.param("packId", packId).param("inputSourceId", "program").param("effectiveDate", "2026-04-01")
			.file(new MockMultipartFile("file", "program-v2.csv", "text/csv", Files.readAllBytes(pack.resolve("data/program-v2.csv")))));
		assertThat(detected("cnd-data", packId)).hasSize(1);

		// 다른 입력 자료의 판을 다른 사람이 올린다. 앞에 올린 사람도 이번에는 받는다. 판마다 하나다.
		upload("cnd-data", packId, "guideline", pack.resolve("data/guideline-v1.csv"), "2026-01-01");
		String other = upload("cnd-data", packId, "guideline", pack.resolve("data/guideline-v2.csv"), "2026-03-01");
		assertThat(JsonPath.<List<Object>>read(other, "$.changes")).isNotEmpty();
		assertThat(detected("cnd-uploader", packId)).hasSize(1).first()
			.satisfies(item -> assertThat(item.get("editionId")).isEqualTo(JsonPath.read(other, "$.editionId")));
		assertThat(detected("cnd-rule", packId)).hasSize(2);
		assertThat(detected("cnd-data", packId)).hasSize(1);
	}

	private static long count(List<String> kinds, String kind) {
		return kinds.stream().filter(kind::equals).count();
	}

	@Test
	void 조치가_완료되면_규칙_관리자에게도_알리고_확정만으로는_알리지_않는다() throws Exception {
		String packId = "cn-done";
		this.accounts.create("cno-rule", PASSWORD, Set.of(Role.RULE_MANAGER), AT);
		this.accounts.create("cno-data", PASSWORD, Set.of(Role.DATA_MANAGER), AT);
		Path pack = PackCopies.copyInto(this.temp.resolve(packId + "-copy"), packId, text -> text.replace(RULE_END, RULE_WITH_ROLE));
		Files.writeString(pack.resolve("assignments.ttl"), """
				@prefix tabnit: <urn:tabnit:vocab:> .
				@prefix ex: <urn:tabnit:pack:%s:> .
				ex:배정-1 a tabnit:Assignment ; tabnit:role "사업 점검" ; tabnit:assignee "cno-assignee" .
				""".formatted(packId), StandardCharsets.UTF_8);
		new PackLoader(this.dataSource).load(pack, AT);
		for (String[] edition : EDITIONS) {
			this.processing.submit(packId, edition[0], edition[1], Files.readAllBytes(pack.resolve("data/" + edition[1])),
					LocalDate.parse(edition[2]));
		}
		Action action = new ActionRecords(this.dataSource).packActions(packId, null, null).stream()
			.filter(made -> "cno-assignee".equals(made.assignee())).findFirst().orElseThrow();

		decide("cno-boss", action.id(), "CONFIRM", action.revision());
		assertThat(ofAction("cno-rule", action.id())).isEmpty();

		Action confirmed = new ActionRecords(this.dataSource).detail(action.id()).orElseThrow().action();
		decide("cno-doer", action.id(), "COMPLETE", confirmed.revision());

		assertThat(ofAction("cno-rule", action.id())).hasSize(1).first().satisfies(item -> {
			assertThat(item.get("kind")).isEqualTo("DONE");
			assertThat(item.get("actor")).isEqualTo("cno-doer");
			assertThat(item.get("packId")).isEqualTo(packId);
			assertThat(item.get("inputSourceId")).isNull();
			assertThat(item.get("editionId")).isNull();
		});
		// 데이터 관리자는 완료의 알림을 받지 않는다.
		assertThat(ofAction("cno-data", action.id())).isEmpty();
	}

	private String upload(String loginId, String packId, String inputSourceId, Path file, String effectiveDate) throws Exception {
		return this.mvc
			.perform(multipart("/api/v1/editions").with(user(loginId).roles("DATA_MANAGER")).with(csrf()).param("packId", packId)
				.param("inputSourceId", inputSourceId).param("effectiveDate", effectiveDate)
				.file(new MockMultipartFile("file", file.getFileName().toString(), "text/csv", Files.readAllBytes(file))))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
	}

	private void decide(String loginId, String actionId, String decision, int revision) throws Exception {
		this.mvc.perform(post("/api/v1/action-decisions").with(user(loginId).roles(TestRoles.OFFICER_NAMES)).with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"actionId\": \"" + actionId.replace("\\", "\\\\").replace("\"", "\\\"") + "\", \"decision\": \"" + decision
					+ "\", \"expectedRevision\": " + revision + "}"))
			.andExpect(result -> assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).doesNotContain("\"code\""))
			.andExpect(status().isOk());
	}

	/** 그 사람의 수신함에서 이 Pack 의 판의 알림만 고른다. 최근 것부터다. */
	private List<Map<String, Object>> detected(String loginId, String packId) throws Exception {
		return inbox(loginId).stream()
			.filter(item -> "CHANGE_DETECTED".equals(item.get("kind")) && packId.equals(item.get("packId")))
			.toList();
	}

	private List<Map<String, Object>> ofAction(String loginId, String actionId) throws Exception {
		return inbox(loginId).stream().filter(item -> actionId.equals(item.get("actionId"))).toList();
	}

	private List<Map<String, Object>> inbox(String loginId) throws Exception {
		String body = this.mvc.perform(get("/api/v1/notifications").with(user(loginId).roles("DATA_MANAGER")).param("limit", "200"))
			.andExpect(status().isOk())
			.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		return JsonPath.read(body, "$.notifications");
	}

}
