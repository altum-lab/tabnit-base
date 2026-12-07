package com.altumlab.tabnit.api;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

/**
 * API 규격 (OpenAPI 3) 두 판을 견줘 호환을 판정한다 (카드 I-12, D7 9절 "데이터 계약", D2 AD-578).
 *
 * <p>규격을 주소 (메서드와 경로)마다의 항목으로 편다: 응답의 필드 (2xx 의 application/json), 요청의 항목 (파라미터와 본문의
 * 필드). 앞의 판과 뒤의 판을 항목마다 견줘 바뀐 것을 낸다. 부르는 쪽이 그대로 쓸 수 있으면 통과, 깨질 수 있으면 경고다:
 *
 * <ul>
 * <li>통과: 주소를 더했다, 응답의 필드를 더했다, 요청에 선택 항목을 더했다, 요청의 필수 항목을 선택으로 바꿨다.
 * <li>경고: 주소를 뺐다, 응답의 필드를 뺐다, 필드나 항목의 형식을 바꿨다, 요청에 필수 항목을 더했다, 요청의 선택 항목을
 * 필수로 바꿨다, 요청의 항목을 뺐다 (보내던 쪽이 거부될 수 있다).
 * </ul>
 *
 * <p>읽기만 하는 계산이다. 같은 두 판에서 같은 답이 같은 차례로 나온다 (경로, 메서드, 자리, 필드, 종류의 글자 코드 순).
 * 저장소도 시각도 쓰지 않는다. 보지 않는 것: 응답의 상태 코드의 더하고 빼기, 머리글, 설명의 글, 보안의 설정, 2xx 가 아닌
 * 응답의 모양, application/json 이 아닌 본문.
 */
final class ApiContracts {

	/** 규격 하나의 글자 수의 한도. 넘으면 읽지 않는다. */
	static final int MAX_CHARACTERS = 5_000_000;

	/** 가리키는 곳 ($ref)과 겹친 모양을 따라 들어가는 깊이의 한도. 돌아오는 모양을 끝없이 펴지 않는다. */
	private static final int MAX_DEPTH = 12;

	/**
	 * 규격 하나를 펴는 데 드는 걸음의 한도. 모양이 서로를 여러 갈래로 가리키면 작은 규격도 편 자리가 곱으로 는다:
	 * 넘으면 읽지 못한 규격으로 거부한다 (요청 하나가 서버를 붙들지 못하게 한다). 제품의 규격이 드는 걸음은 시험이 본다
	 * (한도의 절반을 넘지 않아야 한다).
	 */
	static final int MAX_STEPS = 50_000;

	/** 그 규격을 펴는 데 든 걸음. 시험이 한도와 견준다. */
	static int steps(Map<String, Object> document) {
		int[] counter = { 0 };
		flatten(document, counter);
		return counter[0];
	}

	private static final List<String> METHODS = List.of("get", "put", "post", "delete", "patch", "head", "options");

	private ApiContracts() {
	}

	/** 바뀐 것의 종류. */
	enum Kind {

		OPERATION_ADDED(false), OPERATION_REMOVED(true), RESPONSE_FIELD_ADDED(false), RESPONSE_FIELD_REMOVED(true),
		RESPONSE_FIELD_TYPE_CHANGED(true), REQUEST_FIELD_ADDED_OPTIONAL(false), REQUEST_FIELD_ADDED_REQUIRED(true),
		REQUEST_FIELD_REMOVED(true), REQUEST_FIELD_NOW_REQUIRED(true), REQUEST_FIELD_NOW_OPTIONAL(false),
		REQUEST_FIELD_TYPE_CHANGED(true);

		private final boolean breaking;

		Kind(boolean breaking) {
			this.breaking = breaking;
		}

		/** 부르는 쪽이 깨질 수 있는가. */
		boolean breaking() {
			return this.breaking;
		}
	}

	/**
	 * 바뀐 것 하나.
	 *
	 * @param operationId 그 주소의 이름. 규격에 없으면 null
	 * @param field 필드의 자리. 객체 안은 점으로, 목록의 원소는 [] 로 잇는다 (예: items[].name). 파라미터는 query:이름 꼴.
	 *        주소를 더하거나 뺀 것이면 null
	 * @param before 앞의 판의 형식. 없었으면 null
	 * @param after 뒤의 판의 형식. 없어졌으면 null
	 */
	record Change(Kind kind, String method, String path, String operationId, String field, String before, String after) {
	}

	/**
	 * @param version 규격의 info.version. 없으면 null
	 */
	record Compared(String beforeVersion, String afterVersion, List<Change> changes) {

		/** 깨질 수 있는 것이 하나라도 있는가. */
		boolean warning() {
			return this.changes.stream().anyMatch(change -> change.kind().breaking());
		}
	}

	/** 규격의 주소 하나. */
	record Operation(String method, String path, String operationId, String summary) {
	}

	/** 펴는 걸음이 한도를 넘었다. */
	private static final class TooLarge extends RuntimeException {

		private static final long serialVersionUID = 1L;
	}

	/** 읽지 못한 규격. 문구는 사용자에게 보일 수 있는 한국어다. */
	static final class Unreadable extends RuntimeException {

		private static final long serialVersionUID = 1L;

		Unreadable(String message) {
			super(message);
		}
	}

	/** 규격의 글을 읽는다. 주소가 하나도 없거나 OpenAPI 3 가 아니면 읽지 못한 것이다. */
	static Map<String, Object> read(String text, String which) {
		if (text == null || text.isBlank()) {
			throw new Unreadable(which + " 규격이 비어 있습니다. OpenAPI 3 의 YAML 이나 JSON 파일을 올리세요.");
		}
		if (text.length() > MAX_CHARACTERS) {
			throw new Unreadable(which + " 규격이 너무 큽니다 (글자 " + MAX_CHARACTERS + "개까지 받습니다).");
		}
		Object loaded;
		try {
			LoaderOptions loading = new LoaderOptions();
			loading.setCodePointLimit(MAX_CHARACTERS * 4);
			loading.setAllowDuplicateKeys(false);
			loaded = new Yaml(new SafeConstructor(loading)).load(text);
		}
		catch (YAMLException e) {
			throw new Unreadable(which + " 규격을 읽지 못했습니다: YAML 이나 JSON 의 모양이 틀렸습니다. 파일을 확인하세요.");
		}
		// 버전은 따옴표 없이 적으면 수로 읽힌다 (3.1): 글자로 바꿔 본다.
		if (!(loaded instanceof Map<?, ?> document) || document.get("openapi") == null
				|| !String.valueOf(document.get("openapi")).startsWith("3")) {
			throw new Unreadable(which + " 규격이 OpenAPI 3 가 아닙니다 (맨 위에 openapi: 3.x 가 있어야 합니다).");
		}
		if (!(document.get("paths") instanceof Map<?, ?> paths) || paths.isEmpty()) {
			throw new Unreadable(which + " 규격에 주소 (paths)가 하나도 없습니다.");
		}
		@SuppressWarnings("unchecked")
		Map<String, Object> typed = (Map<String, Object>) document;
		try {
			if (flatten(typed).isEmpty()) {
				throw new Unreadable(which + " 규격에 읽을 주소가 하나도 없습니다 (paths 아래에 get, post 따위의 메서드가 있어야 합니다).");
			}
		}
		catch (TooLarge e) {
			throw new Unreadable(which + " 규격을 펴지 못했습니다: 모양이 서로를 너무 여러 갈래로 가리킵니다. 규격을 나눠 올리세요.");
		}
		return typed;
	}

	/** 규격의 info.version. 없으면 null. */
	static String version(Map<String, Object> document) {
		return document.get("info") instanceof Map<?, ?> info && info.get("version") != null ? String.valueOf(info.get("version"))
				: null;
	}

	/** 규격의 주소들. 경로, 메서드의 글자 코드 순이다. */
	static List<Operation> operations(Map<String, Object> document) {
		List<Operation> found = new ArrayList<>();
		flatten(document).forEach((key, flat) -> found.add(flat.operation()));
		return found;
	}

	/** 두 판을 견준다. */
	static Compared compare(Map<String, Object> before, Map<String, Object> after) {
		TreeMap<String, Flat> old = flatten(before);
		TreeMap<String, Flat> now = flatten(after);
		List<Change> changes = new ArrayList<>();
		TreeSet<String> keys = new TreeSet<>(old.keySet());
		keys.addAll(now.keySet());
		for (String key : keys) {
			Flat a = old.get(key);
			Flat b = now.get(key);
			if (a == null) {
				changes.add(new Change(Kind.OPERATION_ADDED, b.operation().method(), b.operation().path(), b.operation().operationId(),
						null, null, null));
				continue;
			}
			if (b == null) {
				changes.add(new Change(Kind.OPERATION_REMOVED, a.operation().method(), a.operation().path(), a.operation().operationId(),
						null, null, null));
				continue;
			}
			// 주소의 이름은 앞의 판의 것을 쓴다: 부르던 쪽 (그 이름을 적은 Pack 의 매핑)이 아는 이름이다. 경로는 뒤의 판의 것.
			Operation at = new Operation(b.operation().method(), b.operation().path(),
					a.operation().operationId() != null ? a.operation().operationId() : b.operation().operationId(), b.operation().summary());
			TreeSet<String> fields = new TreeSet<>(a.response().keySet());
			fields.addAll(b.response().keySet());
			for (String field : fields) {
				String was = a.response().get(field);
				String is = b.response().get(field);
				if (was == null) {
					changes.add(new Change(Kind.RESPONSE_FIELD_ADDED, at.method(), at.path(), at.operationId(), field, null, is));
				}
				else if (is == null) {
					changes.add(new Change(Kind.RESPONSE_FIELD_REMOVED, at.method(), at.path(), at.operationId(), field, was, null));
				}
				else if (!was.equals(is)) {
					changes.add(new Change(Kind.RESPONSE_FIELD_TYPE_CHANGED, at.method(), at.path(), at.operationId(), field, was, is));
				}
			}
			TreeSet<String> inputs = new TreeSet<>(a.request().keySet());
			inputs.addAll(b.request().keySet());
			for (String field : inputs) {
				Input was = a.request().get(field);
				Input is = b.request().get(field);
				if (was == null) {
					changes.add(new Change(is.required() ? Kind.REQUEST_FIELD_ADDED_REQUIRED : Kind.REQUEST_FIELD_ADDED_OPTIONAL,
							at.method(), at.path(), at.operationId(), field, null, is.type()));
				}
				else if (is == null) {
					changes.add(new Change(Kind.REQUEST_FIELD_REMOVED, at.method(), at.path(), at.operationId(), field, was.type(), null));
				}
				else {
					if (!was.type().equals(is.type())) {
						changes.add(new Change(Kind.REQUEST_FIELD_TYPE_CHANGED, at.method(), at.path(), at.operationId(), field,
								was.type(), is.type()));
					}
					if (was.required() != is.required()) {
						changes.add(new Change(is.required() ? Kind.REQUEST_FIELD_NOW_REQUIRED : Kind.REQUEST_FIELD_NOW_OPTIONAL,
								at.method(), at.path(), at.operationId(), field, was.type(), is.type()));
					}
				}
			}
		}
		changes.sort(Comparator.comparing(Change::path)
			.thenComparing(Change::method)
			.thenComparing(change -> change.field() == null ? "" : change.field())
			.thenComparing(change -> change.kind().name()));
		return new Compared(version(before), version(after), List.copyOf(changes));
	}

	// ── 펴기 ──────────────────────────────────────────────────

	private record Input(String type, boolean required) {
	}

	private record Flat(Operation operation, TreeMap<String, String> response, TreeMap<String, Input> request) {
	}

	/**
	 * 그 자리가 필수인가: 그 자리와 그 위의 자리가 모두 저마다의 객체에서 필수여야 한다. 선택인 객체 안의 필수 필드는
	 * 그 객체를 보내지 않으면 없어도 된다. 목록의 원소 안의 필드는 그 목록이 필수이고 원소에서 필수일 때다.
	 */
	private static boolean requiredAllTheWay(String field, Set<String> required) {
		String at = field;
		while (true) {
			String plain = at.endsWith("[]") ? at.substring(0, at.length() - 2) : at;
			if (!plain.equals(at)) {
				at = plain;
				continue;
			}
			if (at.isEmpty()) {
				// 본문의 맨 위 (목록인 본문의 원소 따위): 본문 자체는 보내는 것으로 본다.
				return true;
			}
			if (!required.contains(at)) {
				return false;
			}
			int dot = at.lastIndexOf('.');
			if (dot < 0) {
				return true;
			}
			at = at.substring(0, dot);
		}
	}

	/** 주소마다 편 것. 열쇠는 "경로 메서드"다 (경로의 변수는 이름을 뺀다). */
	private static TreeMap<String, Flat> flatten(Map<String, Object> document) {
		return flatten(document, new int[] { 0 });
	}

	private static TreeMap<String, Flat> flatten(Map<String, Object> document, int[] counter) {
		TreeMap<String, Flat> flats = new TreeMap<>();
		if (!(document.get("paths") instanceof Map<?, ?> paths)) {
			return flats;
		}
		for (Map.Entry<?, ?> pathEntry : paths.entrySet()) {
			if (!(pathEntry.getValue() instanceof Map<?, ?> item)) {
				continue;
			}
			String path = String.valueOf(pathEntry.getKey());
			// 메서드는 대소문자를 가리지 않고 읽는다.
			Map<String, Object> byMethod = new TreeMap<>();
			item.forEach((key, value) -> byMethod.put(String.valueOf(key).toLowerCase(java.util.Locale.ROOT), value));
			for (String method : METHODS) {
				if (!(byMethod.get(method) instanceof Map<?, ?> operation)) {
					continue;
				}
				TreeMap<String, String> response = new TreeMap<>();
				if (operation.get("responses") instanceof Map<?, ?> responses) {
					for (Map.Entry<?, ?> one : responses.entrySet()) {
						if (String.valueOf(one.getKey()).startsWith("2")) {
							Object schema = jsonSchema(resolve(document, one.getValue(), new LinkedHashSet<>()));
							if (schema != null) {
								fields(document, schema, "", response, null, new LinkedHashSet<>(), 0, counter);
							}
						}
					}
				}
				TreeMap<String, Input> request = new TreeMap<>();
				List<Object> parameters = new ArrayList<>();
				if (item.get("parameters") instanceof List<?> shared) {
					parameters.addAll(shared);
				}
				if (operation.get("parameters") instanceof List<?> own) {
					parameters.addAll(own);
				}
				for (Object raw : parameters) {
					if (resolve(document, raw, new LinkedHashSet<>()) instanceof Map<?, ?> parameter && parameter.get("name") != null) {
						TreeMap<String, String> type = new TreeMap<>();
						fields(document, parameter.get("schema"), "", type, null, new LinkedHashSet<>(), 0, counter);
						request.put((parameter.get("in") == null ? "query" : parameter.get("in")) + ":" + parameter.get("name"),
								new Input(type.getOrDefault("", "any"), Boolean.TRUE.equals(parameter.get("required"))));
					}
				}
				Object body = resolve(document, operation.get("requestBody"), new LinkedHashSet<>());
				if (body instanceof Map<?, ?> given) {
					Object schema = jsonSchema(given);
					if (schema == null && given.get("content") instanceof Map<?, ?> content && !content.isEmpty()) {
						// JSON 이 아닌 본문 (파일을 올리는 것 따위): 첫 종류의 모양을 본다.
						Object first = content.values().iterator().next();
						schema = first instanceof Map<?, ?> media ? media.get("schema") : null;
					}
					if (schema != null) {
						TreeMap<String, String> types = new TreeMap<>();
						Set<String> required = new TreeSet<>();
						fields(document, schema, "", types, required, new LinkedHashSet<>(), 0, counter);
						types.forEach((field, type) -> {
							if (!field.isEmpty()) {
								request.put("body:" + field, new Input(type, requiredAllTheWay(field, required)));
							}
						});
					}
				}
				Object id = operation.get("operationId");
				Object summary = operation.get("summary");
				// 경로의 변수는 이름을 가리지 않는다: /a/{id} 와 /a/{key} 는 같은 주소다.
				flats.put(path.replaceAll("\\{[^}/]*}", "{}") + " " + method, new Flat(new Operation(method.toUpperCase(java.util.Locale.ROOT), path,
						id == null ? null : String.valueOf(id), summary == null ? null : String.valueOf(summary)), response, request));
			}
		}
		return flats;
	}

	/** 응답이나 본문의 application/json 의 모양. 없으면 null. */
	private static Object jsonSchema(Object holder) {
		if (holder instanceof Map<?, ?> map && map.get("content") instanceof Map<?, ?> content
				&& content.get("application/json") instanceof Map<?, ?> media) {
			return media.get("schema");
		}
		return null;
	}

	/** 가리키는 곳 ($ref)을 따라가 실제의 것을 준다. 돌아오면 멈추고 null. */
	private static Object resolve(Map<String, Object> document, Object node, Set<String> seen) {
		Object current = node;
		while (current instanceof Map<?, ?> map && map.get("$ref") instanceof String ref) {
			if (!ref.startsWith("#/") || !seen.add(ref)) {
				return null;
			}
			Object at = document;
			for (String part : ref.substring(2).split("/")) {
				at = at instanceof Map<?, ?> inside ? inside.get(part.replace("~1", "/").replace("~0", "~")) : null;
			}
			current = at;
		}
		return current;
	}

	/**
	 * 모양을 필드의 자리마다의 형식으로 편다.
	 *
	 * @param required 필수인 필드의 자리를 모을 곳. 모으지 않으면 null. 그 객체의 required 에 든 것을 그대로 모은다
	 *        (위의 자리까지 필수인지는 {@link #requiredAllTheWay} 가 본다)
	 * @param counter 펴는 걸음을 세는 곳. 한도를 넘으면 멈춘다
	 */
	private static void fields(Map<String, Object> document, Object raw, String at, TreeMap<String, String> types,
			Set<String> required, Set<String> seen, int depth, int[] counter) {
		if (++counter[0] > MAX_STEPS) {
			throw new TooLarge();
		}
		Set<String> path = new LinkedHashSet<>(seen);
		Object resolved = resolve(document, raw, path);
		if (!(resolved instanceof Map<?, ?> schema) || depth > MAX_DEPTH) {
			if (raw != null) {
				types.merge(at, "any", ApiContracts::union);
			}
			return;
		}
		boolean combined = schema.get("allOf") != null || schema.get("oneOf") != null || schema.get("anyOf") != null;
		boolean own = schema.get("type") != null || schema.get("properties") != null || schema.get("items") != null;
		// 겹쳐 쓴 모양 (allOf 따위)만 있는 자리는 그 가지들의 형식이 이 자리의 형식이다.
		if (own || !combined) {
			types.merge(at, typeOf(schema), ApiContracts::union);
		}
		for (String kind : List.of("allOf", "oneOf", "anyOf")) {
			if (schema.get(kind) instanceof List<?> parts) {
				for (Object part : parts) {
					fields(document, part, at, types, "allOf".equals(kind) ? required : null, path, depth + 1, counter);
				}
			}
		}
		// 3.0 의 표기 (nullable: true)는 3.1 의 type 에 null 을 더한 것과 같다.
		if (Boolean.TRUE.equals(schema.get("nullable"))) {
			types.merge(at, "null", ApiContracts::union);
		}
		// 필수의 목록은 properties 가 다른 가지에 있어도 읽는다 (allOf: [{$ref: Base}, {required: [name]}]).
		if (required != null && schema.get("required") instanceof List<?> names) {
			for (Object name : names) {
				required.add(at.isEmpty() ? String.valueOf(name) : at + "." + name);
			}
		}
		if (schema.get("properties") instanceof Map<?, ?> properties) {
			for (Map.Entry<?, ?> property : properties.entrySet()) {
				String name = at.isEmpty() ? String.valueOf(property.getKey()) : at + "." + property.getKey();
				fields(document, property.getValue(), name, types, required, path, depth + 1, counter);
			}
		}
		if (schema.get("items") != null) {
			fields(document, schema.get("items"), at + "[]", types, required, path, depth + 1, counter);
		}
		// 열쇠가 정해지지 않은 지도의 값의 모양.
		if (schema.get("additionalProperties") instanceof Map<?, ?> values) {
			fields(document, values, at + "{}", types, null, path, depth + 1, counter);
		}
	}

	/** 그 모양의 형식을 한 글로. 형식의 이름 (여럿이면 | 로 잇는다)과 format 이다. */
	private static String typeOf(Map<?, ?> schema) {
		Object type = schema.get("type");
		String name;
		if (type instanceof List<?> many) {
			TreeSet<String> names = new TreeSet<>();
			many.forEach(one -> names.add(String.valueOf(one)));
			name = String.join("|", names);
		}
		else if (type != null) {
			name = String.valueOf(type);
		}
		else if (schema.get("properties") != null) {
			name = "object";
		}
		else if (schema.get("items") != null) {
			name = "array";
		}
		else {
			name = "any";
		}
		return schema.get("format") == null ? name : name + "(" + schema.get("format") + ")";
	}

	/** 한 자리에 모양이 여럿 닿을 때 (oneOf 따위) 형식을 합친다. */
	private static String union(String left, String right) {
		if (left.equals(right) || "any".equals(right)) {
			return left;
		}
		if ("any".equals(left)) {
			return right;
		}
		TreeSet<String> names = new TreeSet<>(List.of(left.split("\\|")));
		names.addAll(List.of(right.split("\\|")));
		return String.join("|", names);
	}
}
