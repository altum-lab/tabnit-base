package com.altumlab.tabnit.api;

import com.altumlab.tabnit.assist.AssistModel;
import com.altumlab.tabnit.assist.ModelUnavailableException;
import java.util.List;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 모델 자리의 연결 시험 (규격의 testDocumentModel. AI 기능의 7-1: 앞의 6-8. D7 10-1절, D2 AD-608, AD-619, 카드 M-14, N-02).
 *
 * <p>주소와 규격의 이름에 document 가 남아 있다 (문서 통합의 것으로 만들었다): 문서 통합이 꺼져 있어도 답한다 (AD-619).
 *
 * <p>설치 설정에 적은 모델의 주소에 정해진 짧은 글로 한 번씩 물어 본다 (대화, 임베딩). <b>문서의 글을 보내지 않는다.</b>
 * 서버를 운영하는 사람이 주소와 모델의 이름과 접속 키가 맞는지 보는 데 쓴다 (소스의 연결 테스트와 같은 자리다).
 */
@RestController
class ModelController {

	static final String TESTS_PATH = "/api/v1/document-model-tests";

	/** 연결 시험에 보내는 글. 문서의 글이 아니다. */
	static final String PROBE = "연결 시험입니다.";


	private final ModelSlot slot;

	ModelController(ModelSlot slot) {
		this.slot = slot;
	}

	/**
	 * 규격의 DocumentModelCheck.
	 *
	 * @param outcome OK (답했다), FAILED (답하지 않았거나 읽을 수 없는 답이다), NOT_CONFIGURED (그 모델의 이름을 정하지 않았다)
	 * @param reason 실패의 까닭의 코드. 그 밖에는 null
	 * @param status 모델 서버가 준 상태 코드. 답을 받지 못했으면 null
	 * @param dimensions 임베딩의 차원. 대화의 시험과 실패에는 null
	 */
	record Check(String model, String outcome, String reason, Integer status, Integer dimensions, String message) {

		static Check notConfigured() {
			return new Check(null, "NOT_CONFIGURED", null, null, null, "이 모델의 이름을 설치 설정에 적지 않았습니다.");
		}

		static Check failed(String model, ModelUnavailableException e) {
			return new Check(model, "FAILED", e.reason().name(), e.status() == 0 ? null : e.status(), null, e.getMessage());
		}
	}

	/** 규격의 DocumentModelTest. */
	record Result(Check chat, Check embedding) {
	}

	/** 접속 키가 암호화되지 않고 나가는 설정이면 연결 시험의 글에 알림을 덧붙인다 (D2 AD-635). 아니면 빈 글. */
	private static String notice(AssistModel model) {
		return model.sendsKeyInClear() ? " 알림: " + ModelSlot.CLEAR_KEY_NOTICE : "";
	}

	@PostMapping(TESTS_PATH)
	@Audited(action = "testDocumentModel")
	Result test() {
		// 모델 자리가 꺼져 있으면 409 다. 문서 통합과는 따로 켠다 (D2 AD-619).
		AssistModel model = this.slot.required();
		Check chat = Check.notConfigured();
		if (model.chatModel() != null) {
			try {
				model.chat("연결을 시험하는 물음입니다. 한 낱말로 답하세요.", PROBE);
				chat = new Check(model.chatModel(), "OK", null, 200, null, "대화의 모델이 답했습니다." + notice(model));
			}
			catch (ModelUnavailableException e) {
				chat = Check.failed(model.chatModel(), e);
			}
		}
		Check embedding = Check.notConfigured();
		if (model.embeddingModel() != null) {
			try {
				int dimensions = model.embed(List.of(PROBE)).get(0).length;
				embedding = new Check(model.embeddingModel(), "OK", null, 200, dimensions, "임베딩의 모델이 답했습니다." + notice(model));
			}
			catch (ModelUnavailableException e) {
				embedding = Check.failed(model.embeddingModel(), e);
			}
		}
		// 감사 기록에는 결과만 남긴다 (모델의 답의 글은 남기지 않는다).
		AuditTrail.detail("chat", chat.outcome());
		AuditTrail.detail("embedding", embedding.outcome());
		return new Result(chat, embedding);
	}
}
