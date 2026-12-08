package com.altumlab.tabnit.api;

import com.altumlab.tabnit.core.AttributeValue;
import com.altumlab.tabnit.core.AttributeValueQuery;
import com.altumlab.tabnit.core.EntityPage;
import com.altumlab.tabnit.core.EntityRef;
import com.altumlab.tabnit.core.EntitySearchQuery;
import com.altumlab.tabnit.document.BindingInvalidException;
import com.altumlab.tabnit.document.BindingReader;
import com.altumlab.tabnit.document.DocumentBinding;
import com.altumlab.tabnit.document.LinkMatcher;
import com.altumlab.tabnit.pack.AttributeDefinition;
import com.altumlab.tabnit.pack.EntityTypeDefinition;
import com.altumlab.tabnit.pack.MappingDefinition;
import com.altumlab.tabnit.pack.PackDefinition;
import com.altumlab.tabnit.pack.PackWarning;
import com.altumlab.tabnit.pack.RelationTypeDefinition;
import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * 문서 통합의 Pack 의 선언 ({@code documents.ttl}, D6 9-1절)을 문서 모듈과 Pack 의 정의 사이에서 잇는다 (카드 M-05, D2 AD-599).
 *
 * <p>문서 모듈은 Pack 의 정의를 모르고 엔진은 그 파일을 모른다. 그래서 여기서 한다: 적재한 뒤에 그 파일을 문서 모듈에 읽히고,
 * 적은 이름이 적재된 정의에 있는지를 pack 의 공개 API 로 보고, 글에서 찾을 후보를 core 에서 읽어 문서 모듈에 넘긴다.
 */
final class DocumentBindings {

	/** 선언 파일의 이름. Pack 폴더 바로 아래에 둔다. */
	static final String FILE = "documents.ttl";

	/** 선언 파일의 크기의 한도. 넘으면 받지 않는다. */
	static final long MAX_BYTES = 1024 * 1024;

	/** 개체를 한 번에 읽는 수. */
	private static final int PAGE = 500;

	private final DocumentIntegration integration;

	private final EntitySearchQuery entities;

	private final AttributeValueQuery values;

	DocumentBindings(DocumentIntegration integration, EntitySearchQuery entities, AttributeValueQuery values) {
		this.integration = integration;
		this.entities = entities;
		this.values = values;
	}

	/** 문서 통합이 켜져 있는가. */
	boolean enabled() {
		return this.integration.enabled();
	}

	/**
	 * 선언을 읽다가 오류가 났을 때: 적어 둔 선언을 지우고 (지우지 못하면 그 오류도 기록에 남긴다) 알림을 돌려준다. 앞의 선언이
	 * 남아 쓰이지 않게 한다.
	 */
	List<PackWarning> failed(String packId) {
		try {
			this.integration.documents().removeBinding(packId);
		}
		catch (RuntimeException e) {
			LOG.error("적어 둔 문서 통합의 선언을 지우지 못했습니다: Pack {}", packId, e);
		}
		return List.of(new PackWarning(FILE, FILE, "문서 통합의 선언을 읽다가 오류가 났습니다 (Pack 의 적재는 되었습니다). 서버의 기록을"
				+ " 확인하고, 파일을 읽을 수 있게 한 뒤 다시 적재하세요. 그때까지 이 Pack 에 문서를 올리지 못합니다."));
	}

	private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(DocumentBindings.class);

	/**
	 * Pack 을 적재한 뒤에 부른다: 그 폴더의 선언 파일을 읽어 적어 둔다. 문서 통합이 꺼져 있으면 아무 일도 하지 않는다.
	 * 파일이 없으면 적어 둔 것을 지운다. 틀린 선언은 받지 않고 (적어 둔 것도 지운다) 어느 항목이 왜 틀렸는지를 돌려준다:
	 * Pack 의 적재는 그대로 된다.
	 *
	 * @return 선언의 문제. 없으면 비어 있다
	 */
	List<PackWarning> refresh(PackDefinition definition, Path folder, Instant readAt) {
		if (!this.integration.enabled()) {
			return List.of();
		}
		String packId = definition.packId();
		Path file = folder.resolve(FILE);
		if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
			this.integration.documents().removeBinding(packId);
			return List.of();
		}
		if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
			// 링크나 폴더는 읽지 않는다. 조용히 지나가지 않는다.
			this.integration.documents().removeBinding(packId);
			return List.of(new PackWarning(FILE, FILE, "보통의 파일이 아닙니다 (링크나 폴더). 문서 통합의 선언을 받지 않았습니다."
					+ " Pack 폴더에 파일로 두고 다시 적재하세요."));
		}
		List<PackWarning> warnings = new ArrayList<>();
		String text = null;
		try {
			if (Files.size(file) > MAX_BYTES) {
				warnings.add(new PackWarning(FILE, FILE, "파일이 너무 큽니다 (한도 " + MAX_BYTES + " 바이트). 선언을 줄이세요."));
			}
			else {
				text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
					.onUnmappableCharacter(CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(Files.readAllBytes(file))).toString();
			}
		}
		catch (CharacterCodingException e) {
			warnings.add(new PackWarning(FILE, FILE, "UTF-8 로 읽히지 않습니다. 파일을 UTF-8 로 저장하세요."));
		}
		catch (IOException e) {
			throw new java.io.UncheckedIOException("문서 통합의 선언 파일을 읽지 못했습니다: " + FILE, e);
		}
		if (text != null) {
			try {
				for (DocumentBinding binding : BindingReader.read(text, packId)) {
					for (BindingInvalidException.Problem problem : check(binding, definition)) {
						warnings.add(new PackWarning(FILE, problem.item(), problem.message()));
					}
				}
			}
			catch (BindingInvalidException e) {
				for (BindingInvalidException.Problem problem : e.problems()) {
					warnings.add(new PackWarning(FILE, problem.item(), problem.message()));
				}
			}
		}
		if (warnings.isEmpty()) {
			this.integration.documents().saveBinding(packId, definition.packVersion(), text, readAt);
			return List.of();
		}
		this.integration.documents().removeBinding(packId);
		warnings.add(new PackWarning(FILE, FILE, "문서 통합의 선언을 받지 않았습니다 (Pack 의 적재는 되었습니다). 위의 것을 고쳐 다시"
				+ " 적재하기 전에는 이 Pack 에 문서를 올리지 못합니다."));
		return List.copyOf(warnings);
	}

	/**
	 * 그 Pack 의 그 문서 유형의 선언. 지금의 정의와 맞는 것만 준다 (선언을 읽은 뒤에 정의가 되돌려졌을 수 있다).
	 *
	 * @throws ApiProblemException 선언이 없거나 지금의 정의와 맞지 않을 때 (409 DOCUMENT_BINDING_MISSING), 그 문서 유형의
	 *         선언이 없을 때 (400)
	 */
	DocumentBinding required(PackDefinition definition, String documentType) {
		List<DocumentBinding> bindings;
		try {
			bindings = this.integration.required().bindings(definition.packId());
		}
		catch (BindingInvalidException e) {
			// 적어 둔 글은 읽어 보고 적은 것이다. 읽히지 않으면 적어 둔 것이 상했다.
			throw new IllegalStateException("적어 둔 문서 통합의 선언이 읽히지 않습니다: Pack " + definition.packId(), e);
		}
		if (bindings.isEmpty()) {
			throw new ApiProblemException(org.springframework.http.HttpStatus.CONFLICT, "DOCUMENT_BINDING_MISSING", "packId",
					"Pack " + definition.packId() + " 에 문서 통합의 선언이 없습니다. Pack 폴더에 " + FILE + " 을 두고 (문서가 될 개체"
							+ " 유형과 가리킬 개체의 유형을 적는다) 다시 적재하세요.");
		}
		Optional<DocumentBinding> found = bindings.stream().filter(binding -> binding.documentType().equals(documentType)).findFirst();
		if (found.isEmpty()) {
			throw new ApiProblemException(org.springframework.http.HttpStatus.BAD_REQUEST, "INVALID_DOCUMENT", "documentType",
					"문서 유형 " + documentType + " 은(는) Pack " + definition.packId() + " 의 문서 통합의 선언에 없습니다. 선언한 문서 유형: "
							+ String.join(", ", bindings.stream().map(DocumentBinding::documentType).toList()) + ".");
		}
		List<BindingInvalidException.Problem> problems = check(found.get(), definition);
		if (!problems.isEmpty()) {
			throw new ApiProblemException(org.springframework.http.HttpStatus.CONFLICT, "DOCUMENT_BINDING_MISSING", "packId",
					"Pack " + definition.packId() + " 의 문서 통합의 선언이 지금의 정의와 맞지 않습니다 (" + problems.get(0).message()
							+ "). " + FILE + " 을 고쳐 다시 적재하세요.");
		}
		return found.get();
	}

	/** 선언이 적재된 정의와 맞는가 (D6 9-1절의 표). 문제를 모두 모아 준다. 차례는 정해져 있다. */
	static List<BindingInvalidException.Problem> check(DocumentBinding binding, PackDefinition definition) {
		List<BindingInvalidException.Problem> problems = new ArrayList<>();
		String item = binding.documentType();
		Set<String> sensitive = definition.sensitiveAttributes();
		if (definition.entityTypeLabelOf(binding.documentType()).isEmpty()) {
			problems.add(new BindingInvalidException.Problem(item, "doc:documentType " + binding.documentType()
					+ " 은(는) 온톨로지의 개체 유형이 아닙니다. 온톨로지에 적은 이름을 적으세요."));
			return problems;
		}
		for (String property : binding.revisionProperty() == null ? List.of(binding.titleProperty())
				: List.of(binding.titleProperty(), binding.revisionProperty())) {
			if (!hasAttribute(definition, binding.documentType(), property)) {
				problems.add(new BindingInvalidException.Problem(item, "속성 " + property + " 은(는) 문서 유형 " + binding.documentType()
						+ " 의 속성이 아닙니다. 그 유형의 속성을 적으세요."));
			}
		}
		Optional<MappingDefinition> mapping = definition.mappings().stream()
			.filter(one -> one.inputSourceId().equals(binding.inputSource())).findFirst();
		if (mapping.isEmpty()) {
			problems.add(new BindingInvalidException.Problem(item, "doc:inputSource \"" + binding.inputSource()
					+ "\" 은(는) 이 Pack 의 매핑에 없는 입력 자료입니다. 매핑의 tabnit:inputSourceId 를 적으세요."));
		}
		else if ((mapping.get().primaryEntity() == null || !binding.documentType().equals(mapping.get().primaryEntity().entityType()))
				&& mapping.get().entities().stream().noneMatch(one -> one.entityType().equals(binding.documentType()))) {
			problems.add(new BindingInvalidException.Problem(item, "입력 자료 \"" + binding.inputSource() + "\" 의 매핑이 문서 유형 "
					+ binding.documentType() + " 의 개체를 만들지 않습니다. 그 매핑의 주 개체나 개체에 그 유형을 적으세요."));
		}
		// 가리킬 유형에 어떤 유형과 그 하위 유형을 함께 적으면 하위 유형의 개체가 어느 관계 유형으로 이어지는지 정할 수 없다.
		for (DocumentBinding.Target one : binding.targets()) {
			for (DocumentBinding.Target other : binding.targets()) {
				if (!one.entityType().equals(other.entityType()) && definition.entityTypeLabelOf(one.entityType()).isPresent()
						&& withAncestors(definition, one.entityType()).contains(other.entityType())) {
					problems.add(new BindingInvalidException.Problem(item, "가리킬 유형에 " + other.entityType() + " 과(와) 그 하위 유형 "
							+ one.entityType() + " 을(를) 함께 적었습니다. 하위 유형의 개체도 찾으므로 상위 유형 하나만 적으세요."));
				}
			}
		}
		for (DocumentBinding.Target target : binding.targets()) {
			if (definition.entityTypeLabelOf(target.entityType()).isEmpty()) {
				problems.add(new BindingInvalidException.Problem(item, "doc:entityType " + target.entityType()
						+ " 은(는) 온톨로지의 개체 유형이 아닙니다. 온톨로지에 적은 이름을 적으세요."));
				continue;
			}
			Optional<RelationTypeDefinition> relation = definition.relationTypes().stream()
				.filter(one -> one.name().equals(target.relationType())).findFirst();
			if (relation.isEmpty()) {
				problems.add(new BindingInvalidException.Problem(item, "doc:relationType " + target.relationType()
						+ " 은(는) 온톨로지의 관계 유형이 아닙니다. 온톨로지에 적은 이름을 적으세요."));
			}
			else if (!withAncestors(definition, binding.documentType()).contains(relation.get().sourceType())
					|| !withAncestors(definition, target.entityType()).contains(relation.get().targetType())) {
				problems.add(new BindingInvalidException.Problem(item, "관계 유형 " + target.relationType() + " 은(는) "
						+ relation.get().sourceType() + " 에서 " + relation.get().targetType() + " (으)로 가는 것입니다. 출발이 문서 유형 "
						+ binding.documentType() + " (이거나 그 상위 유형)이고 도착이 " + target.entityType()
						+ " (이거나 그 상위 유형)인 관계 유형을 적으세요."));
			}
			else if (mapping.isPresent() && mapping.get().relations().stream()
				.noneMatch(one -> one.relationType().equals(target.relationType()))) {
				problems.add(new BindingInvalidException.Problem(item, "입력 자료 \"" + binding.inputSource() + "\" 의 매핑이 관계 유형 "
						+ target.relationType() + " 의 관계를 만들지 않습니다. 그 매핑에 그 관계를 적으세요."));
			}
			List<String> attributes = new ArrayList<>(target.identifiers());
			attributes.remove(DocumentBinding.ENTITY_KEY);
			attributes.addAll(target.names());
			for (String attribute : new TreeSet<>(attributes)) {
				if (!hasAttribute(definition, target.entityType(), attribute)) {
					problems.add(new BindingInvalidException.Problem(item, "속성 " + attribute + " 은(는) 개체 유형 " + target.entityType()
							+ " 의 속성이 아닙니다. 그 유형의 속성을 적으세요."));
				}
				else if (sensitive.contains(attribute)) {
					// 대표가 정했다 (D2 AD-602): 글에서 찾은 값이 근거 위치로 드러난다.
					problems.add(new BindingInvalidException.Problem(item, "속성 " + attribute + " 은(는) 가릴 속성입니다. 가릴 속성은"
							+ " 식별자 (doc:identifier)나 이름 (doc:name)으로 쓸 수 없습니다. 다른 속성을 적으세요."));
				}
			}
		}
		return problems;
	}

	/** 그 속성이 그 유형 (이나 그 상위 유형)의 속성인가. */
	private static boolean hasAttribute(PackDefinition definition, String entityType, String attribute) {
		Set<String> types = withAncestors(definition, entityType);
		for (AttributeDefinition one : definition.attributes()) {
			if (one.name().equals(attribute) && types.contains(one.entityType())) {
				return true;
			}
		}
		return false;
	}

	/** 그 유형과 그 상위 유형 모두. */
	private static Set<String> withAncestors(PackDefinition definition, String entityType) {
		TreeSet<String> found = new TreeSet<>();
		List<String> todo = new ArrayList<>(List.of(entityType));
		while (!todo.isEmpty()) {
			String type = todo.remove(todo.size() - 1);
			if (!found.add(type)) {
				continue;
			}
			for (EntityTypeDefinition one : definition.entityTypes()) {
				if (one.name().equals(type)) {
					todo.addAll(one.parents());
				}
			}
		}
		return found;
	}

	/** 그 유형과 그 하위 유형 모두. 이름의 글자 코드 순. */
	static TreeSet<String> withDescendants(PackDefinition definition, String entityType) {
		TreeSet<String> found = new TreeSet<>();
		for (EntityTypeDefinition one : definition.entityTypes()) {
			if (withAncestors(definition, one.name()).contains(entityType)) {
				found.add(one.name());
			}
		}
		found.add(entityType);
		return found;
	}

	/**
	 * 글에서 찾을 후보: 가리킬 유형 (과 그 하위 유형)의 개체의 키와, 그 날에 유효한 식별자와 이름의 속성 값. 엔진에서 읽는다.
	 *
	 * @param asOf 그 개정의 유효 시작일
	 */
	List<LinkMatcher.Candidate> candidates(PackDefinition definition, DocumentBinding binding, LocalDate asOf) {
		List<LinkMatcher.Candidate> candidates = new ArrayList<>();
		for (DocumentBinding.Target target : binding.targets()) {
			TreeSet<String> types = withDescendants(definition, target.entityType());
			for (int offset = 0;; offset += PAGE) {
				EntityPage page = this.entities.search(definition.packId(), "", types, asOf, offset, PAGE);
				List<String> ids = new ArrayList<>();
				for (EntityRef entity : page.entities()) {
					ids.add(entity.id());
					if (target.identifiers().contains(DocumentBinding.ENTITY_KEY)) {
						candidates.add(new LinkMatcher.Candidate(entity.id(), LinkMatcher.Method.IDENTIFIER, DocumentBinding.ENTITY_KEY,
								entity.entityKey()));
					}
				}
				if (!ids.isEmpty() && (target.identifiers().size() > (target.identifiers().contains(DocumentBinding.ENTITY_KEY) ? 1 : 0)
						|| !target.names().isEmpty())) {
					for (AttributeValue value : this.values.valuesAsOf(ids, asOf)) {
						if (target.identifiers().contains(value.attributeName())) {
							candidates.add(new LinkMatcher.Candidate(value.entityId(), LinkMatcher.Method.IDENTIFIER, value.attributeName(),
									value.value()));
						}
						else if (target.names().contains(value.attributeName())) {
							candidates.add(new LinkMatcher.Candidate(value.entityId(), LinkMatcher.Method.NAME, value.attributeName(),
									value.value()));
						}
					}
				}
				if (offset + PAGE >= page.total() || page.entities().isEmpty()) {
					break;
				}
			}
		}
		return candidates;
	}
}
