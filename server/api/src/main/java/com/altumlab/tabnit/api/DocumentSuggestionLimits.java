package com.altumlab.tabnit.api;

/**
 * 모델의 연결 제안 (문서 통합의 기능 6-11, D2 AD-611)에서 모델에 보내는 글의 한도. 설치 설정이다.
 *
 * @param chunkChars 모델에 한 번에 보내는 조각의 묶음의 글자 수의 한도 ({@code tabnit.documents.suggestions.chunk-chars})
 * @param maxChars 개정 하나의 글의 글자 수의 한도. 넘으면 청을 거부한다 ({@code tabnit.documents.suggestions.max-chars})
 */
record DocumentSuggestionLimits(int chunkChars, int maxChars) {

	DocumentSuggestionLimits {
		if (chunkChars < 1 || maxChars < chunkChars) {
			throw new IllegalStateException("모델에 보내는 글의 한도가 틀렸습니다 (tabnit.documents.suggestions.chunk-chars, max-chars): 한 묶음의"
					+ " 한도는 1 이상이고, 개정 하나의 한도는 한 묶음의 한도와 같거나 커야 합니다.");
		}
	}
}
