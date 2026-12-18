package com.altumlab.tabnit.api;

/**
 * 관계의 제안 (AI 기능의 7-5, 카드 N-06)에서 모델에 보내고 받는 것의 한도. 설치 설정이다 (D2 AD-631): 모델마다 한 번에 읽을
 * 수 있는 글이 달라, 설치한 곳에서 맞춘다.
 *
 * @param maxEntitiesPerEnd 관계의 한쪽 끝에 드는 개체의 수의 한도. 넘으면 청을 받지 않는다
 *        ({@code tabnit.relation-suggestions.max-entities-per-end})
 * @param chunkChars 모델에 한 번에 보내는 개체의 글의 글자 수의 한도 ({@code tabnit.relation-suggestions.chunk-chars})
 * @param maxChars 청 하나가 모델에 보내는 글의 글자 수의 한도. 넘으면 청을 받지 않는다
 *        ({@code tabnit.relation-suggestions.max-chars})
 * @param pastedMaxChars 붙여 넣은 글의 글자 수의 한도 ({@code tabnit.relation-suggestions.pasted-max-chars})
 * @param maxPairsPerReply 모델의 답 하나에 든 쌍의 수의 한도. 넘으면 읽을 수 없는 답이다
 *        ({@code tabnit.relation-suggestions.max-pairs-per-reply})
 */
record RelationSuggestionLimits(int maxEntitiesPerEnd, int chunkChars, int maxChars, int pastedMaxChars, int maxPairsPerReply) {

	// 설정에 적지 않았을 때의 값. ApiConfiguration 의 설정의 기본값이 이 수를 쓴다 (두 곳에 따로 적지 않는다).
	static final int DEFAULT_MAX_ENTITIES_PER_END = 500;

	static final int DEFAULT_CHUNK_CHARS = 12_000;

	static final int DEFAULT_MAX_CHARS = 400_000;

	static final int DEFAULT_PASTED_MAX_CHARS = 20_000;

	static final int DEFAULT_MAX_PAIRS_PER_REPLY = 200;

	RelationSuggestionLimits {
		if (maxEntitiesPerEnd < 1 || chunkChars < 1 || maxChars < chunkChars || pastedMaxChars < 1 || pastedMaxChars > maxChars
				|| maxPairsPerReply < 1) {
			throw new IllegalStateException("관계의 제안의 한도가 틀렸습니다 (tabnit.relation-suggestions.max-entities-per-end, chunk-chars,"
					+ " max-chars, pasted-max-chars, max-pairs-per-reply): 모두 1 이상이고, 청 하나의 한도 (max-chars)는 한 묶음의 한도"
					+ " (chunk-chars)와 붙여 넣은 글의 한도 (pasted-max-chars)와 같거나 커야 합니다.");
		}
	}
}
