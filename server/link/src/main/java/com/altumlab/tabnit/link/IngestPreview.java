package com.altumlab.tabnit.link;

/**
 * 파일을 넣지 않고 돌려 본 결과 (카드 C-17, D2 AD-440). 지금 넣으면 어떻게 되는가를 답한다. 저장소에는 아무것도 남지 않았다.
 *
 * @param outcome 받아들일 것인가, 바로 앞 판과 내용이 같은가, 거부할 것인가. 실제로 넣었을 때의 결과와 같다
 * @param editionNo 받아들이면 될 판의 번호. 받아들이지 않으면 null
 * @param previousEditionId 견준 바로 앞 판. 앞 판이 없으면 null
 * @param reasonCode 거부하는 이유의 코드. 거부하지 않으면 null. 실제로 넣었을 때의 코드와 같다
 * @param reasonDetail 거부하는 이유의 값. 없으면 null
 * @param mapping 매핑 실행의 결과 (받아들일 항목, 알림, 앞 판과 견줘 바뀐 항목). 받아들일 때만 있다.
 *        실제로 넣었을 때의 것과 같다
 */
public record IngestPreview(IngestOutcome outcome, Integer editionNo, String previousEditionId, String reasonCode,
        String reasonDetail, MappingOutcome mapping) {
}
