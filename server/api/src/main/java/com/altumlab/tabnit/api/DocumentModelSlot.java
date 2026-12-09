package com.altumlab.tabnit.api;

import com.altumlab.tabnit.document.DocumentModel;
import java.net.URI;
import java.time.Duration;
import org.springframework.http.HttpStatus;

/**
 * 모델 자리 (문서 통합의 기능 6-8, D2 AD-596, AD-608, 카드 M-14)가 켜져 있는가와, 켜져 있을 때의 모델.
 *
 * <p>설치 설정 {@code tabnit.documents.model.enabled} 로 켠다. <b>기본은 꺼짐이다</b>: 꺼져 있으면 모델을 부르는 것을 만들지
 * 않고, 모델을 부르는 주소는 409 로 답한다. 제품의 어디에서도 밖으로 나가는 호출이 생기지 않는다.
 *
 * @param model 켜져 있을 때의 모델. 꺼져 있으면 null
 * @param allowSensitive 가릴 속성이 있는 Pack 의 문서의 글도 모델에 보내는가 (설치 설정으로 알고 연다. 기본은 보내지 않는다)
 */
record DocumentModelSlot(boolean enabled, DocumentModel model, boolean allowSensitive) {

	/** 꺼져 있는 것. */
	static DocumentModelSlot off() {
		return new DocumentModelSlot(false, null, false);
	}

	/**
	 * 설치 설정에서 읽는다. 틀린 설정이면 앱이 뜨지 않는다: 틀린 주소로 문서의 글을 보내지 않는다.
	 *
	 * @throws IllegalStateException 켰는데 문서 통합이 꺼져 있거나, 주소가 없거나 틀렸거나, 모델의 이름이 하나도 없을 때
	 */
	static DocumentModelSlot of(boolean enabled, boolean documentsEnabled, String baseUrl, String chatModel, String embeddingModel,
			String apiKey, Duration timeout, boolean allowSensitive) {
		if (!enabled) {
			return off();
		}
		if (!documentsEnabled) {
			throw new IllegalStateException("모델 자리를 켰는데 (tabnit.documents.model.enabled) 문서 통합이 꺼져 있습니다. 문서 통합을"
					+ " 켜거나 (tabnit.documents.enabled) 모델 자리를 끄세요.");
		}
		if (baseUrl == null || baseUrl.isBlank()) {
			throw new IllegalStateException("모델 자리를 켰는데 모델의 주소가 없습니다. 설치 설정 tabnit.documents.model.base-url (환경 변수"
					+ " TABNIT_DOCUMENTS_MODEL_BASE_URL)에 OpenAI 규격의 주소를 적으세요 (예: http://모델서버:8000/v1).");
		}
		if ((chatModel == null || chatModel.isBlank()) && (embeddingModel == null || embeddingModel.isBlank())) {
			throw new IllegalStateException("모델 자리를 켰는데 모델의 이름이 없습니다. 설치 설정 tabnit.documents.model.chat-model 이나"
					+ " tabnit.documents.model.embedding-model 에 모델의 이름을 적으세요.");
		}
		try {
			return new DocumentModelSlot(true, new DocumentModel(new DocumentModel.Settings(URI.create(baseUrl.strip()), chatModel,
					embeddingModel, apiKey, timeout)), allowSensitive);
		}
		catch (IllegalArgumentException e) {
			// 문구에 주소와 키를 싣지 않는다 (주소에 키를 잘못 적었을 수 있다).
			throw new IllegalStateException("모델 자리의 설정이 틀렸습니다 (tabnit.documents.model.*): " + (e.getCause() == null
					? e.getMessage() : "모델의 주소를 읽지 못했습니다. http 나 https 로 시작하는 주소를 적으세요."), null);
		}
	}

	/**
	 * 켜져 있을 때의 모델.
	 *
	 * @throws ApiProblemException 꺼져 있을 때 (409 DOCUMENT_MODEL_DISABLED)
	 */
	DocumentModel required() {
		if (!this.enabled) {
			throw new ApiProblemException(HttpStatus.CONFLICT, "DOCUMENT_MODEL_DISABLED", null,
					"이 서버는 AI 모델을 쓰도록 설정되어 있지 않습니다. 쓰려면 서버를 운영하는 사람이 설치 설정에서 모델 자리를 켜야 합니다.");
		}
		return this.model;
	}
}
