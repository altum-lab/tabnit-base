package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.altumlab.tabnit.core.EntityQuery;
import com.altumlab.tabnit.core.Relation;
import com.altumlab.tabnit.core.RelationQuery;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * C-27 수용 기준: 관계를 하나씩 등록하고 (개체와 함께, 또는 따로), 겹치는 관계는 등록할 때만 자동으로 끝내며, 관계를 세는
 * 제약이 걸린 유형을 등록할 수 있다 (D7 4절 "관계 등록", D2 AD-477, AD-535).
 *
 * <p>시험용 Pack 의 사본에 등록한다. 그 Pack 의 관계 유형 "지침적용"은 운영지침에서 의료사업으로 간다. 파일의 판은 지어낸
 * 값이다. 권한은 RolesApiTests 가 본다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class RelationRegistrationApiTests {

	private static final String PROGRAMS = "사업코드,사업명,운영여부,연간목표인원,연계사업코드\nP-01,지어낸 사업 하나,예,100,\nP-02,지어낸 사업 둘,예,200,\n";

	private static final String GUIDELINES = "지침번호,제목,점검주기일\nG-01,지어낸 지침 하나,30\nG-02,지어낸 지침 둘,90\n";

	private static final String SOURCE = "direct-relation:지침적용|운영지침|의료사업";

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
	void 관계를_등록하면_201_이고_바꾸는_등록은_겹치는_관계를_끝내며_그_뒤의_파일의_판은_되살리지_않는다() throws Exception {
		String packId = "rel-ok";
		PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		upload(packId, "program", "2026-01-01", PROGRAMS).andExpect(status().isOk());
		upload(packId, "guideline", "2026-01-01", GUIDELINES).andExpect(status().isOk());
		upload(packId, "guideline-program", "2026-01-01", "지침번호,사업코드\nG-01,P-01\nG-01,P-02\n").andExpect(status().isOk());

		// 관계 하나: 지침 G-02 를 사업 P-01 에 적용한다.
		register("{ \"packId\": \"rel-ok\", \"relationType\": \"지침적용\", \"from\": { \"entityType\": \"운영지침\", \"key\": \"G-02\" },"
				+ " \"to\": { \"entityType\": \"의료사업\", \"key\": \"P-01\" }, \"effectiveDate\": \"2026-05-01\" }")
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.packId").value(packId))
			.andExpect(jsonPath("$.asOf").value("2026-05-01"))
			.andExpect(jsonPath("$.relation.relationType").value("지침적용"))
			.andExpect(jsonPath("$.relation.from.entityId").value("rel-ok|운영지침|G-02"))
			.andExpect(jsonPath("$.relation.to.entityId").value("rel-ok|의료사업|P-01"))
			.andExpect(jsonPath("$.relation.to.displayName").value("지어낸 사업 하나"))
			.andExpect(jsonPath("$.relation.validFrom").value("2026-05-01"))
			.andExpect(jsonPath("$.relation.endedRelations", hasSize(0)))
			.andExpect(jsonPath("$.relation.basis.inputSourceId").value(SOURCE))
			.andExpect(jsonPath("$.relation.basis.inputSourceLabel").isString())
			.andExpect(jsonPath("$.relation.basis.editionNo").value(1))
			.andExpect(jsonPath("$.relation.editionId").isString())
			.andExpect(jsonPath("$.relation.changeEventId").isString())
			.andExpect(jsonPath("$.relation.processing.status").value("PROCESSED"))
			.andExpect(jsonPath("$.processingNotStarted").value(false));
		assertThat(targets("rel-ok|운영지침|G-02", "2026-05-01")).containsExactly("rel-ok|의료사업|P-01 ← " + SOURCE);
		assertThat(targets("rel-ok|운영지침|G-02", "2026-04-30")).isEmpty();

		// 바꾸는 등록: G-01 은 이제 P-01 에만 적용한다. 같은 관계 (P-01)와 도착이 다른 관계 (P-02)가 모두 끝난다.
		String replaced = register("{ \"packId\": \"rel-ok\", \"relationType\": \"지침적용\","
				+ " \"from\": { \"entityType\": \"운영지침\", \"key\": \"G-01\" }, \"to\": { \"entityType\": \"의료사업\", \"key\": \"P-01\" },"
				+ " \"replaceExisting\": true, \"effectiveDate\": \"2026-06-01\" }")
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.relation.endedRelations", hasSize(2)))
			.andExpect(jsonPath("$.relation.endedRelations[0].toEntityId").value("rel-ok|의료사업|P-01"))
			.andExpect(jsonPath("$.relation.endedRelations[0].replaced").value(false))
			.andExpect(jsonPath("$.relation.endedRelations[0].validFrom").value("2026-01-01"))
			.andExpect(jsonPath("$.relation.endedRelations[0].endedOn").value("2026-06-01"))
			.andExpect(jsonPath("$.relation.endedRelations[0].inputSourceId").value("guideline-program"))
			.andExpect(jsonPath("$.relation.endedRelations[0].inputSourceLabel").isString())
			.andExpect(jsonPath("$.relation.endedRelations[0].editionNo").value(1))
			.andExpect(jsonPath("$.relation.endedRelations[1].toEntityId").value("rel-ok|의료사업|P-02"))
			.andExpect(jsonPath("$.relation.endedRelations[1].replaced").value(true))
			.andExpect(jsonPath("$.relation.basis.editionNo").value(2))
			.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
		// 종료일은 제외다: 전날까지는 앞의 둘, 그 날부터는 새 관계 하나.
		assertThat(targets("rel-ok|운영지침|G-01", "2026-05-31")).containsExactly("rel-ok|의료사업|P-01 ← guideline-program",
				"rel-ok|의료사업|P-02 ← guideline-program");
		assertThat(targets("rel-ok|운영지침|G-01", "2026-06-01")).containsExactly("rel-ok|의료사업|P-01 ← " + SOURCE);
		// 끝낸 것은 그 등록의 판의 알림에도 남는다.
		String editionId = com.jayway.jsonpath.JsonPath.read(replaced, "$.relation.editionId");
		this.mvc.perform(get("/api/v1/edition").param("editionId", editionId))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.notices", hasSize(2)))
			.andExpect(jsonPath("$.notices[0].kind").value("ENDED_RELATION"))
			.andExpect(jsonPath("$.notices[0].message").isNotEmpty());

		// 그 뒤의 파일의 판: 여전히 두 관계를 적고 한 줄을 더했다. 판은 받는다. 직접 등록한 것과 같은 관계 (P-01)는 조용히
		// 두고, 등록이 끝낸 관계 (P-02)는 되살리지 않고 알린다.
		upload(packId, "guideline-program", "2026-07-01", "지침번호,사업코드\nG-01,P-01\nG-01,P-02\nG-02,P-02\n")
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.outcome").value("ACCEPTED"))
			.andExpect(jsonPath("$.notices", hasSize(1)))
			.andExpect(jsonPath("$.notices[0].kind").value("RELATION_CONFLICT"))
			.andExpect(jsonPath("$.notices[0].code").value("ENDED_BY_REGISTRATION"))
			.andExpect(jsonPath("$.notices[0].rowNo").value(3))
			.andExpect(jsonPath("$.notices[0].message").isNotEmpty());
		assertThat(targets("rel-ok|운영지침|G-01", "2026-07-01")).containsExactly("rel-ok|의료사업|P-01 ← " + SOURCE);
		assertThat(targets("rel-ok|운영지침|G-02", "2026-07-01")).containsExactly("rel-ok|의료사업|P-01 ← " + SOURCE,
				"rel-ok|의료사업|P-02 ← guideline-program");
	}

	@Test
	void 틀린_요청과_끝낼_수_없는_관계는_무엇이_틀렸는지와_함께_거부한다() throws Exception {
		String packId = "rel-bad";
		PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		upload(packId, "program", "2026-01-01", PROGRAMS).andExpect(status().isOk());
		upload(packId, "guideline", "2026-01-01", GUIDELINES).andExpect(status().isOk());
		String ends = "\"from\": { \"entityType\": \"운영지침\", \"key\": \"G-01\" }, \"to\": { \"entityType\": \"의료사업\", \"key\": \"P-01\" }";

		register("{ \"relationType\": \"지침적용\", " + ends + " }").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MISSING_PACK_ID"));
		register("{ \"packId\": \"없는-pack\", \"relationType\": \"지침적용\", " + ends + " }").andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("PACK_NOT_FOUND"));
		register("{ \"packId\": \"rel-bad\", " + ends + " }").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MISSING_RELATION_TYPE"))
			.andExpect(jsonPath("$.field").value("relationType"));
		register("{ \"packId\": \"rel-bad\", \"relationType\": \"지침적용\", \"from\": \"G-01\", \"to\": { \"entityType\": \"의료사업\","
				+ " \"key\": \"P-01\" } }").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_RELATION_END"))
			.andExpect(jsonPath("$.field").value("from"));
		register("{ \"packId\": \"rel-bad\", \"relationType\": \"지침적용\", " + ends + ", \"replaceExisting\": \"yes\" }")
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_REPLACE_EXISTING"));
		register("{ \"packId\": \"rel-bad\", \"relationType\": \"지침적용\", " + ends + ", \"effectiveDate\": \"어제\" }")
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_EFFECTIVE_DATE"));
		register("{ \"packId\": \"rel-bad\", \"relationType\": \"없는 관계\", " + ends + " }").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("UNKNOWN_RELATION_TYPE"));
		// 끝의 유형이 그 관계 유형의 것이 아니다.
		register("{ \"packId\": \"rel-bad\", \"relationType\": \"지침적용\", \"from\": { \"entityType\": \"의료사업\", \"key\": \"P-01\" },"
				+ " \"to\": { \"entityType\": \"의료사업\", \"key\": \"P-02\" } }").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("RELATION_TYPE_MISMATCH"))
			.andExpect(jsonPath("$.field").value("from.entityType"));
		// 관계는 있는 개체 사이에만 등록한다.
		register("{ \"packId\": \"rel-bad\", \"relationType\": \"지침적용\", \"from\": { \"entityType\": \"운영지침\", \"key\": \"G-99\" },"
				+ " \"to\": { \"entityType\": \"의료사업\", \"key\": \"P-01\" }, \"effectiveDate\": \"2026-05-01\" }")
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("RELATION_END_NOT_FOUND"))
			.andExpect(jsonPath("$.field").value("from.key"));
		assertThat(new EntityQuery(this.dataSource).find("rel-bad|운영지침|G-99")).isEmpty();

		// 그 날 시작한 같은 관계는 끝낼 수 없다: 같은 날 다시 등록하면 409 다. 앞선 날의 등록도 받지 않는다.
		register("{ \"packId\": \"rel-bad\", \"relationType\": \"지침적용\", " + ends + ", \"effectiveDate\": \"2026-05-01\" }")
			.andExpect(status().isCreated());
		register("{ \"packId\": \"rel-bad\", \"relationType\": \"지침적용\", " + ends + ", \"effectiveDate\": \"2026-05-01\" }")
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("RELATION_NOT_ENDABLE"))
			.andExpect(jsonPath("$.field").value("effectiveDate"));
		register("{ \"packId\": \"rel-bad\", \"relationType\": \"지침적용\", \"from\": { \"entityType\": \"운영지침\", \"key\": \"G-02\" },"
				+ " \"to\": { \"entityType\": \"의료사업\", \"key\": \"P-02\" }, \"effectiveDate\": \"2026-04-01\" }")
			.andExpect(status().isUnprocessableEntity())
			.andExpect(jsonPath("$.code").value("EDITION_REJECTED"))
			.andExpect(jsonPath("$.reasonCode").value("EFFECTIVE_DATE_BEFORE_PREVIOUS"))
			.andExpect(jsonPath("$.detail", org.hamcrest.Matchers.containsString("effectiveDate")));
		assertThat(targets("rel-bad|운영지침|G-02", "2026-05-01")).isEmpty();
		assertThat(targets("rel-bad|운영지침|G-01", "2026-05-01")).hasSize(1);
	}

	@Test
	void 개체를_관계와_함께_등록하면_관계를_세는_제약이_걸린_유형도_등록되고_하나라도_틀리면_아무것도_넣지_않는다() throws Exception {
		String packId = "rel-with-entity";
		// 운영지침은 적용하는 사업이 하나 이상 있어야 한다는 제약을 더한 사본.
		PackCopies.load(this.dataSource, this.temp, packId,
				text -> text.contains("ex:협력기관제약 a sh:NodeShape") ? text + "\nex:지침적용제약 a sh:NodeShape ;\n"
						+ "    sh:targetClass ex:운영지침 ;\n    sh:property [ sh:path ex:지침적용 ; sh:minCount 1 ] .\n" : text);
		upload(packId, "program", "2026-01-01", PROGRAMS).andExpect(status().isOk());
		String entity = "\"packId\": \"rel-with-entity\", \"entityType\": \"운영지침\", \"key\": \"G-90\","
				+ " \"values\": { \"지침제목\": \"지어낸 새 지침\" }, \"effectiveDate\": \"2026-05-01\"";
		String self = "\"from\": { \"entityType\": \"운영지침\", \"key\": \"G-90\" }";

		// 관계 없이는 제약을 어긴다.
		this.mvc.perform(post("/api/v1/entities").contentType(MediaType.APPLICATION_JSON).content("{ " + entity + " }"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("CONSTRAINT_VIOLATION"));
		// 관계의 한쪽 끝은 등록하는 개체여야 한다.
		registerEntity("{ " + entity + ", \"relations\": [ { \"relationType\": \"사업연계\","
				+ " \"from\": { \"entityType\": \"의료사업\", \"key\": \"P-01\" }, \"to\": { \"entityType\": \"의료사업\", \"key\": \"P-02\" } } ] }")
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("RELATION_NOT_OF_ENTITY"))
			.andExpect(jsonPath("$.field").value("relations[0].from"));
		// 둘째 관계의 반대쪽 끝이 없다: 개체도 첫 관계도 넣지 않는다.
		registerEntity("{ " + entity + ", \"relations\": [ { \"relationType\": \"지침적용\", " + self
				+ ", \"to\": { \"entityType\": \"의료사업\", \"key\": \"P-01\" } }, { \"relationType\": \"지침적용\", " + self
				+ ", \"to\": { \"entityType\": \"의료사업\", \"key\": \"P-99\" } } ] }")
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("RELATION_END_NOT_FOUND"))
			.andExpect(jsonPath("$.field").value("relations[1].to.key"));
		registerEntity("{ " + entity + ", \"relations\": \"지침적용\" }").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_RELATIONS"));
		// 한 요청의 관계는 서로 겹치지 않아야 한다: 같은 관계를 두 번, 같은 출발의 같은 유형에 바꾸는 등록을 여럿.
		String toFirst = "{ \"relationType\": \"지침적용\", " + self + ", \"to\": { \"entityType\": \"의료사업\", \"key\": \"P-01\" }";
		registerEntity("{ " + entity + ", \"relations\": [ " + toFirst + " }, " + toFirst + " } ] }")
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_RELATIONS"))
			.andExpect(jsonPath("$.field").value("relations[1]"));
		registerEntity("{ " + entity + ", \"relations\": [ " + toFirst + ", \"replaceExisting\": true }, { \"relationType\": \"지침적용\", "
				+ self + ", \"to\": { \"entityType\": \"의료사업\", \"key\": \"P-02\" }, \"replaceExisting\": true } ] }")
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_RELATIONS"))
			.andExpect(jsonPath("$.field").value("relations[1]"));
		assertThat(new EntityQuery(this.dataSource).find("rel-with-entity|운영지침|G-90")).isEmpty();

		// 관계와 함께 등록한다: 개체가 한 판, 관계마다 한 판.
		registerEntity("{ " + entity + ", \"relations\": [ { \"relationType\": \"지침적용\", " + self
				+ ", \"to\": { \"entityType\": \"의료사업\", \"key\": \"P-01\" } }, { \"relationType\": \"지침적용\", " + self
				+ ", \"to\": { \"entityType\": \"의료사업\", \"key\": \"P-02\" } } ] }")
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.entity.entityId").value("rel-with-entity|운영지침|G-90"))
			.andExpect(jsonPath("$.basis.inputSourceId").value("direct:운영지침"))
			.andExpect(jsonPath("$.processing.status").value("PROCESSED"))
			.andExpect(jsonPath("$.relations", hasSize(2)))
			.andExpect(jsonPath("$.relations[0].to.entityId").value("rel-with-entity|의료사업|P-01"))
			.andExpect(jsonPath("$.relations[0].validFrom").value("2026-05-01"))
			.andExpect(jsonPath("$.relations[0].basis.inputSourceId").value(SOURCE))
			.andExpect(jsonPath("$.relations[0].basis.editionNo").value(1))
			.andExpect(jsonPath("$.relations[1].basis.editionNo").value(2))
			.andExpect(jsonPath("$.relations[1].processing.status").value("PROCESSED"))
			.andExpect(jsonPath("$.relations[1].endedRelations", hasSize(0)));
		assertThat(targets("rel-with-entity|운영지침|G-90", "2026-05-01")).containsExactly(
				"rel-with-entity|의료사업|P-01 ← " + SOURCE, "rel-with-entity|의료사업|P-02 ← " + SOURCE);
		// 관계 없는 등록의 답에도 relations 가 있다 (빈 목록).
		this.mvc.perform(post("/api/v1/entities").contentType(MediaType.APPLICATION_JSON)
			.content("{ \"packId\": \"rel-with-entity\", \"entityType\": \"의료사업\", \"key\": \"P-90\","
					+ " \"values\": { \"사업명\": \"지어낸 새 사업\" }, \"effectiveDate\": \"2026-05-01\" }"))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.relations", hasSize(0)));
	}

	// ── 끝내기와 파일에 맡기기 (카드 C-33, D7 4절 "관계 끝내기", D2 AD-537) ─────────────────

	@Test
	void 관계를_끝내면_파일의_판이_되살리지_않고_막힌_대상이_목록에_보이며_파일에_맡기면_다시_들어온다() throws Exception {
		String packId = "rel-end";
		PackCopies.load(this.dataSource, this.temp, packId, text -> text);
		upload(packId, "program", "2026-01-01", PROGRAMS).andExpect(status().isOk());
		upload(packId, "guideline", "2026-01-01", GUIDELINES).andExpect(status().isOk());
		upload(packId, "guideline-program", "2026-01-01", "지침번호,사업코드\nG-01,P-01\nG-01,P-02\n").andExpect(status().isOk());
		String relation = "\"packId\": \"rel-end\", \"relationType\": \"지침적용\", \"from\": { \"entityType\": \"운영지침\", \"key\": \"G-01\" },"
				+ " \"to\": { \"entityType\": \"의료사업\", \"key\": \"P-01\" }";

		// 끝낼 것이 없는 날, 그 날 시작한 관계, 틀린 요청.
		end("{ " + relation + ", \"effectiveDate\": \"2025-12-01\" }").andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("RELATION_NOT_FOUND"));
		end("{ " + relation + ", \"effectiveDate\": \"2026-01-01\" }").andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("RELATION_NOT_ENDABLE"));
		end("{ \"packId\": \"rel-end\", \"from\": { \"entityType\": \"운영지침\", \"key\": \"G-01\" } }")
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MISSING_RELATION_TYPE"));

		// 끝낸다.
		end("{ " + relation + ", \"effectiveDate\": \"2026-05-01\" }").andExpect(status().isCreated())
			.andExpect(jsonPath("$.packId").value(packId))
			.andExpect(jsonPath("$.asOf").value("2026-05-01"))
			.andExpect(jsonPath("$.relationType").value("지침적용"))
			.andExpect(jsonPath("$.from.entityId").value("rel-end|운영지침|G-01"))
			.andExpect(jsonPath("$.to.entityId").value("rel-end|의료사업|P-01"))
			.andExpect(jsonPath("$.endedRelations", hasSize(1)))
			.andExpect(jsonPath("$.endedRelations[0].inputSourceId").value("guideline-program"))
			.andExpect(jsonPath("$.endedRelations[0].endedOn").value("2026-05-01"))
			.andExpect(jsonPath("$.basis.inputSourceId").value(SOURCE))
			.andExpect(jsonPath("$.editionId").isString())
			.andExpect(jsonPath("$.changeEventId").isString())
			.andExpect(jsonPath("$.processing.status").value("PROCESSED"))
			.andExpect(jsonPath("$.processingNotStarted").value(false));
		assertThat(targets("rel-end|운영지침|G-01", "2026-04-30")).hasSize(2);
		assertThat(targets("rel-end|운영지침|G-01", "2026-05-01")).containsExactly("rel-end|의료사업|P-02 ← guideline-program");

		// 막힌 대상의 목록: 그 개체의 것. 조회 시점을 주지 않으면 오늘이고 답에 담긴다.
		this.mvc.perform(get("/api/v1/relation-ends").param("entityId", "rel-end|운영지침|G-01").param("asOf", "2026-06-01"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.entityId").value("rel-end|운영지침|G-01"))
			.andExpect(jsonPath("$.packId").value(packId))
			.andExpect(jsonPath("$.entity.entityType").value("운영지침"))
			.andExpect(jsonPath("$.entity.entityKey").value("G-01"))
			.andExpect(jsonPath("$.asOf").value("2026-06-01"))
			.andExpect(jsonPath("$.blocked", hasSize(1)))
			.andExpect(jsonPath("$.blocked[0].relationType").value("지침적용"))
			.andExpect(jsonPath("$.blocked[0].from.entityId").value("rel-end|운영지침|G-01"))
			.andExpect(jsonPath("$.blocked[0].to.entityId").value("rel-end|의료사업|P-01"))
			.andExpect(jsonPath("$.blocked[0].to.displayName").value("지어낸 사업 하나"))
			.andExpect(jsonPath("$.blocked[0].endedOn").value("2026-05-01"))
			.andExpect(jsonPath("$.blocked[0].endedByInputSourceId").value(SOURCE))
			.andExpect(jsonPath("$.blocked[0].endedByEditionNo").value(1));
		this.mvc.perform(get("/api/v1/relation-ends")).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("MISSING_ENTITY_ID"));
		this.mvc.perform(get("/api/v1/relation-ends").param("entityId", "rel-end|운영지침|없음")).andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("ENTITY_NOT_FOUND"));

		// 파일은 여전히 그 관계를 적는다: 되살리지 않고 알린다.
		String file = "지침번호,사업코드\nG-01,P-01\nG-01,P-02\nG-02,P-02\n";
		upload(packId, "guideline-program", "2026-07-01", file).andExpect(status().isOk())
			.andExpect(jsonPath("$.notices", hasSize(1)))
			.andExpect(jsonPath("$.notices[0].code").value("ENDED_BY_REGISTRATION"));
		assertThat(targets("rel-end|운영지침|G-01", "2026-07-01")).hasSize(1);

		// 파일에 맡긴다. 두 번 맡기지는 못한다. 목록에서 빠진다.
		release("{ " + relation + " }").andExpect(status().isOk())
			.andExpect(jsonPath("$.packId").value(packId))
			.andExpect(jsonPath("$.relationType").value("지침적용"))
			.andExpect(jsonPath("$.fromEntityId").value("rel-end|운영지침|G-01"))
			.andExpect(jsonPath("$.toEntityId").value("rel-end|의료사업|P-01"))
			.andExpect(jsonPath("$.released").value(1));
		release("{ " + relation + " }").andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("NOTHING_TO_RELEASE"));
		this.mvc.perform(get("/api/v1/relation-ends").param("entityId", "rel-end|운영지침|G-01"))
			.andExpect(jsonPath("$.blocked", hasSize(0)))
			.andExpect(jsonPath("$.asOf").isString());

		// 다음 파일의 판: 파일이 적은 대로 들어간다. 알림이 없다.
		upload(packId, "guideline-program", "2026-08-01", file + "G-02,P-01\n").andExpect(status().isOk())
			.andExpect(jsonPath("$.notices", hasSize(0)));
		assertThat(targets("rel-end|운영지침|G-01", "2026-08-01")).containsExactly("rel-end|의료사업|P-01 ← guideline-program",
				"rel-end|의료사업|P-02 ← guideline-program");
		assertThat(targets("rel-end|운영지침|G-01", "2026-07-31")).hasSize(1);
	}

	private ResultActions end(String body) throws Exception {
		return this.mvc.perform(post("/api/v1/relation-ends").contentType(MediaType.APPLICATION_JSON).content(body));
	}

	private ResultActions release(String body) throws Exception {
		return this.mvc.perform(post("/api/v1/relation-releases").contentType(MediaType.APPLICATION_JSON)
			.content(body)
			.principal(new org.springframework.security.authentication.TestingAuthenticationToken("rel-reviewer", "x")));
	}

	// ── 도우미 ──────────────────────────────────────────────────

	private ResultActions register(String body) throws Exception {
		return this.mvc.perform(post("/api/v1/relations").contentType(MediaType.APPLICATION_JSON).content(body));
	}

	private ResultActions registerEntity(String body) throws Exception {
		return this.mvc.perform(post("/api/v1/entities").contentType(MediaType.APPLICATION_JSON).content(body));
	}

	private ResultActions upload(String packId, String inputSourceId, String effectiveDate, String csv) throws Exception {
		return this.mvc.perform(multipart("/api/v1/editions")
			.file(new MockMultipartFile("file", "자료.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8)))
			.param("packId", packId)
			.param("inputSourceId", inputSourceId)
			.param("effectiveDate", effectiveDate));
	}

	/** 그 개체에서 나가는 "지침적용"의, 그 날 유효한 관계의 도착과 그것을 넣은 입력 자료. 도착의 글자 코드 순이다. */
	private List<String> targets(String entityId, String asOf) {
		return new RelationQuery(this.dataSource).relationsAsOf(entityId, LocalDate.parse(asOf))
			.stream()
			.filter(relation -> relation.sourceEntityId().equals(entityId) && relation.relationType().equals("지침적용"))
			.sorted(java.util.Comparator.comparing(Relation::targetEntityId).thenComparing(Relation::id))
			.map(relation -> relation.targetEntityId() + " ← " + relation.provenance().inputSourceId())
			.toList();
	}
}
