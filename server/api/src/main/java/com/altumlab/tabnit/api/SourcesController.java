package com.altumlab.tabnit.api;

import com.altumlab.tabnit.connect.ConnectionTestResult;
import com.altumlab.tabnit.connect.ConnectionTester;
import com.altumlab.tabnit.connect.DatabaseKind;
import com.altumlab.tabnit.connect.Source;
import com.altumlab.tabnit.connect.SourceDefinition;
import com.altumlab.tabnit.connect.SourceKind;
import com.altumlab.tabnit.connect.SourceRejectedException;
import com.altumlab.tabnit.connect.Sources;
import com.altumlab.tabnit.pack.PackDefinition;
import com.altumlab.tabnit.pack.PackDefinitions;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 소스를 보고, 등록하고, 고치고, 연결을 시험한다 (규격의 listSources, createSource, updateSource, testSourceConnection.
 * D7 "소스", D2 AD-485, AD-489, 카드 C-23). 등록, 고치기, 연결 테스트는 시스템 권한이 있는 사람만 부른다 (보안 구성이 막는다).
 *
 * <p>받고, 확인하고, 넘기고, 돌려준다. 소스의 규칙과 밖의 시스템에 붙는 일은 connect 가 한다. 여기서는 connect 가 모르는
 * 것만 확인한다: 그 Pack 이 적재되어 있는가, 입력 자료가 그 Pack 의 매핑에 있는가. 비밀 값은 받지 않는다: 모르는 항목은
 * 버리지 않고 거부한다.
 */
@RestController
class SourcesController {

	static final String PATH = "/api/v1/sources";

	static final String UPDATES_PATH = "/api/v1/source-updates";

	static final String CONNECTION_TESTS_PATH = "/api/v1/source-connection-tests";

	private static final Set<String> DEFINITION_FIELDS = Set.of("packId", "name", "kind", "databaseKind", "host", "port", "database",
			"table", "username", "url", "secretName", "inputSourceId", "orderColumns", "scheduleMinutes");

	private static final Set<String> UPDATE_FIELDS = Set.of("id", "version", "enabled");

	private final Sources sources;

	private final ConnectionTester tester;

	private final PackDefinitions packs;

	private final Clock clock;

	SourcesController(Sources sources, ConnectionTester tester, PackDefinitions packs, Clock clock) {
		this.sources = sources;
		this.tester = tester;
		this.packs = packs;
		this.clock = clock;
	}

	/** 규격의 Source. 비밀 값은 없다: 이름뿐이다. */
	record SourceView(String id, String packId, String name, String kind, String databaseKind, String host, Integer port,
			String database, String table, String username, String url, String secretName, String inputSourceId,
			List<String> orderColumns, boolean enabled, int version, String createdAt, Integer scheduleMinutes) {
	}

	/** 규격의 SourceList. 이름의 글자 코드 순이다 (connect 가 준 순서 그대로). */
	record SourceList(List<SourceView> sources) {
	}

	/** 규격의 SourceConnectionTest. */
	record ConnectionTest(String sourceId, boolean ok, String code, String message) {
	}

	@GetMapping(PATH)
	@Audited(action = "listSources")
	SourceList list(@RequestParam(name = "packId", required = false) String packId) {
		if (packId == null || packId.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_PACK_ID", "packId",
					"Pack 의 식별자가 없습니다. packId 에 소스를 볼 Pack 을 넣어 다시 보내세요.");
		}
		AuditTrail.target("packId", plain(packId));
		return new SourceList(this.sources.list(packId).stream().map(SourcesController::view).toList());
	}

	@PostMapping(PATH)
	@Audited(action = "createSource")
	SourceView create(@RequestBody Map<String, Object> body) {
		rejectUnknown(body, DEFINITION_FIELDS);
		SourceDefinition definition = definition(body);
		Integer scheduleMinutes = scheduleMinutes(body);
		try {
			definition.validate();
			audit(definition);
			auditSchedule(scheduleMinutes);
			checkPack(definition);
			return view(this.sources.register(definition, scheduleMinutes, this.clock.instant()));
		}
		catch (SourceRejectedException e) {
			throw problem(e);
		}
	}

	@PostMapping(UPDATES_PATH)
	@Audited(action = "updateSource")
	SourceView update(@RequestBody Map<String, Object> body) {
		Set<String> allowed = new TreeSet<>(DEFINITION_FIELDS);
		allowed.addAll(UPDATE_FIELDS);
		rejectUnknown(body, allowed);
		String id = id(body);
		auditId(id);
		if (!(body.get("version") instanceof Integer version) || version < 0) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_VERSION", "version",
					"소스의 버전이 없거나 틀렸습니다. version 에 목록에서 본 그 소스의 버전을 넣어 다시 보내세요.");
		}
		if (!(body.get("enabled") instanceof Boolean enabled)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_ENABLED", "enabled",
					"쓰는지(enabled)가 없거나 틀렸습니다. true (쓴다) 나 false (쓰지 않는다) 를 넣어 다시 보내세요.");
		}
		SourceDefinition definition = definition(body);
		Integer scheduleMinutes = scheduleMinutes(body);
		AuditTrail.detail("enabled", String.valueOf(enabled));
		try {
			Source stored = this.sources.find(id).orElseThrow(SourcesController::notFound);
			// 그 사이 다른 사람이 고쳤으면 다른 것을 보기 전에 알린다: 낡은 목록을 본 요청이다.
			if (stored.version() != version) {
				throw new ApiProblemException(HttpStatus.CONFLICT, "SOURCE_CHANGED", "version",
						"그 사이 다른 사람이 이 소스를 고쳤습니다. 소스의 목록을 다시 읽은 뒤 고치세요.");
			}
			// 항목은 그대로 두고 쓰지 않음으로만 바꾸는 요청은 항목의 규칙도, Pack 과 입력 자료도 확인하지 않는다: Pack 을 다시
			// 적재해 입력 자료가 없어졌거나 규칙이 뒤에 좁아진 소스도 끌 수 있어야 한다 (소스는 지우지 못한다).
			// 켜거나 항목을 고치는 요청은 확인한다.
			// 예약도 그대로여야 "쓰지 않음으로만 바꾸는" 요청이다 (카드 C-26).
			boolean onlyDisabling = !enabled && stored.definition().equals(definition)
					&& java.util.Objects.equals(stored.scheduleMinutes(), scheduleMinutes);
			if (onlyDisabling) {
				AuditTrail.target("packId", plain(stored.definition().packId()));
				AuditTrail.target("name", plain(stored.definition().name()));
				return view(this.sources.disable(id, version));
			}
			definition.validate();
			audit(definition);
			auditSchedule(scheduleMinutes);
			// 바꾸지 못하는 것 (종류, Pack)을 Pack 이 있는지보다 먼저 본다: 다른 Pack 으로 바꾸려는 요청에 "그 Pack 이 없다"고
			// 답하지 않는다. connect 가 거부한다.
			if (stored.definition().kind() == definition.kind() && stored.definition().packId().equals(definition.packId())) {
				checkPack(definition);
			}
			return view(this.sources.update(id, definition, enabled, scheduleMinutes, version));
		}
		catch (SourceRejectedException e) {
			throw problem(e);
		}
	}

	@PostMapping(CONNECTION_TESTS_PATH)
	@Audited(action = "testSourceConnection")
	ConnectionTest test(@RequestBody Map<String, Object> body) {
		rejectUnknown(body, Set.of("id"));
		String id = id(body);
		auditId(id);
		Source source = this.sources.find(id).orElseThrow(SourcesController::notFound);
		// 어디에 어느 비밀 값의 이름으로 붙어 봤는지를 남긴다: 주소를 바꿔 시험하고 되돌려도 흔적이 있다.
		// 저장된 항목이 지금의 규칙에 맞지 않으면 적지 않는다 (시험이 INVALID_SOURCE 로 알린다).
		try {
			source.definition().validate();
			audit(source.definition());
		}
		catch (SourceRejectedException e) {
			AuditTrail.detail("kind", source.definition().kind().name());
		}
		// 붙지 못한 것은 이 요청의 오류가 아니다: 시험의 결과다. 무엇이 나왔는지를 감사 기록에 남긴다.
		ConnectionTestResult result = this.tester.test(source.definition());
		AuditTrail.detail("ok", String.valueOf(result.ok()));
		AuditTrail.detail("code", result.code());
		return new ConnectionTest(source.id(), result.ok(), result.code(), result.message());
	}

	/** 그 Pack 이 적재되어 있고 입력 자료가 그 Pack 의 매핑에 있는지 본다. connect 는 Pack 을 모른다. */
	private void checkPack(SourceDefinition definition) {
		PackDefinition pack = this.packs.find(definition.packId())
			.orElseThrow(() -> new ApiProblemException(HttpStatus.NOT_FOUND, "PACK_NOT_FOUND", "packId",
					"Pack " + definition.packId() + " 이 적재되어 있지 않습니다. Pack 의 식별자를 확인하세요."));
		boolean known = pack.mappings().stream().anyMatch(mapping -> mapping.inputSourceId().equals(definition.inputSourceId()));
		if (!known) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "UNKNOWN_INPUT_SOURCE", "inputSourceId",
					"입력 자료 " + definition.inputSourceId() + " 이(가) 그 Pack 의 매핑에 없습니다. Pack 정의 화면에서 입력 자료의 식별자를 확인하세요.");
		}
	}

	/** 요청의 항목으로 정의를 만든다. 모양 (글자, 수)만 여기서 보고, 값의 규칙은 connect 가 본다. */
	private static SourceDefinition definition(Map<String, Object> body) {
		String packId = text(body, "packId");
		String name = text(body, "name");
		SourceKind kind = null;
		if (body.get("kind") != null) {
			kind = named(SourceKind.values(), body.get("kind"));
			if (kind == null) {
				throw invalid("kind", "소스의 종류가 틀렸습니다. DATABASE (데이터베이스), REST_API (REST API) 가운데 하나를 넣어 다시 보내세요.");
			}
		}
		DatabaseKind databaseKind = null;
		if (body.get("databaseKind") != null) {
			databaseKind = named(DatabaseKind.values(), body.get("databaseKind"));
			if (databaseKind == null) {
				throw invalid("databaseKind", "데이터베이스의 종류가 틀렸습니다. 지금 받는 것은 POSTGRESQL 입니다.");
			}
		}
		Integer port = null;
		if (body.get("port") != null) {
			if (!(body.get("port") instanceof Integer given)) {
				throw invalid("port", "포트가 틀렸습니다. 1 에서 65535 사이의 수를 따옴표 없이 넣으세요.");
			}
			port = given;
		}
		return new SourceDefinition(packId, name, kind, databaseKind, text(body, "host"), port, text(body, "database"),
				text(body, "table"), text(body, "username"), text(body, "url"), text(body, "secretName"), text(body, "inputSourceId"),
				orderColumns(body));
	}

	/**
	 * 감사 기록에 무엇에 대해서인지와 어디에 붙는 소스인지를 적는다. 규칙을 지난 정의만 적는다: 요청이 준 글자를 검증 전에
	 * 옮기면 기록의 칸에 다른 쌍처럼 보이는 글자가 섞일 수 있다. 붙는 곳 (호스트와 포트, 주소의 호스트)과 비밀 값의
	 * 이름을 남긴다: 비밀 값이 어느 주소로 갈 수 있었는지를 뒤에 볼 수 있다. 주소의 경로와 물음표 뒤는 남기지 않는다.
	 */
	private static void audit(SourceDefinition definition) {
		AuditTrail.target("packId", plain(definition.packId()));
		AuditTrail.target("name", plain(definition.name()));
		AuditTrail.detail("kind", definition.kind().name());
		if (definition.kind() == SourceKind.DATABASE) {
			AuditTrail.detail("endpoint", definition.host() + ":" + definition.port());
			// 같은 비밀번호를 어느 이름으로 어느 데이터베이스에 써 봤는지도 남긴다.
			AuditTrail.detail("database", definition.database());
			AuditTrail.detail("username", definition.username() == null ? "" : plain(definition.username()));
		}
		else {
			java.net.URI address = java.net.URI.create(definition.url());
			AuditTrail.detail("endpoint", address.getScheme() + "://" + address.getHost() + (address.getPort() < 0 ? "" : ":" + address.getPort()));
		}
		AuditTrail.detail("secretName", definition.secretName() == null ? "" : definition.secretName());
	}

	/**
	 * 예약의 간격 (카드 C-26). 없거나 null 이면 예약하지 않는 것이다. 수여야 한다: 글자, 소수, 참·거짓을 수로 바꿔 받지 않는다.
	 * 범위는 connect 가 본다.
	 */
	private static Integer scheduleMinutes(Map<String, Object> body) {
		Object value = body.get("scheduleMinutes");
		if (value == null) {
			return null;
		}
		if (!(value instanceof Integer minutes)) {
			throw invalid("scheduleMinutes", "예약의 간격(scheduleMinutes)이 틀렸습니다. 몇 분마다 수집할지를 1 에서 "
					+ Source.SCHEDULE_MINUTES_MAX + " 사이의 수로 따옴표 없이 넣거나, 예약하지 않으려면 빼고 다시 보내세요.");
		}
		return minutes;
	}

	/** 예약을 어떻게 뒀는지를 감사 기록에 남긴다: 예약이 돌리는 수집은 사람의 요청이 아니므로 누가 예약했는지가 여기에 남는다. */
	private static void auditSchedule(Integer scheduleMinutes) {
		AuditTrail.detail("scheduleMinutes", scheduleMinutes == null ? "" : String.valueOf(scheduleMinutes));
	}

	/** 감사 기록의 칸에 적을 값. 칸 안에서 쌍을 가르는 글자 (쌍반점, 등호)와 제어 글자를 빈칸으로 바꾼다: 다른 쌍처럼 보이지 않게 한다. */
	private static String plain(String value) {
		StringBuilder plain = new StringBuilder();
		value.codePoints().forEach(c -> plain.appendCodePoint(c == ';' || c == '=' || Character.isISOControl(c) ? ' ' : c));
		return plain.toString();
	}

	/** 소스의 식별자를 감사 기록에 적는다. 식별자의 꼴 (수)일 때만 적는다. */
	private static void auditId(String id) {
		if (id.matches("[1-9][0-9]{0,17}")) {
			AuditTrail.target("sourceId", id);
		}
	}

	/** 차례를 정하는 열. 없거나 null 이면 비어 있다. 글자의 목록이어야 한다. 값의 규칙은 connect 가 본다. */
	private static List<String> orderColumns(Map<String, Object> body) {
		Object value = body.get("orderColumns");
		if (value == null) {
			return List.of();
		}
		if (!(value instanceof List<?> given) || given.stream().anyMatch(one -> !(one instanceof String))) {
			throw invalid("orderColumns", "차례를 정하는 열(orderColumns)이 글자의 목록이 아닙니다. [\"id\"] 와 같이 열의 이름의 목록으로 넣어"
					+ " 다시 보내세요.");
		}
		return given.stream().map(String.class::cast).toList();
	}

	/** 글자인 항목. 없거나 null 이면 null 이다. 글자가 아닌 값 (수, 목록)을 글자로 바꿔 받지 않는다. */
	private static String text(Map<String, Object> body, String field) {
		Object value = body.get(field);
		if (value == null) {
			return null;
		}
		if (!(value instanceof String text)) {
			throw invalid(field, field + " 의 값이 글자가 아닙니다. 따옴표로 감싼 글자로 넣어 다시 보내세요.");
		}
		return text;
	}

	private static <E extends Enum<E>> E named(E[] values, Object name) {
		for (E value : values) {
			if (value.name().equals(name)) {
				return value;
			}
		}
		return null;
	}

	private static String id(Map<String, Object> body) {
		if (!(body.get("id") instanceof String id) || id.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_SOURCE_ID", "id",
					"소스의 식별자가 없습니다. id 에 목록에서 본 그 소스의 식별자를 넣어 다시 보내세요.");
		}
		return id;
	}

	/** 모르는 항목은 버리지 않고 거부한다: 비밀번호나 접속 키를 넣어 보낸 사람이 저장된 줄로 알면 안 된다. 이름의 글자 코드 순으로 첫 것을 알린다. */
	private static void rejectUnknown(Map<String, Object> body, Set<String> allowed) {
		for (String field : new TreeSet<>(body.keySet())) {
			if (!allowed.contains(field)) {
				// 항목의 이름은 요청이 준 것이다: 문구에 그대로 옮기지 않는다.
				throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_SOURCE", safe(field),
						"받지 않는 항목이 있습니다. 비밀번호와 접속 키는 여기에 넣지 않습니다: 설치 설정에 두고 그 이름을 secretName 에 넣으세요."
								+ " 그 밖의 모르는 항목은 빼고 다시 보내세요.");
			}
		}
	}

	/** 오류의 field 에 실을 항목의 이름. 길거나 글자와 숫자가 아닌 것은 싣지 않는다. */
	private static String safe(String field) {
		return field.matches("[A-Za-z0-9_]{1,40}") ? field : null;
	}

	private static ApiProblemException invalid(String field, String message) {
		return new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_SOURCE", field, message);
	}

	private static ApiProblemException notFound() {
		return new ApiProblemException(HttpStatus.NOT_FOUND, "SOURCE_NOT_FOUND", "id", "그런 소스가 없습니다. 소스의 목록을 다시 읽어 확인하세요.");
	}

	/** connect 가 거부한 까닭을 공통 오류 형식으로 옮긴다. 문구는 connect 가 쓴 사용자 문구다: 비밀 값은 담기지 않는다. */
	private static ApiProblemException problem(SourceRejectedException e) {
		HttpStatus status = switch (e.code()) {
			case "INVALID_SOURCE" -> HttpStatus.BAD_REQUEST;
			case "SOURCE_NOT_FOUND" -> HttpStatus.NOT_FOUND;
			default -> HttpStatus.CONFLICT;
		};
		return new ApiProblemException(status, e.code(), e.field(), e.getMessage());
	}

	private static SourceView view(Source source) {
		SourceDefinition definition = source.definition();
		return new SourceView(source.id(), definition.packId(), definition.name(), definition.kind().name(),
				definition.databaseKind() == null ? null : definition.databaseKind().name(), definition.host(), definition.port(),
				definition.database(), definition.table(), definition.username(), definition.url(), definition.secretName(),
				definition.inputSourceId(), definition.orderColumns(), source.enabled(), source.version(), source.createdAt().toString(),
				source.scheduleMinutes());
	}
}
