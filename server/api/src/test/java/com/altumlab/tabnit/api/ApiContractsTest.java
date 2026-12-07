package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.altumlab.tabnit.api.ApiContracts.Change;
import com.altumlab.tabnit.api.ApiContracts.Compared;
import com.altumlab.tabnit.api.ApiContracts.Kind;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 카드 I-12 수용 기준 (D7 9절 "데이터 계약", D2 AD-578): API 규격의 두 판을 견줘 필드를 더한 것은 통과, 뺀 것은 경고로
 * 판정한다. 요청 쪽도 본다. 저장소 없이 도는 일반 시험이다: 규격은 지어낸 작은 것이다.
 */
class ApiContractsTest {

	/** 주소 둘의 작은 규격. 응답은 가리키는 곳과 목록, 겹친 객체를 지난다. */
	private static final String BASE = """
			openapi: 3.1.0
			info: { title: 지어낸 규격, version: 1.0.0 }
			paths:
			  /things:
			    get:
			      operationId: listThings
			      summary: 목록
			      parameters:
			        - { name: q, in: query, required: false, schema: { type: string } }
			      responses:
			        '200':
			          description: 됨
			          content:
			            application/json:
			              schema: { $ref: '#/components/schemas/ThingList' }
			    post:
			      operationId: createThing
			      requestBody:
			        content:
			          application/json:
			            schema:
			              type: object
			              required: [name]
			              properties:
			                name: { type: string }
			                note: { type: [string, 'null'] }
			      responses:
			        '201':
			          description: 만듦
			          content:
			            application/json:
			              schema: { $ref: '#/components/schemas/Thing' }
			components:
			  schemas:
			    ThingList:
			      type: object
			      required: [total, items]
			      properties:
			        total: { type: integer }
			        items:
			          type: array
			          items: { $ref: '#/components/schemas/Thing' }
			    Thing:
			      type: object
			      properties:
			        id: { type: string }
			        name: { type: string }
			        owner:
			          type: object
			          properties:
			            team: { type: string }
			""";

	private static Compared compare(String before, String after) {
		return ApiContracts.compare(ApiContracts.read(before, "앞의"), ApiContracts.read(after, "뒤의"));
	}

	@Test
	void 같은_규격은_바뀐_것이_없고_주소는_경로와_메서드의_차례로_읽힌다() {
		Map<String, Object> document = ApiContracts.read(BASE, "앞의");

		assertThat(compare(BASE, BASE).changes()).isEmpty();
		assertThat(compare(BASE, BASE).warning()).isFalse();
		assertThat(ApiContracts.version(document)).isEqualTo("1.0.0");
		assertThat(ApiContracts.operations(document)).extracting(ApiContracts.Operation::method, ApiContracts.Operation::path,
				ApiContracts.Operation::operationId, ApiContracts.Operation::summary)
			.containsExactly(tuple("GET", "/things", "listThings", "목록"), tuple("POST", "/things", "createThing", null));
	}

	@Test
	void 응답의_필드를_더한_것은_통과이고_뺀_것과_형식을_바꾼_것은_경고다() {
		// 가리키는 곳의 모양에 필드를 더한다: 그 모양을 쓰는 두 주소의 응답에 모두 더해진다.
		Compared added = compare(BASE, BASE.replace("        name: { type: string }\n        owner:",
				"        name: { type: string }\n        grade: { type: string }\n        owner:"));
		assertThat(added.warning()).isFalse();
		assertThat(added.changes()).extracting(Change::kind, Change::method, Change::operationId, Change::field, Change::after)
			.containsExactly(tuple(Kind.RESPONSE_FIELD_ADDED, "GET", "listThings", "items[].grade", "string"),
					tuple(Kind.RESPONSE_FIELD_ADDED, "POST", "createThing", "grade", "string"));

		// 겹친 객체 안의 필드를 뺀다.
		Compared removed = compare(BASE, BASE.replace("            team: { type: string }\n", "            other: { type: string }\n"));
		assertThat(removed.warning()).isTrue();
		assertThat(removed.changes()).extracting(Change::kind, Change::method, Change::field)
			.containsExactly(tuple(Kind.RESPONSE_FIELD_ADDED, "GET", "items[].owner.other"),
					tuple(Kind.RESPONSE_FIELD_REMOVED, "GET", "items[].owner.team"),
					tuple(Kind.RESPONSE_FIELD_ADDED, "POST", "owner.other"), tuple(Kind.RESPONSE_FIELD_REMOVED, "POST", "owner.team"));

		// 형식을 바꾼다.
		Compared retyped = compare(BASE, BASE.replace("        total: { type: integer }", "        total: { type: string }"));
		assertThat(retyped.warning()).isTrue();
		assertThat(retyped.changes()).extracting(Change::kind, Change::field, Change::before, Change::after)
			.containsExactly(tuple(Kind.RESPONSE_FIELD_TYPE_CHANGED, "total", "integer", "string"));
	}

	@Test
	void 주소를_더한_것은_통과이고_뺀_것은_경고다() {
		String more = BASE.replace("components:", """
				  /things/{id}:
				    get:
				      operationId: getThing
				      responses:
				        '200': { description: 됨 }
				components:""");

		assertThat(compare(BASE, more).warning()).isFalse();
		assertThat(compare(BASE, more).changes()).extracting(Change::kind, Change::method, Change::path, Change::operationId)
			.containsExactly(tuple(Kind.OPERATION_ADDED, "GET", "/things/{id}", "getThing"));
		assertThat(compare(more, BASE).warning()).isTrue();
		assertThat(compare(more, BASE).changes()).extracting(Change::kind, Change::path)
			.containsExactly(tuple(Kind.OPERATION_REMOVED, "/things/{id}"));
	}

	@Test
	void 요청에_선택_항목을_더한_것은_통과이고_필수를_더하거나_필수로_바꾸거나_뺀_것은_경고다() {
		// 선택 파라미터와 본문의 선택 필드를 더한다.
		Compared optional = compare(BASE,
				BASE.replace("        - { name: q, in: query, required: false, schema: { type: string } }",
						"        - { name: q, in: query, required: false, schema: { type: string } }\n"
								+ "        - { name: limit, in: query, schema: { type: integer } }")
					.replace("                note: { type: [string, 'null'] }",
							"                note: { type: [string, 'null'] }\n                tag: { type: string }"));
		assertThat(optional.warning()).isFalse();
		assertThat(optional.changes()).extracting(Change::kind, Change::field)
			.containsExactly(tuple(Kind.REQUEST_FIELD_ADDED_OPTIONAL, "query:limit"), tuple(Kind.REQUEST_FIELD_ADDED_OPTIONAL, "body:tag"));

		// 필수 파라미터를 더한다.
		Compared required = compare(BASE, BASE.replace("        - { name: q, in: query, required: false, schema: { type: string } }",
				"        - { name: q, in: query, required: false, schema: { type: string } }\n"
						+ "        - { name: packId, in: query, required: true, schema: { type: string } }"));
		assertThat(required.warning()).isTrue();
		assertThat(required.changes()).extracting(Change::kind, Change::field)
			.containsExactly(tuple(Kind.REQUEST_FIELD_ADDED_REQUIRED, "query:packId"));

		// 본문의 선택 필드를 필수로, 필수를 선택으로.
		Compared tightened = compare(BASE, BASE.replace("              required: [name]", "              required: [name, note]"));
		assertThat(tightened.warning()).isTrue();
		assertThat(tightened.changes()).extracting(Change::kind, Change::field)
			.containsExactly(tuple(Kind.REQUEST_FIELD_NOW_REQUIRED, "body:note"));
		Compared loosened = compare(BASE, BASE.replace("              required: [name]", "              required: []"));
		assertThat(loosened.warning()).isFalse();
		assertThat(loosened.changes()).extracting(Change::kind, Change::field)
			.containsExactly(tuple(Kind.REQUEST_FIELD_NOW_OPTIONAL, "body:name"));

		// 요청의 항목을 빼거나 형식을 바꾼다.
		Compared dropped = compare(BASE, BASE.replace("        - { name: q, in: query, required: false, schema: { type: string } }\n", "")
			.replace("      parameters:\n", "      parameters: []\n"));
		assertThat(dropped.warning()).isTrue();
		assertThat(dropped.changes()).extracting(Change::kind, Change::field).containsExactly(tuple(Kind.REQUEST_FIELD_REMOVED, "query:q"));
		Compared retyped = compare(BASE, BASE.replace("                name: { type: string }", "                name: { type: integer }"));
		assertThat(retyped.changes()).extracting(Change::kind, Change::field, Change::before, Change::after)
			.containsExactly(tuple(Kind.REQUEST_FIELD_TYPE_CHANGED, "body:name", "string", "integer"));
	}

	@Test
	void 돌아오는_모양과_겹쳐_쓴_모양도_끝나고_두_번_견줘도_같다() {
		String looping = BASE.replace("        id: { type: string }",
				"        id: { type: string }\n        parent: { $ref: '#/components/schemas/Thing' }\n        either:\n          oneOf:\n"
						+ "            - { type: object, properties: { a: { type: string } } }\n"
						+ "            - { type: object, properties: { b: { type: integer } } }");

		Compared first = compare(BASE, looping);

		assertThat(first).isEqualTo(compare(BASE, looping));
		assertThat(first.warning()).isFalse();
		assertThat(first.changes()).extracting(Change::field)
			.contains("either", "either.a", "either.b", "parent", "items[].either.a", "items[].parent");
	}

	@Test
	void 제품의_규격은_읽히고_스스로와_견주면_바뀐_것이_없다() throws IOException {
		String product = Files.readString(Path.of("../../docs/api/openapi.yaml"), StandardCharsets.UTF_8);
		Map<String, Object> document = ApiContracts.read(product, "제품의");

		assertThat(ApiContracts.operations(document)).hasSizeGreaterThan(50);
		assertThat(ApiContracts.operations(document)).allSatisfy(operation -> assertThat(operation.operationId()).isNotBlank());
		assertThat(ApiContracts.compare(document, document).changes()).isEmpty();
	}

	@Test
	void 읽지_못하는_규격은_어느_것이_왜_틀렸는지_알린다() {
		assertThatThrownBy(() -> ApiContracts.read("", "뒤의")).isInstanceOf(ApiContracts.Unreadable.class).hasMessageContaining("뒤의")
			.hasMessageContaining("비어");
		assertThatThrownBy(() -> ApiContracts.read("a: [1, 2", "뒤의")).isInstanceOf(ApiContracts.Unreadable.class)
			.hasMessageContaining("모양");
		assertThatThrownBy(() -> ApiContracts.read("swagger: '2.0'\npaths: {}", "앞의")).isInstanceOf(ApiContracts.Unreadable.class)
			.hasMessageContaining("OpenAPI 3");
		assertThatThrownBy(() -> ApiContracts.read("openapi: 3.1.0\npaths: {}", "앞의")).isInstanceOf(ApiContracts.Unreadable.class)
			.hasMessageContaining("주소");
		assertThatThrownBy(() -> ApiContracts.read("- 목록\n- 이다", "앞의")).isInstanceOf(ApiContracts.Unreadable.class);
		// JSON 으로 적은 규격도 읽는다.
		assertThat(ApiContracts.operations(ApiContracts.read(
				"{\"openapi\":\"3.0.3\",\"paths\":{\"/a\":{\"get\":{\"operationId\":\"a\",\"responses\":{\"200\":{\"description\":\"ok\"}}}}}}",
				"앞의"))).hasSize(1);
	}
}
