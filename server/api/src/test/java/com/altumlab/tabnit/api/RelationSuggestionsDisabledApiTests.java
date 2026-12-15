package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * 카드 N-06 수용 기준: 모델 자리가 꺼져 있으면 (기본) 관계의 제안의 주소는 모두 409 로 답하고 아무것도 읽거나 쓰지 않는다.
 * 권한의 확인이 먼저다. 이 시험은 모델 자리를 켜지 않은 그대로의 서버에 묻는다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class RelationSuggestionsDisabledApiTests {

	private static final RequestPostProcessor WRITER = user("n6-off-writer").roles("DATA_MANAGER");

	private static final RequestPostProcessor READER = user("n6-off-reader").roles("FIELD_OFFICER");

	@Autowired
	WebApplicationContext context;

	@Autowired
	DataSource dataSource;

	@Test
	void 꺼져_있으면_세_주소_모두_409_이고_권한의_확인이_먼저다() throws Exception {
		MockMvc mvc = MockMvcBuilders.webAppContextSetup(this.context).apply(springSecurity()).build();
		JdbcTemplate jdbc = new JdbcTemplate(this.dataSource);
		int before = jdbc.queryForObject("select count(*) from relation_suggestion", Integer.class);

		mvc.perform(get("/api/v1/relation-suggestions").param("packId", "아무-pack").with(READER)).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("DOCUMENT_MODEL_DISABLED"));
		mvc.perform(post("/api/v1/relation-suggestions").contentType(MediaType.APPLICATION_JSON)
			.content("{ \"packId\": \"아무-pack\", \"relationType\": \"아무관계\" }").with(WRITER).with(csrf()))
			.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DOCUMENT_MODEL_DISABLED"));
		mvc.perform(post("/api/v1/relation-suggestion-decisions").contentType(MediaType.APPLICATION_JSON)
			.content("{ \"suggestionId\": \"1\", \"decision\": \"REJECT\" }").with(WRITER).with(csrf()))
			.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DOCUMENT_MODEL_DISABLED"));

		// 권한이 없는 사람과 로그인하지 않은 요청은 꺼져 있어도 403 과 401 이다.
		mvc.perform(post("/api/v1/relation-suggestions").contentType(MediaType.APPLICATION_JSON)
			.content("{ \"packId\": \"아무-pack\", \"relationType\": \"아무관계\" }").with(READER).with(csrf()))
			.andExpect(status().isForbidden());
		mvc.perform(get("/api/v1/relation-suggestions").param("packId", "아무-pack")).andExpect(status().isUnauthorized());

		assertThat(jdbc.queryForObject("select count(*) from relation_suggestion", Integer.class)).isEqualTo(before);
	}
}
