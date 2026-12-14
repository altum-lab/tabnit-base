package com.altumlab.tabnit.api;

import com.altumlab.tabnit.assist.AssistModel;
import java.time.Duration;
import org.springframework.http.HttpStatus;

/**
 * AI 도우미 (기능 7-2 ~ 7-4, D2 AD-618, AD-622, AD-623, 카드 N-03)가 켜져 있는가와 그 한도.
 *
 * <p>설치 설정 {@code tabnit.assistant.enabled} 로 켠다. <b>기본은 꺼짐이다</b>: 꺼져 있으면 그 주소는 404 이고 화면에 단추가
 * 없다. 모델 자리 ({@code tabnit.model.enabled})의 대화의 모델을 쓴다: 모델 자리만 켜고 AI 도우미는 끌 수 있다.
 *
 * @param model 켜져 있을 때의 모델. 꺼져 있으면 null
 * @param maxReads 물음 하나에 자료를 읽는 횟수의 한도
 * @param timeout 물음 하나에 쓰는 시간의 한도
 * @param allowSensitive 가릴 속성의 값도 모델에 보내는가 (모델 자리의 설정을 따른다. 기본은 보내지 않는다)
 */
record AssistantSlot(boolean enabled, AssistModel model, int maxReads, Duration timeout, boolean allowSensitive) {

	/** 꺼져 있는 것. */
	static AssistantSlot off() {
		return new AssistantSlot(false, null, 0, Duration.ZERO, false);
	}

	/**
	 * 설치 설정에서 읽는다. 틀린 설정이면 앱이 뜨지 않는다.
	 *
	 * @throws IllegalStateException 켰는데 모델 자리가 꺼져 있거나 대화의 모델의 이름이 없거나, 한도가 틀렸을 때
	 */
	static AssistantSlot of(boolean enabled, ModelSlot model, int maxReads, Duration timeout) {
		if (!enabled) {
			return off();
		}
		if (!model.enabled()) {
			throw new IllegalStateException("AI 도우미를 켰는데 (tabnit.assistant.enabled) 모델 자리가 꺼져 있습니다. 모델 자리를 켜거나"
					+ " (tabnit.model.enabled 와 모델의 주소) AI 도우미를 끄세요.");
		}
		if (model.model().chatModel() == null) {
			throw new IllegalStateException("AI 도우미를 켰는데 대화의 모델의 이름이 없습니다. 설치 설정 tabnit.model.chat-model 에 도구 호출을"
					+ " 지원하는 모델의 이름을 적으세요.");
		}
		if (maxReads < 1 || maxReads > 64 || timeout == null || timeout.isZero() || timeout.isNegative()
				|| timeout.compareTo(Duration.ofMinutes(30)) > 0) {
			throw new IllegalStateException("AI 도우미의 한도가 틀렸습니다 (tabnit.assistant.max-reads, tabnit.assistant.timeout): 읽는 횟수는"
					+ " 1 ~ 64, 시간은 30분 이하의 양수로 적으세요.");
		}
		return new AssistantSlot(true, model.model(), maxReads, timeout, model.allowSensitive());
	}

	/**
	 * 켜져 있을 때만 지나간다.
	 *
	 * @throws ApiProblemException 꺼져 있을 때 (404 ASSISTANT_DISABLED)
	 */
	void required() {
		if (!this.enabled) {
			throw new ApiProblemException(HttpStatus.NOT_FOUND, "ASSISTANT_DISABLED", null,
					"이 서버는 AI 도우미를 켜지 않았습니다. 쓰려면 서버를 운영하는 사람이 설치 설정에서 모델 자리와 AI 도우미를 켜야 합니다.");
		}
	}
}
