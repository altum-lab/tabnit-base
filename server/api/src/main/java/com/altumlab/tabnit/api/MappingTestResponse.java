package com.altumlab.tabnit.api;

import com.altumlab.tabnit.link.ChangeKind;
import com.altumlab.tabnit.link.IngestNotice;
import com.altumlab.tabnit.link.IngestOutcome;
import com.altumlab.tabnit.link.IngestPreview;
import com.altumlab.tabnit.link.ItemChange;
import com.altumlab.tabnit.link.MappingOutcome;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * 파일을 올리지 않고 매핑에 돌려 본 답 (카드 C-17, D7, D2 AD-440). 규격은 docs/api/openapi.yaml 의 MappingTest 다.
 *
 * <p>지금 올리면 어떻게 되는가를 답한다. 저장소에는 아무것도 남지 않았다. 값은 link 가 준 것을 그대로 옮긴다:
 * 여기서 세는 것은 바뀐 항목의 종류마다의 수뿐이다.
 *
 * @param outcome `WOULD_ACCEPT` (받아들인다), `UNCHANGED` (바로 앞 판과 내용이 같아 판을 만들지 않는다),
 *        `REJECTED` (거부한다)
 * @param editionNo 받아들이면 될 판의 번호. 받아들이지 않으면 null
 * @param previousEditionId 견준 바로 앞 판. 앞 판이 없으면 null
 * @param itemCount 받아들일 항목(행)의 수
 * @param changeCounts 앞 판과 견줘 바뀐 항목의 수. 첫 판이면 모두 0 이다
 * @param notices 알림. 판을 올렸을 때의 알림과 같고 순서도 같다 (행 번호, 종류, 코드, 내용)
 * @param quarantinedRows 올리면 격리될 행과 그 점수. 행 번호 순이다
 * @param rejection 거부하는 까닭. 거부하지 않으면 null
 */
record MappingTestResponse(String outcome, String packId, String inputSourceId, LocalDate effectiveDate, Integer editionNo,
		String previousEditionId, int itemCount, ChangeCounts changeCounts,
		List<EditionSubmissionResponse.Notice> notices, List<QuarantinedRowSummary> quarantinedRows, Rejection rejection) {

	static final String WOULD_ACCEPT = "WOULD_ACCEPT";

	record ChangeCounts(int added, int changed, int removed) {
	}

	/**
	 * @param code 이유의 코드. 판을 올렸을 때의 `reasonCode` 와 같다
	 * @param detail 이유의 값. 없으면 null
	 * @param message 사람이 읽는 문구. 판을 올렸을 때의 문구와 같다
	 */
	record Rejection(String code, String detail, String message) {
	}

	static MappingTestResponse of(String packId, String inputSourceId, LocalDate effectiveDate, IngestPreview preview,
			String rejectionMessage, java.util.Optional<com.altumlab.tabnit.pack.PackDefinition> pack) {
		MappingOutcome mapping = preview.mapping();
		List<EditionSubmissionResponse.Notice> notices = new ArrayList<>();
		int added = 0;
		int changed = 0;
		int removed = 0;
		if (mapping != null) {
			for (IngestNotice notice : mapping.notices()) {
				notices.add(new EditionSubmissionResponse.Notice(notice.kind(), notice.rowNo(), notice.code(),
						notice.subject(), notice.detail(), EditionNotices.message(notice)));
			}
			for (ItemChange change : mapping.changes()) {
				if (change.kind() == ChangeKind.ADDED) {
					added++;
				}
				else if (change.kind() == ChangeKind.CHANGED) {
					changed++;
				}
				else {
					removed++;
				}
			}
		}
		String outcome = preview.outcome() == IngestOutcome.ACCEPTED ? WOULD_ACCEPT : preview.outcome().name();
		Rejection rejection = preview.outcome() == IngestOutcome.REJECTED
				? new Rejection(preview.reasonCode(), preview.reasonDetail(), rejectionMessage) : null;
		return new MappingTestResponse(outcome, packId, inputSourceId, effectiveDate, preview.editionNo(),
				preview.previousEditionId(), mapping == null ? 0 : mapping.items().size(),
				new ChangeCounts(added, changed, removed), notices,
				QuarantinedRowSummary.of(mapping == null ? List.of() : mapping.quarantined(), pack), rejection);
	}

}
