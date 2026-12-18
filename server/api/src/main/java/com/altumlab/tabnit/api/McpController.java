package com.altumlab.tabnit.api;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import com.altumlab.tabnit.common.AuditOutcome;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * MCP 서버 (문서 통합의 기능 6-7, D7 10-1절, D2 AD-608, AD-613, 카드 M-17): 밖의 에이전트가 문서와 영향을 읽는 주소 하나.
 *
 * <p>MCP (Model Context Protocol)의 Streamable HTTP 로 JSON-RPC 를 주고받는다. 라이브러리 없이 만들었다. <b>읽는 도구만 있다:
 * 바꾸는 도구가 없다.</b> 상태를 두지 않는다 (세션을 만들지 않는다, 서버가 먼저 보내는 것이 없다). 토큰이나 로그인의 보기
 * 권한으로 부른다. 도구는 화면이 부르는 API 와 같은 코드를 부른다: 답도, 가림과 권한의 규칙도 같다. <b>모델을 부르지 않는다.</b>
 *
 * <p>규격의 두 판을 한 주소에서 받는다 (대표가 정했다 [AD-613]):
 * <ul>
 * <li><b>2026-07-28</b>: 요청마다 {@code params._meta} 에 판과 클라이언트의 능력이 있고, 머리에 {@code MCP-Protocol-Version},
 * {@code Mcp-Method} ({@code tools/call} 에는 {@code Mcp-Name})가 있다. 처음 인사가 없다. {@code server/discover},
 * {@code tools/list}, {@code tools/call}.
 * <li><b>2025-11-25</b>: {@code initialize} 로 시작한다. {@code ping}, {@code tools/list}, {@code tools/call}. 알림
 * ({@code notifications/initialized})은 202 로 받는다.
 * </ul>
 * 요청에 그 {@code _meta} 의 판이 있으면 새 판으로, 없으면 앞 판으로 받는다.
 */
@RestController
class McpController {

	private static final Logger log = LoggerFactory.getLogger(McpController.class);

	static final String PATH = "/api/v1/mcp";

	/** 새 판과 앞 판. */
	static final String MODERN = "2026-07-28";

	static final String LEGACY = "2025-11-25";

	private static final String META_VERSION = "io.modelcontextprotocol/protocolVersion";

	private static final String META_CAPABILITIES = "io.modelcontextprotocol/clientCapabilities";

	private static final String META_SERVER = "io.modelcontextprotocol/serverInfo";

	/** JSON-RPC 와 MCP 의 오류 코드. */
	private static final int PARSE_ERROR = -32700;

	private static final int INVALID_REQUEST = -32600;

	private static final int METHOD_NOT_FOUND = -32601;

	private static final int INVALID_PARAMS = -32602;

	private static final int INTERNAL_ERROR = -32603;

	private static final int HEADER_MISMATCH = -32020;

	private static final int UNSUPPORTED_VERSION = -32022;

	/** 도구의 목록을 다시 묻지 않아도 되는 시간 (새 판의 ttlMs). 목록은 제품의 버전마다 정해져 있다. */
	private static final long TOOLS_TTL_MS = 3_600_000;

	/** 감사 기록에 남기는 인자: 무엇을 읽었는지를 가리키는 식별자뿐이다. */
	private static final List<String> AUDITED_ARGUMENTS = List.of("packId", "documentId", "revisionNo", "entityId");

	private static final String INSTRUCTIONS = "Tabnit Base 의 문서 통합을 읽는 도구입니다. 읽기만 합니다 (바꾸는 도구가 없습니다). 날짜를 받는"
			+ " 도구의 asOf 는 조회 시점 (YYYY-MM-DD)이고, 빼면 서버의 오늘입니다. 문서의 식별자는 list_documents 의 답의"
			+ " documentId 입니다.";

	/**
	 * 도구 하나.
	 *
	 * @param arguments 받는 인자의 이름과 설명. 적힌 차례다
	 * @param required 반드시 있어야 하는 인자
	 * @param call 인자 (이름과 글)로 부르는 것. 화면이 부르는 API 와 같은 코드다
	 */
	private record Tool(String name, String title, String description, Map<String, String> arguments, List<String> required,
			Function<Map<String, String>, Object> call) {
	}

	private final DocumentIntegration integration;

	/** MCP 서버를 열었는가 (설치 설정 tabnit.mcp.enabled. 기본은 닫힘: D2 AD-619). */
	private final boolean open;

	private final ObjectMapper json;

	private final String version;

	private final List<Tool> tools;

	McpController(DocumentIntegration integration, DocumentsController documents, ImpactController impact, ObjectMapper json,
			@Value("${tabnit.version:}") String version, @Value("${tabnit.mcp.enabled:false}") boolean open) {
		if (open && !integration.enabled()) {
			throw new IllegalStateException("MCP 서버를 열었는데 (tabnit.mcp.enabled) 문서 통합이 꺼져 있습니다. MCP 서버의 도구는 문서를"
					+ " 읽는 것입니다: 문서 통합을 켜거나 (tabnit.documents.enabled) MCP 서버를 닫으세요.");
		}
		this.integration = integration;
		this.open = open;
		this.json = json;
		this.version = version == null || version.isBlank() ? "0" : version;
		String asOf = "조회 시점 (YYYY-MM-DD). 빼면 서버의 오늘";
		String paging = "건너뛸 수 (기본 0)";
		String limit = "받을 수의 한도";
		// 읽는 도구뿐이다. 이름은 영어 (규격이 권하는 글자), 설명은 한국어다. 차례는 정해져 있다.
		this.tools = List.of(
				new Tool("list_documents", "문서의 목록", "Pack 의 문서를 조회 시점으로 본 목록. 문서마다 그 날 유효한 개정, 가리키는 개체의"
						+ " 수, 낡았는가가 있다. 순서는 문서 번호의 순이다.",
						ordered("packId", "Pack 의 식별자", "asOf", asOf, "documentType", "문서 유형으로 거른다", "q", "문서 번호와 제목에서 찾을 글자",
								"stale", "true 면 낡은 문서만", "offset", paging, "limit", limit),
						List.of("packId"),
						a -> documents.list(a.get("packId"), a.get("asOf"), a.get("documentType"), a.get("q"), a.get("stale"), a.get("offset"),
								a.get("limit"))),
				new Tool("get_document", "문서의 상세", "문서 하나: 개정들, 조회 시점에 유효한 개정이 가리키는 개체, 낡았는가와 그 근거.",
						ordered("documentId", "문서의 식별자", "asOf", asOf), List.of("documentId"),
						a -> documents.get(a.get("documentId"), a.get("asOf"))),
				new Tool("search_documents", "글에서 찾기", "조회 시점에 유효한 개정의 조각의 글에서 글자 그대로 찾는다. 맞은 조각마다 문서, 개정,"
						+ " 자리, 앞뒤 글이 있다. 순서는 문서 번호와 조각의 차례다.",
						ordered("packId", "Pack 의 식별자", "q", "찾을 글자 (1 ~ 200자)", "asOf", asOf, "documentType", "문서 유형으로 거른다",
								"offset", paging, "limit", limit),
						List.of("packId", "q"),
						// 글자로만 찾는다 (대표가 정했다): 이 주소로는 모델을 부르지 않는다.
						a -> documents.search(a.get("packId"), a.get("q"), a.get("asOf"), a.get("documentType"), a.get("offset"),
								a.get("limit"), null)),
				new Tool("list_document_links", "개정의 연결", "개정 하나의 연결의 제안 모두 (확정, 확인을 기다림, 물리침): 가리키는 개체, 찾은 길,"
						+ " 근거 위치.",
						ordered("documentId", "문서의 식별자", "revisionNo", "개정 번호", "status", "PROPOSED, CONFIRMED, REJECTED 가운데 하나로 거른다"),
						List.of("documentId", "revisionNo"),
						a -> documents.links(a.get("documentId"), a.get("revisionNo"), a.get("status"))),
				new Tool("get_entity_impact", "개체에서 본 영향", "개체 하나에서 관계를 따라 닿는 영향 대상과 그 경로 (조회 시점의 것).",
						ordered("entityId", "출발 개체의 식별자", "asOf", asOf, "includePreviousDay", "true 면 조회 시점의 전날에 유효하던 관계도 따라간다",
								"maxDepth", "따라갈 깊이의 한도", "offset", paging, "limit", limit),
						List.of("entityId"), a -> impact.impact(a.get("entityId"), a.get("asOf"), a.get("includePreviousDay"),
								a.get("maxDepth"), a.get("offset"), a.get("limit"))));
	}

	private static Map<String, String> ordered(String... pairs) {
		Map<String, String> map = new LinkedHashMap<>();
		for (int i = 0; i < pairs.length; i += 2) {
			map.put(pairs[i], pairs[i + 1]);
		}
		return map;
	}

	/**
	 * 열려 있을 때만 지나간다.
	 *
	 * @throws ApiProblemException 문서 통합이 꺼져 있거나 (404 DOCUMENTS_DISABLED) MCP 서버를 열지 않았을 때 (404 MCP_DISABLED)
	 */
	private void required() {
		this.integration.required();
		if (!this.open) {
			throw new ApiProblemException(HttpStatus.NOT_FOUND, "MCP_DISABLED", null,
					"이 서버는 MCP 서버를 열지 않았습니다. 쓰려면 서버를 운영하는 사람이 설치 설정에서 MCP 서버를 열어야 합니다.");
		}
	}

	/** 서버가 먼저 보내는 것이 없고 세션이 없다: 읽는 길 (GET)과 세션을 끝내는 길 (DELETE)은 받지 않는다 (규격의 405). */
	@RequestMapping(path = PATH, method = { RequestMethod.GET, RequestMethod.DELETE })
	@NotAudited(reason = "아무것도 읽지도 바꾸지도 않고 405 로 답한다 (MCP 의 규격: 서버가 먼저 보내는 것이 없다)")
	ResponseEntity<Void> notOffered() {
		required();
		return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).header(HttpHeaders.ALLOW, "POST").build();
	}

	@RequestMapping(path = PATH, method = RequestMethod.POST)
	@Audited(action = "callMcp")
	ResponseEntity<String> post(@RequestBody(required = false) byte[] bytes,
			@RequestHeader(name = "MCP-Protocol-Version", required = false) String versionHeader,
			@RequestHeader(name = "Mcp-Method", required = false) String methodHeader,
			@RequestHeader(name = "Mcp-Name", required = false) String nameHeader,
			@RequestHeader(name = HttpHeaders.ORIGIN, required = false) String origin,
			@RequestHeader(name = HttpHeaders.HOST, required = false) String host) {
		// MCP 서버를 열지 않았으면 (기본) 이 주소는 404 다.
		required();
		// 브라우저의 다른 곳의 화면이 이 주소를 부르지 못하게 한다 (규격: Origin 이 있고 틀리면 403).
		if (origin != null && !sameHost(origin, host)) {
			AuditTrail.detail("refused", "origin");
			return reply(HttpStatus.FORBIDDEN, error(null, INVALID_REQUEST, "Origin 이 이 서버의 주소가 아닙니다.", null));
		}
		JsonNode message;
		try {
			// 본문은 UTF-8 의 JSON 이다 (요청의 머리가 무엇이라 적었든 그렇게 읽는다: 한글의 인자가 깨지지 않는다).
			message = this.json.readTree(bytes == null ? "" : new String(bytes, StandardCharsets.UTF_8));
		}
		catch (JacksonException e) {
			return reply(HttpStatus.BAD_REQUEST, error(null, PARSE_ERROR, "본문을 JSON 으로 읽지 못했습니다.", null));
		}
		if (message == null || !message.isObject() || !message.path("jsonrpc").isString()
				|| !"2.0".equals(message.path("jsonrpc").asString())) {
			// 묶음 (배열)은 받지 않는다: 요청 하나에 메시지 하나다.
			return reply(HttpStatus.BAD_REQUEST,
					error(null, INVALID_REQUEST, "JSON-RPC 2.0 의 메시지 하나를 보내세요 (묶음은 받지 않습니다).", null));
		}
		JsonNode id = message.get("id");
		JsonNode methodNode = message.get("method");
		if (methodNode == null) {
			// 클라이언트가 보낸 답이다 (서버가 묻는 것이 없으므로 올 일이 없다). 규격대로 받기만 한다.
			return ResponseEntity.accepted().build();
		}
		if (!methodNode.isString() || (id != null && !id.isString() && !id.isNumber())) {
			return reply(HttpStatus.BAD_REQUEST, error(null, INVALID_REQUEST, "method 는 글, id 는 글이나 수여야 합니다.", null));
		}
		String method = methodNode.asString();
		// 아는 방법의 이름만 남긴다: 모르는 이름은 호출자가 적은 글이라 그대로 남기지 않는다 (항목을 가르는 글자를 넣어 다른 항목처럼
		// 보이게 할 수 있다. 카드 N-11).
		AuditTrail.detail("method", KNOWN_METHODS.contains(method) ? method : "unknown");
		if (id == null) {
			// 알림 (앞 판의 notifications/initialized 따위): 받기만 한다. 하는 일이 없다.
			return ResponseEntity.accepted().build();
		}
		JsonNode params = message.path("params");
		if (!params.isMissingNode() && !params.isObject()) {
			return reply(HttpStatus.BAD_REQUEST, error(id, INVALID_PARAMS, "params 는 묶음이어야 합니다.", null));
		}
		JsonNode meta = params.path("_meta");
		boolean modern = meta.has(META_VERSION) && !"initialize".equals(method);
		AuditTrail.detail("protocol", modern ? MODERN : LEGACY);
		if (modern) {
			return modern(id, method, params, meta, versionHeader, methodHeader, nameHeader);
		}
		return legacy(id, method, params, versionHeader);
	}

	// ── 2026-07-28 ──────────────────────────────────────────────────────────

	private ResponseEntity<String> modern(JsonNode id, String method, JsonNode params, JsonNode meta, String versionHeader,
			String methodHeader, String nameHeader) {
		JsonNode asked = meta.get(META_VERSION);
		if (!asked.isString() || !MODERN.equals(asked.asString())) {
			return reply(HttpStatus.BAD_REQUEST, error(id, UNSUPPORTED_VERSION, "Unsupported protocol version", unsupported(asked)));
		}
		// 머리의 값은 본문의 값과 같아야 한다 (규격). 빠졌거나 다르면 받지 않는다.
		if (versionHeader == null || methodHeader == null) {
			return reply(HttpStatus.BAD_REQUEST, error(id, HEADER_MISMATCH,
					"Header mismatch: 머리 MCP-Protocol-Version 과 Mcp-Method 가 있어야 합니다.", null));
		}
		if (!MODERN.equals(versionHeader.strip()) || !method.equals(methodHeader.strip())) {
			return reply(HttpStatus.BAD_REQUEST, error(id, HEADER_MISMATCH,
					"Header mismatch: 머리 MCP-Protocol-Version, Mcp-Method 의 값이 본문의 값과 다릅니다.", null));
		}
		if (!meta.path(META_CAPABILITIES).isObject()) {
			return reply(HttpStatus.BAD_REQUEST, error(id, INVALID_PARAMS,
					"params._meta 에 " + META_CAPABILITIES + " (묶음)가 있어야 합니다.", null));
		}
		switch (method) {
			case "server/discover" -> {
				ObjectNode result = result(true);
				result.putArray("supportedVersions").add(MODERN).add(LEGACY);
				result.putObject("capabilities").putObject("tools");
				result.put("instructions", INSTRUCTIONS);
				cache(result);
				return reply(HttpStatus.OK, success(id, result));
			}
			case "tools/list" -> {
				ObjectNode result = result(true);
				result.set("tools", toolList());
				cache(result);
				return reply(HttpStatus.OK, success(id, result));
			}
			case "tools/call" -> {
				JsonNode name = params.path("name");
				if (!name.isString()) {
					return reply(HttpStatus.BAD_REQUEST, error(id, INVALID_PARAMS, "params.name 은 글이어야 합니다.", null));
				}
				String decoded = nameHeader == null ? null : decodeName(nameHeader.strip());
				if (decoded == null || !decoded.equals(name.asString())) {
					return reply(HttpStatus.BAD_REQUEST, error(id, HEADER_MISMATCH,
							"Header mismatch: 머리 Mcp-Name 이 없거나 본문의 params.name 과 다릅니다.", null));
				}
				return call(id, params, true);
			}
			default -> {
				// 새 판에는 처음 인사와 ping 이 없다. 모르는 것은 404 다 (규격).
				return reply(HttpStatus.NOT_FOUND, error(id, METHOD_NOT_FOUND, "Method not found: " + printable(method), null));
			}
		}
	}

	/** 새 판의 Mcp-Name 의 값. ASCII 로 적지 못하는 이름은 =?base64?…?= 로 싸서 온다. 풀지 못하면 null. */
	static String decodeName(String header) {
		if (header.startsWith("=?base64?") && header.endsWith("?=") && header.length() >= 11) {
			try {
				return new String(Base64.getDecoder().decode(header.substring(9, header.length() - 2)), StandardCharsets.UTF_8);
			}
			catch (IllegalArgumentException e) {
				return null;
			}
		}
		return header;
	}

	private ObjectNode unsupported(JsonNode asked) {
		ObjectNode data = this.json.createObjectNode();
		data.putArray("supported").add(MODERN).add(LEGACY);
		data.put("requested", asked.isString() ? printable(asked.asString()) : "");
		return data;
	}

	// ── 2025-11-25 ──────────────────────────────────────────────────────────

	private ResponseEntity<String> legacy(JsonNode id, String method, JsonNode params, String versionHeader) {
		if ("initialize".equals(method)) {
			// 받는 판을 답한다. 클라이언트가 다른 판을 청해도 이 서버가 앞 판으로 말하는 것은 2025-11-25 하나다.
			ObjectNode result = this.json.createObjectNode();
			result.put("protocolVersion", LEGACY);
			result.putObject("capabilities").putObject("tools");
			result.set("serverInfo", serverInfo());
			result.put("instructions", INSTRUCTIONS);
			return reply(HttpStatus.OK, success(id, result));
		}
		// 인사 뒤의 요청의 머리에 판이 있으면 받는 판이어야 한다. 없으면 그대로 받는다 (인사에서 정한 판으로 본다).
		if (versionHeader != null && !LEGACY.equals(versionHeader.strip())) {
			if (MODERN.equals(versionHeader.strip())) {
				return reply(HttpStatus.BAD_REQUEST, error(id, INVALID_PARAMS,
						"판 " + MODERN + " 의 요청에는 params._meta 에 " + META_VERSION + " 과 " + META_CAPABILITIES + " 가 있어야 합니다.", null));
			}
			return reply(HttpStatus.BAD_REQUEST,
					error(id, UNSUPPORTED_VERSION, "Unsupported protocol version", unsupported(this.json.stringNode(versionHeader.strip()))));
		}
		return switch (method) {
			case "ping" -> reply(HttpStatus.OK, success(id, this.json.createObjectNode()));
			case "tools/list" -> {
				ObjectNode result = this.json.createObjectNode();
				result.set("tools", toolList());
				yield reply(HttpStatus.OK, success(id, result));
			}
			case "tools/call" -> call(id, params, false);
			default -> reply(HttpStatus.OK, error(id, METHOD_NOT_FOUND, "Method not found: " + printable(method), null));
		};
	}

	// ── 도구 ────────────────────────────────────────────────────────────────

	private ArrayNode toolList() {
		ArrayNode list = this.json.createArrayNode();
		for (Tool tool : this.tools) {
			ObjectNode one = list.addObject();
			one.put("name", tool.name());
			one.put("title", tool.title());
			one.put("description", tool.description());
			ObjectNode schema = one.putObject("inputSchema");
			schema.put("type", "object");
			ObjectNode properties = schema.putObject("properties");
			tool.arguments().forEach((name, description) -> properties.putObject(name).put("type", "string").put("description", description));
			ArrayNode required = schema.putArray("required");
			tool.required().forEach(required::add);
			schema.put("additionalProperties", false);
			// 읽기만 하고, 이 제품의 자료만 읽는다.
			one.putObject("annotations").put("readOnlyHint", true).put("destructiveHint", false).put("idempotentHint", true)
				.put("openWorldHint", false);
		}
		return list;
	}

	private ResponseEntity<String> call(JsonNode id, JsonNode params, boolean modern) {
		JsonNode name = params.path("name");
		JsonNode arguments = params.path("arguments");
		if (!name.isString() || (!arguments.isMissingNode() && !arguments.isObject())) {
			return reply(modern ? HttpStatus.BAD_REQUEST : HttpStatus.OK,
					error(id, INVALID_PARAMS, "params.name 은 글, params.arguments 는 묶음이어야 합니다.", null));
		}
		Tool tool = this.tools.stream().filter(one -> one.name().equals(name.asString())).findFirst().orElse(null);
		if (tool == null) {
			return reply(modern ? HttpStatus.BAD_REQUEST : HttpStatus.OK,
					error(id, INVALID_PARAMS, "Unknown tool: " + printable(name.asString()), null));
		}
		AuditTrail.detail("tool", tool.name());
		// 인자는 글로 받는다 (수와 참·거짓도 글로 옮겨 받는다). 모르는 인자와 꼴이 틀린 인자는 도구의 오류다 (규격).
		Map<String, String> given = new LinkedHashMap<>();
		List<String> wrong = new ArrayList<>();
		for (Map.Entry<String, JsonNode> entry : arguments.isObject() ? arguments.properties() : List.<Map.Entry<String, JsonNode>>of()) {
			JsonNode value = entry.getValue();
			if (!tool.arguments().containsKey(entry.getKey()) || !(value.isString() || value.isNumber() || value.isBoolean() || value.isNull())) {
				wrong.add(entry.getKey());
			}
			// 없는 값 (null)과 빈 글은 적지 않은 것으로 받는다.
			else if (!value.isNull() && !(value.isString() && value.asString().isEmpty())) {
				given.put(entry.getKey(), value.isString() ? value.asString() : value.toString());
			}
		}
		// 무엇을 읽었는지를 감사 기록에 남긴다 (화면의 API 가 남기는 것과 같은 식별자). 찾은 글자 따위의 글은 남기지 않는다.
		for (String identifier : AUDITED_ARGUMENTS) {
			if (given.containsKey(identifier)) {
				AuditTrail.target(identifier, given.get(identifier));
			}
		}
		if (!wrong.isEmpty()) {
			toolFailed("INVALID_ARGUMENTS", AuditOutcome.FAILED);
			return reply(HttpStatus.OK, success(id, failed(modern, "INVALID_ARGUMENTS", "이 도구가 받지 않는 인자이거나 값이 글, 수, 참·거짓이"
					+ " 아닙니다: " + printable(String.join(", ", wrong)) + ". 받는 인자: " + String.join(", ", tool.arguments().keySet()) + ".")));
		}
		Object answer;
		try {
			answer = tool.call().apply(given);
		}
		catch (ApiProblemException e) {
			// 화면이 부르는 API 가 거부하는 것과 같은 까닭이다 (없는 문서, 권한, 틀린 값): 도구의 오류로 알린다.
			// 권한으로 거부된 것은 거부, 그 밖은 실패다: 답은 규격대로 200 이지만 감사 기록의 결과는 화면의 API 로 했을 때와 같다.
			toolFailed(e.code(), e.status() == HttpStatus.UNAUTHORIZED || e.status() == HttpStatus.FORBIDDEN ? AuditOutcome.DENIED
					: AuditOutcome.FAILED);
			return reply(HttpStatus.OK, success(id, failed(modern, e.code(), e.getMessage())));
		}
		catch (com.altumlab.tabnit.core.EntityNotFoundException e) {
			// 화면의 API 가 404 ENTITY_NOT_FOUND 로 답하는 것이다: 도구의 오류다.
			toolFailed("ENTITY_NOT_FOUND", AuditOutcome.FAILED);
			return reply(HttpStatus.OK, success(id, failed(modern, "ENTITY_NOT_FOUND", e.getMessage())));
		}
		catch (RuntimeException e) {
			log.error("MCP 의 도구 {} 를 부르다 오류가 났습니다.", tool.name(), e);
			// 예상하지 못한 오류에도 도구의 오류가 남는다 (앞 판의 답은 200 이다).
			toolFailed("INTERNAL_ERROR", AuditOutcome.FAILED);
			return reply(modern ? HttpStatus.INTERNAL_SERVER_ERROR : HttpStatus.OK, error(id, INTERNAL_ERROR, "Internal error", null));
		}
		ObjectNode result = result(modern);
		JsonNode structured = this.json.valueToTree(answer);
		// 구조가 있는 답과, 같은 것을 글로 적은 것을 함께 준다 (규격의 권고).
		result.putArray("content").addObject().put("type", "text").put("text", this.json.writeValueAsString(structured));
		result.set("structuredContent", structured);
		result.put("isError", false);
		return reply(HttpStatus.OK, success(id, result));
	}

	/** 도구의 오류를 감사 기록에 남긴다: 까닭의 코드와 결과 (거부나 실패). 답의 HTTP 상태는 규격대로다 (카드 N-11). */
	private static void toolFailed(String code, AuditOutcome outcome) {
		AuditTrail.detail("toolError", code);
		AuditTrail.outcome(outcome);
	}

	/** 감사 기록에 이름을 그대로 남기는 방법. 그 밖의 이름은 unknown 으로 남긴다. */
	private static final java.util.Set<String> KNOWN_METHODS = java.util.Set.of("initialize", "notifications/initialized", "ping",
			"server/discover", "tools/list", "tools/call");

	private ObjectNode failed(boolean modern, String code, String detail) {
		ObjectNode result = result(modern);
		result.putArray("content").addObject().put("type", "text").put("text", code + ": " + detail);
		result.put("isError", true);
		return result;
	}

	// ── 공통 ────────────────────────────────────────────────────────────────

	/** 답의 바탕. 새 판의 답에는 resultType 과 서버의 정보가 있다. */
	private ObjectNode result(boolean modern) {
		ObjectNode result = this.json.createObjectNode();
		if (modern) {
			result.put("resultType", "complete");
			result.putObject("_meta").set(META_SERVER, serverInfo());
		}
		return result;
	}

	/** 새 판: 도구의 목록과 서버의 소개는 토큰마다 다르지 않다. 다시 묻지 않아도 되는 시간을 알린다. */
	private static void cache(ObjectNode result) {
		result.put("ttlMs", TOOLS_TTL_MS);
		result.put("cacheScope", "public");
	}

	private ObjectNode serverInfo() {
		return this.json.createObjectNode().put("name", "tabnit-base").put("title", "Tabnit Base").put("version", this.version);
	}

	private ObjectNode success(JsonNode id, JsonNode result) {
		ObjectNode message = this.json.createObjectNode().put("jsonrpc", "2.0");
		message.set("id", id);
		message.set("result", result);
		return message;
	}

	private ObjectNode error(JsonNode id, int code, String text, JsonNode data) {
		ObjectNode message = this.json.createObjectNode().put("jsonrpc", "2.0");
		if (id != null) {
			message.set("id", id);
		}
		else {
			message.putNull("id");
		}
		ObjectNode error = message.putObject("error").put("code", code).put("message", text);
		if (data != null) {
			error.set("data", data);
		}
		return message;
	}

	private ResponseEntity<String> reply(HttpStatus status, ObjectNode message) {
		return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(this.json.writeValueAsString(message));
	}

	/** 클라이언트가 준 글을 오류의 문구에 옮길 때: 길이를 줄이고 줄을 흩뜨리는 글자를 뺀다. */
	private static String printable(String text) {
		String cut = text.length() > 100 ? text.substring(0, 100) + "…" : text;
		return cut.replaceAll("\\p{Cntrl}", " ");
	}

	/** Origin 의 호스트 (와 포트)가 이 요청의 Host 와 같은가. */
	static boolean sameHost(String origin, String host) {
		if (host == null) {
			return false;
		}
		int at = origin.indexOf("://");
		return at > 0 && origin.substring(at + 3).equalsIgnoreCase(host.strip());
	}
}
