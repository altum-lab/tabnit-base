package com.altumlab.tabnit.api;

import com.altumlab.tabnit.assist.AssistModel;
import java.net.URI;
import java.time.Duration;
import org.springframework.http.HttpStatus;

/**
 * 모델 자리 (AI 기능의 7-1: 앞의 6-8. D2 AD-596, AD-608, AD-619, 카드 M-14, N-02)가 켜져 있는가와, 켜져 있을 때의 모델.
 *
 * <p><b>문서 통합과 따로 켠다</b> (AD-619): 문서 통합을 켜지 않은 설치도 모델 자리를 쓴다.
 *
 * <p>설치 설정 {@code tabnit.model.enabled} 로 켠다. <b>기본은 꺼짐이다</b>: 꺼져 있으면 모델을 부르는 것을 만들지
 * 않고, 모델을 부르는 주소는 409 로 답한다. 제품의 어디에서도 밖으로 나가는 호출이 생기지 않는다.
 *
 * @param model 켜져 있을 때의 모델. 꺼져 있으면 null
 * @param allowSensitive 가릴 속성이 있는 Pack 의 문서의 글도 모델에 보내는가 (설치 설정으로 알고 연다. 기본은 보내지 않는다)
 */
record ModelSlot(boolean enabled, AssistModel model, boolean allowSensitive) {

	/** 모델의 주소가 http 인데 접속 키를 함께 적은 설치에 알리는 글 (D2 AD-635). */
	static final String CLEAR_KEY_NOTICE = "모델의 주소가 http 로 시작하는데 접속 키를 함께 적었습니다: 접속 키와 보내는 글이 암호화되지"
			+ " 않고 망으로 나갑니다. 모델 서버가 https 를 받으면 주소를 https 로 바꾸세요 (tabnit.model.base-url).";

	/** 꺼져 있는 것. */
	static ModelSlot off() {
		return new ModelSlot(false, null, false);
	}

	/**
	 * 설치 설정에서 읽는다. 틀린 설정이면 앱이 뜨지 않는다: 틀린 주소로 문서의 글을 보내지 않는다.
	 *
	 * @throws IllegalStateException 켰는데 주소가 없거나 틀렸거나, 모델의 이름이 하나도 없을 때
	 */
	static ModelSlot of(boolean enabled, String baseUrl, String chatModel, String embeddingModel,
			String apiKey, Duration timeout, boolean allowSensitive) {
		if (!enabled) {
			return off();
		}
		if (baseUrl == null || baseUrl.isBlank()) {
			throw new IllegalStateException("모델 자리를 켰는데 모델의 주소가 없습니다. 설치 설정 tabnit.model.base-url (환경 변수"
					+ " TABNIT_MODEL_BASE_URL)에 OpenAI 규격의 주소를 적으세요 (예: http://모델서버:8000/v1).");
		}
		if ((chatModel == null || chatModel.isBlank()) && (embeddingModel == null || embeddingModel.isBlank())) {
			throw new IllegalStateException("모델 자리를 켰는데 모델의 이름이 없습니다. 설치 설정 tabnit.model.chat-model 이나"
					+ " tabnit.model.embedding-model 에 모델의 이름을 적으세요.");
		}
		try {
			AssistModel model = new AssistModel(new AssistModel.Settings(URI.create(baseUrl.strip()), chatModel, embeddingModel, apiKey,
					timeout));
			if (model.sendsKeyInClear()) {
				// 거부하지 않고 알린다 (D2 AD-635. 닫힌 망의 모델 서버를 http 로 쓰는 설치가 있다). 주소와 키는 적지 않는다.
				org.slf4j.LoggerFactory.getLogger(ModelSlot.class).warn(CLEAR_KEY_NOTICE);
			}
			return new ModelSlot(true, model, allowSensitive);
		}
		catch (IllegalArgumentException e) {
			// 문구에 주소와 키를 싣지 않는다 (주소에 키를 잘못 적었을 수 있다).
			throw new IllegalStateException("모델 자리의 설정이 틀렸습니다 (tabnit.model.*): " + (e.getCause() == null
					? e.getMessage() : "모델의 주소를 읽지 못했습니다. http 나 https 로 시작하는 주소를 적으세요."), null);
		}
	}

	/**
	 * 켜져 있을 때의 모델.
	 *
	 * @throws ApiProblemException 꺼져 있을 때 (409 DOCUMENT_MODEL_DISABLED)
	 */
	AssistModel required() {
		if (!this.enabled) {
			throw new ApiProblemException(HttpStatus.CONFLICT, "DOCUMENT_MODEL_DISABLED", null,
					"이 서버는 AI 모델을 쓰도록 설정되어 있지 않습니다. 쓰려면 서버를 운영하는 사람이 설치 설정에서 모델 자리를 켜야 합니다.");
		}
		return this.model;
	}
}
