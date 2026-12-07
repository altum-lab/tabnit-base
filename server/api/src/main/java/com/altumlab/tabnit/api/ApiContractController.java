package com.altumlab.tabnit.api;

import com.altumlab.tabnit.pack.MappedAttribute;
import com.altumlab.tabnit.pack.MappedEntity;
import com.altumlab.tabnit.pack.MappedRelation;
import com.altumlab.tabnit.pack.MappingDefinition;
import com.altumlab.tabnit.pack.PackDefinition;
import com.altumlab.tabnit.pack.PackDefinitions;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.ObjectMapper;

/**
 * 데이터 계약 (카드 I-12, D7 9절 "데이터 계약", D2 AD-578, AD-580): 제품의 API 규격을 보이고 내려 주며, 올린 규격과 견줘
 * 호환을 판정한다. 보기 권한으로 부른다. 저장하지 않는다: 판정은 감사 기록에 남는다.
 *
 * <p>견주는 계산은 {@link ApiContracts} 가 한다. 여기서는 받고, 영향을 꼽고, 돌려준다. 영향은 둘이다: 그 주소를 부르는
 * 화면 (화면의 코드에서 뽑아 실어 둔 표), 그 필드를 열로 읽는 Pack 의 매핑 (적재된 정의).
 */
@RestController
class ApiContractController {

	private static final String SPEC = "/contract/openapi.yaml";

	private static final String USAGE = "/contract/screen-usage.json";

	private final PackDefinitions packs;

	private final String productText;

	private final Map<String, Object> product;

	/** 화면마다 부르는 주소. 실린 표 그대로다. */
	private final List<ScreenUsage> usage;

	record Call(String method, String path) {
	}

	record ScreenUsage(String path, String label, List<Call> calls) {
	}

	ApiContractController(PackDefinitions packs, ObjectMapper json) {
		this.packs = packs;
		this.productText = resource(SPEC);
		this.product = ApiContracts.read(this.productText, "제품의");
		List<ScreenUsage> read = new ArrayList<>();
		Object table = json.readValue(resource(USAGE), Map.class).get("screens");
		if (table instanceof List<?> screens) {
			for (Object one : screens) {
				if (one instanceof Map<?, ?> screen && screen.get("calls") instanceof List<?> calls) {
					List<Call> listed = new ArrayList<>();
					for (Object call : calls) {
						if (call instanceof Map<?, ?> given && given.get("path") instanceof String path) {
							listed.add(new Call(given.get("method") instanceof String method ? method : null, path));
						}
					}
					read.add(new ScreenUsage(screen.get("path") instanceof String path ? path : null, String.valueOf(screen.get("label")),
							List.copyOf(listed)));
				}
			}
		}
		this.usage = List.copyOf(read);
	}

	private static String resource(String name) {
		try (InputStream in = ApiContractController.class.getResourceAsStream(name)) {
			if (in == null) {
				throw new IllegalStateException("앱에 " + name + " 이 실려 있지 않습니다. 빌드가 docs/api 의 파일을 넣었는지 확인하세요.");
			}
			return new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
		catch (IOException e) {
			throw new IllegalStateException("앱에 실린 " + name + " 을 읽지 못했습니다.", e);
		}
	}

	/** 규격의 ApiContract. */
	record Overview(String version, int operationCount, List<ApiContracts.Operation> operations) {
	}

	@GetMapping("/api/v1/api-contract")
	@Audited(action = "getApiContract")
	Overview overview() {
		List<ApiContracts.Operation> operations = ApiContracts.operations(this.product);
		return new Overview(ApiContracts.version(this.product), operations.size(), operations);
	}

	@GetMapping("/api/v1/api-contract-file")
	@Audited(action = "downloadApiContract")
	ResponseEntity<byte[]> file() {
		String version = ApiContracts.version(this.product);
		String name = "tabnit-openapi" + (version == null ? "" : "-" + version.replaceAll("[^0-9A-Za-z.-]", "_")) + ".yaml";
		return ResponseEntity.ok()
			.contentType(new MediaType("application", "yaml", StandardCharsets.UTF_8))
			.header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + "\"")
			.body(this.productText.getBytes(StandardCharsets.UTF_8));
	}

	/** 규격의 ApiContractChange. */
	record ChangeItem(String kind, boolean breaking, String method, String path, String operationId, String field, String before,
			String after, String message) {
	}

	/** 규격의 ApiContractScreenImpact: 그 화면이 부르는 주소 가운데 깨질 수 있는 것. */
	record ScreenImpact(String path, String label, List<Call> operations) {
	}

	/** 규격의 ApiContractPackImpact: 빠지거나 형식이 바뀐 필드를 열로 읽는 매핑. */
	record PackImpact(String packId, String inputSourceId, String inputSourceLabel, String operationId, String field, String column,
			boolean declared, List<String> attributes, List<String> relationTypes) {
	}

	/** 규격의 ApiContractComparison. */
	record Comparison(String verdict, String comparedWith, String beforeVersion, String afterVersion, int changeCount,
			int breakingCount, List<ChangeItem> changes, List<ScreenImpact> screens, List<PackImpact> packs) {
	}

	@PostMapping("/api/v1/api-contract-comparisons")
	@Audited(action = "compareApiContract")
	Comparison compare(@RequestParam(required = false) MultipartFile after, @RequestParam(required = false) MultipartFile before) {
		if (after == null) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_FILE", "after",
					"견줄 새 규격의 파일이 없습니다. after 에 OpenAPI 3 의 파일을 넣어 다시 보내세요.");
		}
		Map<String, Object> newer = read(after, "after", "뒤의");
		Map<String, Object> older = before == null ? this.product : read(before, "before", "앞의");
		ApiContracts.Compared compared = ApiContracts.compare(older, newer);
		List<ChangeItem> changes = compared.changes().stream()
			.map(change -> new ChangeItem(change.kind().name(), change.kind().breaking(), change.method(), change.path(),
					change.operationId(), change.field(), change.before(), change.after(), message(change)))
			.toList();
		List<ApiContracts.Change> breaking = compared.changes().stream().filter(change -> change.kind().breaking()).toList();
		// 화면의 영향은 제품의 규격과 견줄 때만 꼽는다: 올린 두 규격은 밖의 시스템의 것이라 제품의 화면이 부르지 않는다.
		List<ScreenImpact> screens = before == null ? screens(breaking) : List.of();
		List<PackImpact> impacted = packs(breaking);
		String verdict = breaking.isEmpty() ? "PASS" : "WARNING";
		AuditTrail.detail("verdict", verdict);
		AuditTrail.detail("comparedWith", before == null ? "PRODUCT" : "UPLOADED");
		AuditTrail.detail("changes", Integer.toString(changes.size()));
		AuditTrail.detail("breaking", Integer.toString(breaking.size()));
		return new Comparison(verdict, before == null ? "PRODUCT" : "UPLOADED", compared.beforeVersion(), compared.afterVersion(),
				changes.size(), breaking.size(), changes, screens, impacted);
	}

	private static Map<String, Object> read(MultipartFile file, String field, String which) {
		byte[] content = EditionsController.content(file);
		String text;
		try {
			text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
				.onUnmappableCharacter(CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(content)).toString();
		}
		catch (CharacterCodingException e) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_API_CONTRACT", field,
					which + " 규격이 UTF-8 의 글이 아닙니다. OpenAPI 3 의 YAML 이나 JSON 파일을 올리세요.");
		}
		try {
			return ApiContracts.read(text, which);
		}
		catch (ApiContracts.Unreadable e) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_API_CONTRACT", field, e.getMessage());
		}
	}

	/** 깨질 수 있는 주소를 부르는 화면. 표의 차례 그대로다. 메서드를 모르는 호출은 그 주소의 어느 메서드에든 맞는다. */
	private List<ScreenImpact> screens(List<ApiContracts.Change> breaking) {
		TreeSet<String> broken = new TreeSet<>();
		breaking.forEach(change -> broken.add(change.path() + " " + change.method()));
		List<ScreenImpact> impacts = new ArrayList<>();
		for (ScreenUsage screen : this.usage) {
			TreeMap<String, Call> hit = new TreeMap<>();
			for (Call call : screen.calls()) {
				for (String key : broken) {
					String path = key.substring(0, key.lastIndexOf(' '));
					String method = key.substring(key.lastIndexOf(' ') + 1);
					if (path.equals(call.path()) && (call.method() == null || call.method().equals(method))) {
						hit.put(key, new Call(method, path));
					}
				}
			}
			if (!hit.isEmpty()) {
				impacts.add(new ScreenImpact(screen.path(), screen.label(), List.copyOf(hit.values())));
			}
		}
		return impacts;
	}

	/**
	 * 응답에서 빠지거나 형식이 바뀐 필드를 열로 읽는 매핑 (D2 AD-580). 그 입력 자료가 오는 주소를 적은 매핑은 그 주소의 것만,
	 * 적지 않은 매핑은 열의 이름이 필드의 이름과 같은 것을 꼽는다 (declared 가 false: 이름이 우연히 같을 수 있다).
	 * 주소가 빠졌으면 그 주소를 적은 매핑을 꼽는다. Pack, 입력 자료, 주소, 필드의 글자 코드 순이다.
	 */
	private List<PackImpact> packs(List<ApiContracts.Change> breaking) {
		TreeMap<String, PackImpact> impacts = new TreeMap<>();
		for (String packId : this.packs.packIds()) {
			PackDefinition pack = this.packs.find(packId).orElse(null);
			if (pack == null) {
				continue;
			}
			for (MappingDefinition mapping : pack.mappings()) {
				for (ApiContracts.Change change : breaking) {
					boolean declared = mapping.contractOperation() != null;
					if (declared && !mapping.contractOperation().equals(change.operationId())) {
						continue;
					}
					String column = null;
					if (change.kind() == ApiContracts.Kind.OPERATION_REMOVED) {
						if (!declared) {
							continue;
						}
					}
					else if (change.kind() == ApiContracts.Kind.RESPONSE_FIELD_REMOVED
							|| change.kind() == ApiContracts.Kind.RESPONSE_FIELD_TYPE_CHANGED) {
						column = leaf(change.field());
						if (column == null || !mapping.readColumns().contains(column)) {
							continue;
						}
					}
					else {
						continue;
					}
					List<String> attributes = new ArrayList<>();
					List<String> relationTypes = new ArrayList<>();
					if (column != null) {
						for (MappedEntity entity : mapping.entities()) {
							for (MappedAttribute attribute : entity.attributes()) {
								if (column.equals(attribute.column()) && !attributes.contains(attribute.attributeName())) {
									attributes.add(attribute.attributeName());
								}
							}
						}
						for (MappedRelation relation : mapping.relations()) {
							if ((column.equals(relation.source().keyColumn()) || column.equals(relation.target().keyColumn()))
									&& !relationTypes.contains(relation.relationType())) {
								relationTypes.add(relation.relationType());
							}
						}
					}
					String key = packId + "\u0000" + mapping.inputSourceId() + "\u0000" + change.path() + "\u0000" + change.method() + "\u0000"
							+ change.field();
					impacts.put(key, new PackImpact(packId, mapping.inputSourceId(), mapping.shownLabel(), change.operationId(),
							change.field(), column, declared, List.copyOf(attributes), List.copyOf(relationTypes)));
				}
			}
		}
		return List.copyOf(impacts.values());
	}

	/** 필드의 자리의 마지막 이름: 표의 열의 이름과 견준다. 이름이 없으면 (목록 자체 따위) null. */
	private static String leaf(String field) {
		if (field == null) {
			return null;
		}
		String last = field.substring(field.lastIndexOf('.') + 1);
		while (last.endsWith("[]")) {
			last = last.substring(0, last.length() - 2);
		}
		return last.isEmpty() ? null : last;
	}

	private static String message(ApiContracts.Change change) {
		String at = change.method() + " " + change.path();
		String field = change.field();
		return switch (change.kind()) {
			case OPERATION_ADDED -> "주소 " + at + " 를 더했습니다. 부르던 쪽에 닿지 않습니다.";
			case OPERATION_REMOVED -> "주소 " + at + " 를 뺐습니다. 이 주소를 부르던 쪽이 깨집니다.";
			case RESPONSE_FIELD_ADDED -> at + " 의 응답에 " + field + " 을(를) 더했습니다. 부르던 쪽에 닿지 않습니다.";
			case RESPONSE_FIELD_REMOVED -> at + " 의 응답에서 " + field + " 을(를) 뺐습니다. 이 필드를 읽던 쪽이 깨질 수 있습니다.";
			case RESPONSE_FIELD_TYPE_CHANGED -> at + " 의 응답의 " + field + " 의 형식이 " + change.before() + " 에서 " + change.after()
					+ " (으)로 바뀌었습니다. 이 필드를 읽던 쪽이 깨질 수 있습니다.";
			case REQUEST_FIELD_ADDED_OPTIONAL -> at + " 의 요청에 선택 항목 " + field + " 을(를) 더했습니다. 부르던 쪽에 닿지 않습니다.";
			case REQUEST_FIELD_ADDED_REQUIRED -> at + " 의 요청에 필수 항목 " + field + " 을(를) 더했습니다. 이 항목 없이 부르던 쪽이 거부됩니다.";
			case REQUEST_FIELD_REMOVED -> at + " 의 요청에서 " + field + " 을(를) 뺐습니다. 이 항목을 보내던 쪽이 거부되거나 무시될 수 있습니다.";
			case REQUEST_FIELD_NOW_REQUIRED -> at + " 의 요청의 " + field + " 이(가) 선택에서 필수로 바뀌었습니다. 이 항목 없이 부르던 쪽이 거부됩니다.";
			case REQUEST_FIELD_NOW_OPTIONAL -> at + " 의 요청의 " + field + " 이(가) 필수에서 선택으로 바뀌었습니다. 부르던 쪽에 닿지 않습니다.";
			case REQUEST_FIELD_TYPE_CHANGED -> at + " 의 요청의 " + field + " 의 형식이 " + change.before() + " 에서 " + change.after()
					+ " (으)로 바뀌었습니다. 앞의 형식으로 보내던 쪽이 거부될 수 있습니다.";
		};
	}
}
