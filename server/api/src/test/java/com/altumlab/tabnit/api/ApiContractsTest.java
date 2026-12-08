package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.altumlab.tabnit.api.ApiContracts.Change;
import com.altumlab.tabnit.api.ApiContracts.Compared;
import com.altumlab.tabnit.api.ApiContracts.Kind;
import java.io.IOException;
import java.util.List;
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

	/** 주소 하나의 규격: 응답의 모양과 요청의 본문의 모양을 받아 만든다. */
	private static String spec(String path, String response, String body) {
		return "openapi: 3.0.3\ninfo: { title: 지어낸 규격, version: '1' }\npaths:\n  " + path + ":\n    post:\n      operationId: op\n"
				+ (body == null ? "" : "      requestBody:\n        content:\n          application/json:\n            schema: " + body + "\n")
				+ "      responses:\n        '200':\n          description: 됨\n          content:\n            application/json:\n"
				+ "              schema: " + response + "\n";
	}

	@Test
	void 같은_뜻의_다른_표기는_바뀐_것이_아니다() {
		// 3.0 의 nullable 과 3.1 의 type 의 목록.
		assertThat(compare(spec("/a", "{ type: object, properties: { n: { type: string, nullable: true } } }", null),
				spec("/a", "{ type: object, properties: { n: { type: [string, 'null'] } } }", null)).changes()).isEmpty();
		// 가리키는 곳을 allOf 로 감싼 것.
		String direct = spec("/a", "{ type: object, properties: { o: { type: object, properties: { x: { type: string } } } } }", null);
		String wrapped = spec("/a",
				"{ type: object, properties: { o: { allOf: [ { type: object, properties: { x: { type: string } } } ] } } }", null);
		assertThat(compare(direct, wrapped).changes()).isEmpty();
		// 경로의 변수의 이름만 바뀐 것.
		assertThat(compare(spec("/a/{id}", "{ type: object }", null), spec("/a/{key}", "{ type: object }", null)).changes()).isEmpty();
		// 메서드를 대문자로 적은 것, 버전을 따옴표 없이 적은 것.
		assertThat(compare(spec("/a", "{ type: object }", null),
				spec("/a", "{ type: object }", null).replace("    post:", "    POST:").replace("openapi: 3.0.3", "openapi: 3.1")).changes())
			.isEmpty();
	}

	@Test
	void 겹쳐_쓴_모양의_형식이_바뀐_것과_지도의_값의_모양이_바뀐_것을_알린다() {
		Compared either = compare(spec("/a", "{ type: object, properties: { v: { oneOf: [ { type: string }, { type: integer } ] } } }", null),
				spec("/a", "{ type: object, properties: { v: { oneOf: [ { type: boolean }, { type: integer } ] } } }", null));
		assertThat(either.changes()).extracting(Change::kind, Change::field, Change::before, Change::after)
			.containsExactly(tuple(Kind.RESPONSE_FIELD_TYPE_CHANGED, "v", "integer|string", "boolean|integer"));

		Compared map = compare(
				spec("/a", "{ type: object, additionalProperties: { type: object, properties: { a: { type: string } } } }", null),
				spec("/a", "{ type: object, additionalProperties: { type: object, properties: { b: { type: string } } } }", null));
		assertThat(map.warning()).isTrue();
		assertThat(map.changes()).extracting(Change::kind, Change::field)
			.containsExactly(tuple(Kind.RESPONSE_FIELD_REMOVED, "{}.a"), tuple(Kind.RESPONSE_FIELD_ADDED, "{}.b"));
	}

	@Test
	void 요청의_필수는_위의_자리까지_필수일_때만_필수다() {
		String base = "{ type: object, required: [rows], properties: { rows: { type: array, items: { type: object, properties: { a: { type: string } } } } } }";
		// 선택인 객체를 필수인 자식과 함께 더한다: 그 객체를 보내지 않던 쪽은 깨지지 않는다.
		Compared optional = compare(spec("/a", "{ type: object }", base), spec("/a", "{ type: object }", base.replace("properties: { rows:",
				"properties: { opt: { type: object, required: [k], properties: { k: { type: string } } }, rows:")));
		assertThat(optional.warning()).isFalse();
		assertThat(optional.changes()).extracting(Change::kind, Change::field)
			.containsExactly(tuple(Kind.REQUEST_FIELD_ADDED_OPTIONAL, "body:opt"), tuple(Kind.REQUEST_FIELD_ADDED_OPTIONAL, "body:opt.k"));
		// 필수인 목록의 원소에 필수 필드를 더한다: 원소를 보내던 쪽이 거부된다.
		Compared element = compare(spec("/a", "{ type: object }", base), spec("/a", "{ type: object }",
				base.replace("items: { type: object, properties: { a: { type: string } } }",
						"items: { type: object, required: [b], properties: { a: { type: string }, b: { type: string } } }")));
		assertThat(element.warning()).isTrue();
		assertThat(element.changes()).extracting(Change::kind, Change::field)
			.containsExactly(tuple(Kind.REQUEST_FIELD_ADDED_REQUIRED, "body:rows[].b"));
		// 필수의 목록이 allOf 의 다른 가지에 있다.
		String loose = "{ allOf: [ { type: object, properties: { name: { type: string } } } ] }";
		String tight = "{ allOf: [ { type: object, properties: { name: { type: string } } }, { required: [name] } ] }";
		assertThat(compare(spec("/a", "{ type: object }", loose), spec("/a", "{ type: object }", tight)).changes())
			.extracting(Change::kind, Change::field)
			.containsExactly(tuple(Kind.REQUEST_FIELD_NOW_REQUIRED, "body:name"));
	}

	@Test
	void 서로를_여러_갈래로_가리키는_규격은_펴지_않고_거부한다() {
		// 모양 열한 개가 저마다 다른 모양 모두를 속성으로 가리킨다: 펴면 자리가 곱으로 는다. (스무 개이던 것을 카드 I-13 에서
		// 열하나로 줄였다: 깊이의 한도를 넘는 규격을 거부하게 되면서 스무 겹은 걸음보다 깊이에 먼저 걸린다. 열한 겹은 깊이의
		// 한도 안이고 걸음은 한도를 넘는다.)
		StringBuilder schemas = new StringBuilder();
		for (int i = 0; i < 11; i++) {
			schemas.append("    S").append(i).append(":\n      type: object\n      properties:\n");
			for (int j = 0; j < 11; j++) {
				if (j != i) {
					schemas.append("        p").append(j).append(": { $ref: '#/components/schemas/S").append(j).append("' }\n");
				}
			}
		}
		String exploding = spec("/a", "{ $ref: '#/components/schemas/S0' }", null) + "components:\n  schemas:\n" + schemas;

		long started = System.nanoTime();
		assertThatThrownBy(() -> ApiContracts.read(exploding, "뒤의")).isInstanceOf(ApiContracts.Unreadable.class)
			.hasMessageContaining("여러 갈래");
		assertThat((System.nanoTime() - started) / 1_000_000_000.0).as("거부까지 걸린 초").isLessThan(10.0);
	}

	@Test
	void 제품의_규격은_읽히고_스스로와_견주면_바뀐_것이_없다() throws IOException {
		String product = Files.readString(Path.of("../../docs/api/openapi.yaml"), StandardCharsets.UTF_8);
		Map<String, Object> document = ApiContracts.read(product, "제품의");

		assertThat(ApiContracts.operations(document)).hasSizeGreaterThan(50);
		assertThat(ApiContracts.operations(document)).allSatisfy(operation -> assertThat(operation.operationId()).isNotBlank());
		assertThat(ApiContracts.compare(document, document).changes()).isEmpty();
		// 제품의 규격을 펴는 걸음은 한도의 절반을 넘지 않는다: 넘으면 규격이 자라 한도에 닿기 전에 이 시험이 알린다.
		assertThat(ApiContracts.steps(document)).isLessThan(ApiContracts.MAX_STEPS / 2);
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
		// 주소의 자리에 메서드가 하나도 없다.
		assertThatThrownBy(() -> ApiContracts.read("openapi: 3.1.0\npaths:\n  /a: { summary: 없음 }\n", "앞의"))
			.isInstanceOf(ApiContracts.Unreadable.class)
			.hasMessageContaining("읽을 주소");
		// JSON 으로 적은 규격도 읽는다.
		assertThat(ApiContracts.operations(ApiContracts.read(
				"{\"openapi\":\"3.0.3\",\"paths\":{\"/a\":{\"get\":{\"operationId\":\"a\",\"responses\":{\"200\":{\"description\":\"ok\"}}}}}}",
				"앞의"))).hasSize(1);
	}

	// ── 두 번째 검토에서 짚인 것 (카드 I-13, D2 AD-585) ─────────────────────────────

	/** 주소 하나의 규격. 응답과 요청의 내용의 종류와 모양, 파라미터를 받는다. */
	private static String one(String path, String parameters, String requestType, String requestSchema, String responseType,
			String responseSchema) {
		return "openapi: 3.0.3\ninfo: { title: 지어낸 규격, version: 1.0.0 }\npaths:\n  " + path + ":\n    post:\n      operationId: op\n"
				+ (parameters == null ? "" : "      parameters: " + parameters + "\n")
				+ (requestType == null ? ""
						: "      requestBody:\n        content:\n          '" + requestType + "':\n            schema: " + requestSchema + "\n")
				+ "      responses:\n        '200':\n          description: 됨\n          content:\n            '" + responseType
				+ "':\n              schema: " + responseSchema + "\n";
	}

	@Test
	void 경로의_변수의_이름만_바꾼_것은_파라미터를_적은_규격에서도_바뀐_것이_아니다() {
		Compared renamed = compare(
				one("/a/{id}/b/{sub}", "[ { name: id, in: path, required: true, schema: { type: string } }, { name: sub, in: path, required: true, schema: { type: string } } ]",
						null, null, "application/json", "{ type: object }"),
				one("/a/{key}/b/{part}", "[ { name: key, in: path, required: true, schema: { type: string } }, { name: part, in: path, required: true, schema: { type: string } } ]",
						null, null, "application/json", "{ type: object }"));
		assertThat(renamed.changes()).isEmpty();
		// 그 변수의 형식이 바뀐 것은 알린다: 몇째 변수인지로 가린다.
		Compared retyped = compare(
				one("/a/{id}", "[ { name: id, in: path, required: true, schema: { type: string } } ]", null, null, "application/json",
						"{ type: object }"),
				one("/a/{key}", "[ { name: key, in: path, required: true, schema: { type: integer } } ]", null, null, "application/json",
						"{ type: object }"));
		assertThat(retyped.changes()).extracting(Change::kind, Change::field)
			.containsExactly(tuple(Kind.REQUEST_FIELD_TYPE_CHANGED, "path:#1"));
	}

	@Test
	void 이름이_다른_JSON_의_응답도_견준다() {
		for (String type : List.of("application/json; charset=utf-8", "application/problem+json", "application/vnd.made-up+json")) {
			Compared removed = compare(
					one("/a", null, null, null, type, "{ type: object, properties: { x: { type: string }, y: { type: string } } }"),
					one("/a", null, null, null, type, "{ type: object, properties: { x: { type: string } } }"));
			assertThat(removed.changes()).as(type).extracting(Change::kind, Change::field)
				.containsExactly(tuple(Kind.RESPONSE_FIELD_REMOVED, "y"));
			assertThat(removed.warning()).isTrue();
		}
		// JSON 이 아닌 응답은 보지 않는다.
		assertThat(compare(one("/a", null, null, null, "text/csv", "{ type: string }"),
				one("/a", null, null, null, "text/csv", "{ type: integer }")).changes()).isEmpty();
	}

	@Test
	void 요청의_본문의_종류가_없어진_것은_경고이고_맨_위의_형식이_바뀐_것도_알린다() {
		String body = "{ type: object, properties: { x: { type: string } } }";
		Compared retyped = compare(one("/a", null, "application/json", body, "application/json", "{ type: object }"),
				one("/a", null, "application/xml", body, "application/json", "{ type: object }"));
		assertThat(retyped.changes()).extracting(Change::kind, Change::field, Change::before)
			.containsExactly(tuple(Kind.REQUEST_BODY_TYPE_REMOVED, "body", "application/json"));
		assertThat(retyped.warning()).isTrue();
		// 매개변수만 다른 이름은 같은 종류다.
		assertThat(compare(one("/a", null, "application/json", body, "application/json", "{ type: object }"),
				one("/a", null, "application/json; charset=utf-8", body, "application/json", "{ type: object }")).changes()).isEmpty();
		// 맨 위가 객체가 아닌 본문의 형식.
		Compared scalar = compare(one("/a", null, "application/json", "{ type: string }", "application/json", "{ type: object }"),
				one("/a", null, "application/json", "{ type: integer }", "application/json", "{ type: object }"));
		assertThat(scalar.changes()).extracting(Change::kind, Change::field, Change::before, Change::after)
			.containsExactly(tuple(Kind.REQUEST_FIELD_TYPE_CHANGED, "body", "string", "integer"));
	}

	@Test
	void 한도보다_깊이_겹친_규격은_통과로_답하지_않고_거부한다() {
		StringBuilder deep = new StringBuilder("{ type: string }");
		for (int level = 0; level < ApiContracts.MAX_DEPTH + 2; level++) {
			deep = new StringBuilder("{ type: object, properties: { p: ").append(deep).append(" } }");
		}
		String text = one("/a", null, null, null, "application/json", deep.toString());
		assertThatThrownBy(() -> ApiContracts.read(text, "뒤의")).isInstanceOf(ApiContracts.Unreadable.class)
			.hasMessageContaining("뒤의")
			.hasMessageContaining("깊이");
	}

	@Test
	void 이름이나_형식의_자리에_자기를_가리키는_모음을_적은_규격도_끝난다() {
		// 형식의 자리의 모음: 읽지 않는 형식 (any)으로 본다. 끝없이 돌지 않는다.
		String looped = one("/a", null, null, null, "application/json", "{ type: &t [ [ *t ] ] }");
		assertThat(ApiContracts.operations(ApiContracts.read(looped, "뒤의"))).hasSize(1);
		assertThat(compare(looped, looped).changes()).isEmpty();
		String named = one("/a", null, null, null, "application/json", "{ type: object }").replace("operationId: op",
				"operationId: &t { k: { j: *t } }");
		assertThat(ApiContracts.operations(ApiContracts.read(named, "뒤의"))).extracting(ApiContracts.Operation::operationId)
			.containsExactly((String) null);
		// 틀린 YAML 은 어느 줄인지 알린다.
		assertThatThrownBy(() -> ApiContracts.read("openapi: 3.0.3\npaths:\n  /a: [1, 2\n", "뒤의")).isInstanceOf(ApiContracts.Unreadable.class)
			.hasMessageContaining("행");
	}
}
