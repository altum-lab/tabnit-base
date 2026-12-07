package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.altumlab.tabnit.common.AuditLog;
import com.altumlab.tabnit.common.AuditOutcome;
import com.altumlab.tabnit.common.AuditRecord;
import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * E-27: 감사 기록의 해시 체인을 검증하는 API (docs/api/openapi.yaml 의 verifyAuditChain, D7 "감사 기록의 검증",
 * D2 AD-445). 줄을 잇고 어긋난 곳을 찾는 일의 시험은 common 의 AuditChainTest 에 있다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class AuditChainApiTests {

	private static final String PATH = "/api/v1/audit-chain-check";

	private static final RequestPostProcessor ADMIN = user("ac-admin").roles(TestRoles.ADMIN_NAMES);

	@Autowired
	WebApplicationContext context;

	@Autowired
	AuditLog audit;

	@Autowired
	JdbcTemplate jdbc;

	MockMvc mvc;

	@BeforeEach
	void setUp() {
		this.mvc = MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
	}

	@Test
	void 관리자가_검증하면_모든_줄이_이어져_있고_검증한_것이_감사_기록에_남는다() throws Exception {
		// API 를 거쳐 남은 줄들이 체인에 든다.
		this.mvc.perform(get("/api/v1/packs").with(ADMIN)).andExpect(status().isOk());
		long before = this.audit.lastId();

		String body = this.mvc.perform(get(PATH).with(ADMIN))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.intact", is(true)))
			// 시험의 설정에는 감사 기록의 열쇠가 없다: 서명하지 않는다 (D2 AD-575).
			.andExpect(jsonPath("$.signing", is(false)))
			.andExpect(jsonPath("$.signedCount", is(0)))
			.andExpect(jsonPath("$.firstSignedId").value(org.hamcrest.Matchers.nullValue()))
			.andExpect(jsonPath("$.lastHash", matchesPattern("[0-9a-f]{64}")))
			.andExpect(jsonPath("$.brokenId", nullValue()))
			.andExpect(jsonPath("$.brokenReason", nullValue()))
			.andReturn()
			.getResponse()
			.getContentAsString(StandardCharsets.UTF_8);

		// 이 요청의 시작의 줄까지 검증에 들었다 (그 사이에 남은 다른 줄이 없으면 마지막 줄이 그 줄이다).
		List<AuditRecord> rows = this.audit.after(before).stream().filter(row -> "verifyAuditChain".equals(row.action())).toList();
		assertThat(rows).extracting(AuditRecord::outcome).containsExactly(AuditOutcome.STARTED, AuditOutcome.SUCCESS);
		assertThat(JsonPath.<Number>read(body, "$.lastId").longValue()).isGreaterThanOrEqualTo(rows.get(0).id());
		assertThat(JsonPath.<Number>read(body, "$.checkedCount").longValue()).isGreaterThanOrEqualTo(3);
		// 결과의 줄에 무엇이 나왔는지 남는다.
		assertThat(rows.get(1).detail()).contains("intact=true");
		assertThat(rows.get(1).startedId()).isEqualTo(rows.get(0).id());
		// 다시 검증하면 줄이 늘어난 만큼 더 본다 (앞의 결과의 줄과 이번의 시작의 줄).
		String again = this.mvc.perform(get(PATH).with(ADMIN)).andExpect(status().isOk()).andReturn().getResponse()
			.getContentAsString(StandardCharsets.UTF_8);
		assertThat(JsonPath.<Boolean>read(again, "$.intact")).isTrue();
		assertThat(JsonPath.<Number>read(again, "$.checkedCount").longValue())
			.isEqualTo(JsonPath.<Number>read(body, "$.checkedCount").longValue() + 2);
	}

	@Test
	void 데이터베이스에서_한_줄을_고치면_어느_줄인지_알리고_그것도_감사_기록에_남는다() throws Exception {
		this.mvc.perform(get("/api/v1/packs").with(user("ac-victim").roles(TestRoles.OFFICER_NAMES))).andExpect(status().isOk());
		long victim = this.jdbc.queryForObject("select max(id) from audit_log where actor = 'ac-victim'", Long.class);
		long before = this.audit.lastId();
		// 고치기를 막는 장치를 끄고 한 줄을 고친다 (데이터베이스의 주인이 할 수 있는 일이다). 다른 시험이 같은 저장소를
		// 쓰므로 끝나면 되돌린다.
		this.jdbc.execute("alter table audit_log disable trigger audit_log_no_update_delete");
		try {
			this.jdbc.update("update audit_log set actor = 'ac-someone-else' where id = ?", victim);

			this.mvc.perform(get(PATH).with(ADMIN))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.intact", is(false)))
				.andExpect(jsonPath("$.brokenId", is((int) victim)))
				.andExpect(jsonPath("$.brokenReason", is("CONTENT_MISMATCH")));
		}
		finally {
			// 되돌리는 것이 실패해도 막는 장치는 다시 켠다.
			try {
				this.jdbc.update("update audit_log set actor = 'ac-victim' where id = ?", victim);
			}
			finally {
				this.jdbc.execute("alter table audit_log enable trigger audit_log_no_update_delete");
			}
		}
		List<AuditRecord> rows = this.audit.after(before).stream().filter(row -> "verifyAuditChain".equals(row.action())).toList();
		assertThat(rows.get(rows.size() - 1).detail()).contains("intact=false").contains("brokenId=" + victim)
			.contains("brokenReason=CONTENT_MISMATCH");
		// 되돌린 뒤에는 다시 이어져 있다.
		this.mvc.perform(get(PATH).with(ADMIN)).andExpect(status().isOk()).andExpect(jsonPath("$.intact", is(true)));
	}

	@Test
	void 담당자는_검증하지_못하고_로그인하지_않으면_401_이다() throws Exception {
		long before = this.audit.lastId();
		this.mvc.perform(get(PATH).with(user("ac-officer").roles(TestRoles.OFFICER_NAMES))).andExpect(status().isForbidden());
		// 거부도 감사 기록에 남는다.
		assertThat(this.audit.after(before)).anySatisfy(row -> {
			assertThat(row.actor()).isEqualTo("ac-officer");
			assertThat(row.outcome()).isEqualTo(AuditOutcome.DENIED);
		});
		this.mvc.perform(get(PATH)).andExpect(status().isUnauthorized());
	}
}
