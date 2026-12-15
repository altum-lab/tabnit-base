package com.altumlab.tabnit.api;

import com.altumlab.tabnit.assist.AssistModel;
import com.altumlab.tabnit.assist.ModelUnavailableException;
import com.altumlab.tabnit.assist.OntologyDrafter;
import com.altumlab.tabnit.pack.RuleDraft;
import com.altumlab.tabnit.pack.RuleDrafts;
import java.time.Clock;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 온톨로지의 초안의 제안 (규격의 suggestRuleDraftOntology. AI 기능의 7-6, D7 10절 "규칙 워크벤치", D2 AD-620, 카드 N-07).
 *
 * <p>여기서 잇는다: 작업 사본의 정의를 pack 에서 읽어 ({@link RuleDrafts}) assist 에 건네고 ({@link OntologyDrafter}), 모델의
 * 답에서 받을 수 있는 줄을 돌려준다. <b>제안은 작업 사본에 넣지 않는다</b>: 사람이 고르고 고친 것만 작업 사본의 더하는
 * 주소로 들어간다. pack 은 모델을 모르고 assist 는 pack 을 모른다.
 *
 * <p>모델 자리 ({@link ModelSlot})가 꺼져 있으면 (기본) 409 이고 모델을 부르지 않는다. 준 글은 보관하지 않고 기록 (로그)과 감사
 * 기록에 옮기지 않는다.
 */
@RestController
class RuleDraftSuggestionsController {

	static final String PATH = "/api/v1/rule-draft-ontology-suggestions";

	private final RuleDrafts drafts;

	private final ModelSlot slot;

	private final Clock clock;

	RuleDraftSuggestionsController(RuleDrafts drafts, ModelSlot slot, Clock clock) {
		this.drafts = drafts;
		this.slot = slot;
		this.clock = clock;
	}

	@PostMapping(PATH)
	@Audited(action = "suggestRuleDraftOntology")
	OntologyDrafter.Draft suggest(@RequestBody Map<String, Object> request, Authentication authentication) {
		// 작업 사본의 다른 주소와 같다: 로그인한 사용자만 다룬다.
		if (authentication == null || authentication instanceof ApiTokenFilter.TokenAuthentication) {
			throw new ApiProblemException(HttpStatus.FORBIDDEN, "RULE_DRAFT_NEEDS_LOGIN", null,
					"규칙의 작업 사본은 로그인한 사용자만 다룹니다. 토큰으로는 할 수 없습니다. Pack 관리 권한이 있는 사용자가 로그인해 하세요.");
		}
		if (!(request.get("packId") instanceof String packId) || packId.isEmpty()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_PACK_ID", "packId",
					"Pack 의 식별자가 없습니다. packId 에 Pack 의 식별자를 넣어 다시 보내세요.");
		}
		if (!PackLoading.isAcceptableName(packId)) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_PACK_ID", "packId",
					"Pack 의 이름에 쓸 수 없는 글자가 있거나 너무 깁니다. 영어 소문자, 숫자, 붙임표(-)만 써서 100자 이하로 적어 다시 보내세요.");
		}
		AuditTrail.target("packId", packId);
		// 꺼져 있으면 여기서 409 다: 아래의 어느 것도 하지 않는다.
		AssistModel model = this.slot.required();
		if (model.chatModel() == null) {
			throw new ApiProblemException(HttpStatus.CONFLICT, "DOCUMENT_MODEL_DISABLED", null,
					"이 서버에는 대화의 모델이 정해져 있지 않습니다. 서버를 운영하는 사람이 설치 설정에 대화의 모델의 이름을 적어야 합니다."
							+ " 유형과 관계 유형, 속성을 손으로 더하는 것은 그대로 쓸 수 있습니다.");
		}
		if (!(request.get("text") instanceof String text) || text.isBlank() || text.indexOf('\u0000') >= 0
				|| text.codePointCount(0, text.length()) > OntologyDrafter.MAX_MATERIAL) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "INVALID_SUGGESTION_MATERIAL", "text",
					"업무 자료의 글 (text)이 없거나 너무 깁니다. 비어 있지 않은 " + OntologyDrafter.MAX_MATERIAL + "자까지의 글을 넣어 다시"
							+ " 보내세요.");
		}
		// 작업 사본을 읽지 못하는 까닭 (낡았다, Pack 이 없다 따위)은 작업 사본의 다른 주소와 같은 오류로 알린다.
		RuleDraft draft = RuleDraftsController.guarded(() -> this.drafts.find(packId, this.clock.instant()))
			.orElseThrow(() -> new ApiProblemException(HttpStatus.NOT_FOUND, "RULE_DRAFT_NOT_FOUND", null,
					"Pack " + packId + " 의 작업 사본이 없습니다. 작업 사본을 만든 뒤에 초안을 청하세요."));
		OntologyDrafter.Known known = new OntologyDrafter.Known(
				draft.ontology().entityTypes().stream()
					.map(type -> new OntologyDrafter.EntityType(type.name(), type.label(), type.parents()))
					.toList(),
				draft.ontology().relationTypes().stream()
					.map(relation -> new OntologyDrafter.RelationType(relation.name(), relation.label(), relation.sourceType(),
							relation.targetType(), relation.impactDirection().name()))
					.toList(),
				draft.ontology().attributes().stream()
					.map(attribute -> new OntologyDrafter.Attribute(attribute.name(), attribute.label(), attribute.entityType(),
							attribute.valueFormat().name()))
					.toList());
		// 감사 기록에는 글을 남기지 않는다: 길이와 결과의 수만 남긴다.
		AuditTrail.detail("model", model.chatModel());
		AuditTrail.detail("textLength", String.valueOf(text.codePointCount(0, text.length())));
		OntologyDrafter.Draft suggested;
		try {
			suggested = OntologyDrafter.draft(model, known, text);
		}
		catch (ModelUnavailableException e) {
			AuditTrail.detail("modelFailure", e.reason().name());
			throw new ApiProblemException(HttpStatus.BAD_GATEWAY, "DOCUMENT_MODEL_UNAVAILABLE", null,
					"모델이 답하지 않았거나 초안으로 읽을 수 없는 답을 줬습니다 (" + e.reason().name() + "). 작업 사본은 그대로입니다."
							+ " 잠시 뒤 다시 청하거나 서버를 운영하는 사람에게 모델의 연결을 확인해 달라고 하세요.");
		}
		AuditTrail.detail("entityTypes", String.valueOf(suggested.entityTypes().size()));
		AuditTrail.detail("relationTypes", String.valueOf(suggested.relationTypes().size()));
		AuditTrail.detail("attributes", String.valueOf(suggested.attributes().size()));
		AuditTrail.detail("skipped", String.valueOf(suggested.skipped().size()));
		return suggested;
	}
}
