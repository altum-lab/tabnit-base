package com.altumlab.tabnit.api;

import com.altumlab.tabnit.document.Documents;

/**
 * 문서 통합 (30 기능 밖의 여섯째 묶음)이 켜져 있는가와, 켜져 있을 때의 문서의 저장소 (D2 AD-592, 카드 M-03).
 *
 * <p>설치 설정 {@code tabnit.documents.enabled} 로 켠다. 기본은 꺼짐이다: 꺼져 있으면 문서의 주소는 모두 404 로 답하고
 * 원문을 둘 폴더도 만들지 않는다.
 *
 * @param documents 켜져 있을 때의 문서의 저장소. 꺼져 있으면 null
 */
record DocumentIntegration(boolean enabled, Documents documents, com.altumlab.tabnit.document.VolumeOriginalStore originals) {

	/** 꺼져 있는 것. */
	static DocumentIntegration off() {
		return new DocumentIntegration(false, null, null);
	}

	/**
	 * 켜져 있을 때의 문서의 저장소.
	 *
	 * @throws ApiProblemException 꺼져 있을 때 (404 DOCUMENTS_DISABLED)
	 */
	Documents required() {
		if (!this.enabled) {
			throw new ApiProblemException(org.springframework.http.HttpStatus.NOT_FOUND, "DOCUMENTS_DISABLED", null,
					"이 서버는 문서 통합을 쓰도록 설정되어 있지 않습니다. 쓰려면 서버를 운영하는 사람이 설치 설정에서 켜야 합니다.");
		}
		return this.documents;
	}
}
