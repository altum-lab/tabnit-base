package com.altumlab.tabnit.api;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Path;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * B-36 수용 기준: 적재 이력의 앞의 적재로 되돌린다. 되돌린 뒤의 버전은 그 버전 그대로이고 이력에 되돌리기로 남는다
 * (D7 10절 "앞의 버전으로 되돌리기", D2 AD-540). 승인을 요구하는 설치의 것은 PackLoadApprovalApiTests 가 본다.
 *
 * <p>시험용 Pack 의 사본을 두 번 적재해 둔다 (둘째는 개체 유형의 이름표 하나를 고친 것). 권한은 RolesApiTests 가 본다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class PackRollbackApiTests {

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
	void 앞의_적재로_되돌리면_그때의_정의가_되고_이력에_되돌리기로_남는다() throws Exception {
		String packId = "rb-api";
		PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		PackCopies.load(this.dataSource, this.temp, packId, text -> text.replace("rdfs:label \"운영지침\"", "rdfs:label \"운영지침 (고침)\""));
		this.mvc.perform(get("/api/v1/pack-loads").param("packId", packId))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.loads", hasSize(2)))
			.andExpect(jsonPath("$.loads[0].archived", is(true)))
			.andExpect(jsonPath("$.loads[0].rolledBackToSeq", nullValue()))
			.andExpect(jsonPath("$.loads[1].archived", is(true)));

		rollback("{ \"packId\": \"rb-api\", \"seq\": 1 }").andExpect(status().isOk())
			.andExpect(jsonPath("$.packId", is(packId)))
			.andExpect(jsonPath("$.outcome", is("ROLLED_BACK")));

		this.mvc.perform(get("/api/v1/pack-loads").param("packId", packId))
			.andExpect(jsonPath("$.loads", hasSize(3)))
			.andExpect(jsonPath("$.loads[0].outcome", is("ROLLED_BACK")))
			.andExpect(jsonPath("$.loads[0].rolledBackToSeq", is(1)))
			.andExpect(jsonPath("$.loads[0].packVersion", is("1")))
			.andExpect(jsonPath("$.loads[0].previousVersion", is("2")))
			.andExpect(jsonPath("$.loads[0].loadedBy", is("rb-manager")))
			.andExpect(jsonPath("$.loads[0].changeCount", is(1)));
		this.mvc.perform(get("/api/v1/pack-definition").param("packId", packId))
			.andExpect(jsonPath("$.packVersion", is("1")))
			.andExpect(jsonPath("$.entityTypes[?(@.name == '운영지침')].label").value("운영지침"));
		// 바뀐 것이 이력에 남는다.
		this.mvc.perform(get("/api/v1/pack-load-changes").param("packId", packId).param("seq", "3"))
			.andExpect(jsonPath("$.changes", hasSize(1)))
			.andExpect(jsonPath("$.changes[0].before", is("운영지침 (고침)")))
			.andExpect(jsonPath("$.changes[0].after", is("운영지침")));
	}

	@Test
	void 되돌릴_수_없는_것과_틀린_요청은_까닭과_함께_거부하고_아무것도_바뀌지_않는다() throws Exception {
		String packId = "rb-api-bad";
		PackCopies.load(this.dataSource, this.temp, packId, text -> text);

		rollback("{ \"seq\": 1 }").andExpect(status().isBadRequest()).andExpect(jsonPath("$.code", is("MISSING_PACK_ID")));
		rollback("{ \"packId\": \"rb-api-bad\" }").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code", is("INVALID_SEQ")))
			.andExpect(jsonPath("$.field", is("seq")));
		rollback("{ \"packId\": \"rb-api-bad\", \"seq\": \"1\" }").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code", is("INVALID_SEQ")));
		rollback("{ \"packId\": \"rb-api-bad\", \"seq\": 0 }").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code", is("INVALID_SEQ")));
		// 지금 적재된 것과 같은 적재, 없는 적재, 적재되지 않은 Pack: 되돌릴 수 없다고 까닭을 알린다.
		rollback("{ \"packId\": \"rb-api-bad\", \"seq\": 1 }").andExpect(status().is4xxClientError())
			.andExpect(jsonPath("$.detail").isNotEmpty());
		rollback("{ \"packId\": \"rb-api-bad\", \"seq\": 9 }").andExpect(status().is4xxClientError());
		rollback("{ \"packId\": \"rb-api-none\", \"seq\": 1 }").andExpect(status().is4xxClientError());
		this.mvc.perform(get("/api/v1/pack-loads").param("packId", packId)).andExpect(jsonPath("$.loads", hasSize(1)));
	}

	// B-37 (D2 AD-542): 적재 이력의 적재의 정의 파일을 통째로 내려받는다.
	@Test
	void 적재의_정의_파일을_묶음으로_내려받고_없는_것과_틀린_요청은_거부한다() throws Exception {
		String packId = "rb-api-download";
		PackCopies.load(this.dataSource, this.temp, packId, text -> text);

		byte[] zip = this.mvc.perform(get("/api/v1/pack-load-archives").param("packId", packId).param("seq", "1"))
			.andExpect(status().isOk())
			.andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().contentType("application/zip"))
			.andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
				.string("Content-Disposition", "attachment; filename=\"rb-api-download-v1-load1.zip\""))
			.andReturn().getResponse().getContentAsByteArray();
		java.util.List<String> names = new java.util.ArrayList<>();
		try (java.util.zip.ZipInputStream in = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(zip))) {
			for (java.util.zip.ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
				names.add(entry.getName());
			}
		}
		// 적재가 읽은 정의 파일이다: 맨 위의 정의 파일과 매핑과 규칙.
		org.assertj.core.api.Assertions.assertThat(names).contains("pack.ttl", "ontology.ttl", "constraints.ttl")
			.anyMatch(name -> name.startsWith("mappings/"))
			.anyMatch(name -> name.startsWith("rules/"))
			.allMatch(name -> name.endsWith(".ttl"));

		this.mvc.perform(get("/api/v1/pack-load-archives").param("seq", "1")).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code", is("MISSING_PACK_ID")));
		this.mvc.perform(get("/api/v1/pack-load-archives").param("packId", packId)).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code", is("INVALID_SEQ")));
		this.mvc.perform(get("/api/v1/pack-load-archives").param("packId", packId).param("seq", "하나"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code", is("INVALID_SEQ")));
		this.mvc.perform(get("/api/v1/pack-load-archives").param("packId", packId).param("seq", "9"))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code", is("PACK_LOAD_ARCHIVE_NOT_FOUND")));
		this.mvc.perform(get("/api/v1/pack-load-archives").param("packId", "rb-api-none").param("seq", "1"))
			.andExpect(status().isNotFound());
	}

	private ResultActions rollback(String body) throws Exception {
		return this.mvc.perform(post("/api/v1/pack-rollbacks").contentType(MediaType.APPLICATION_JSON)
			.content(body)
			.principal(new TestingAuthenticationToken("rb-manager", "x")));
	}

}
