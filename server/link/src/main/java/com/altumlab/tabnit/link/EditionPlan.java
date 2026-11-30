package com.altumlab.tabnit.link;

import com.altumlab.tabnit.core.EntityRef;
import com.altumlab.tabnit.core.NewAttributeValue;
import com.altumlab.tabnit.core.NewRelation;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 판 하나를 넣는 계획: 끝낼 것, 넣을 것, 남길 기록. 저장소에 닿기 전에 모두 정해진다 (D5 5절).
 * 모든 모음은 식별자나 키의 글자 코드 순이다.
 */
final class EditionPlan {

    /**
     * 항목이 만든 것 하나의 기록 (D5 5절 edition_item_output).
     *
     * @param subject 무엇에 대한 것인가. 개체, (개체, 속성), (출발, 도착, 관계 유형)을 이은 글자
     * @param factHash 행이 적은 것 한 줄의 해시. 다음 판의 행이 같은 것을 적으면 이 기록의 것을 잇는다
     * @param validFrom 저장된 시작일. 개체에는 없다
     * @param validTo 만들 때의 종료일. 없으면 열려 있다
     * @param value 속성 값이면 그 값. 저장한 글자 그대로다. 개체와 관계에는 없다. 값을 남기기 전에 들어간 판의 속성 값도
     *        없다: 그때는 모르는 것이다 (D2 AD-367)
     */
    record OutputDetail(ItemOutput.Kind kind, String objectId, String subject, String factHash, LocalDate validFrom,
            LocalDate validTo, String value) {
    }

    /**
     * 앞 판의 항목 하나.
     *
     * @param rowNo 그 항목의 행 번호. 변경 묶음에 담기지 않아 이어 두는 항목은 이 번호를 그대로 옮겨 적는다
     */
    record PreviousItem(String itemKey, String contentHash, String primaryEntityId, List<OutputDetail> outputs,
            int rowNo) {

        PreviousItem {
            outputs = List.copyOf(outputs);
        }
    }

    /** 새 판의 항목 하나와 그 기록. */
    record PlannedItem(IngestedItem item, List<OutputDetail> outputs) {

        PlannedItem {
            outputs = List.copyOf(outputs);
        }
    }

    final LocalDate effectiveDate;

    final List<PlannedItem> items = new ArrayList<>();

    /** 새 판의 적용일로 끝낼 관계와 속성 값의 식별자. */
    final TreeSet<String> relationsToEnd = new TreeSet<>(LinkOrder.STRINGS);

    final TreeSet<String> attributeValuesToEnd = new TreeSet<>(LinkOrder.STRINGS);

    final TreeMap<String, EntityRef> entities = new TreeMap<>(LinkOrder.STRINGS);

    final TreeMap<String, NewAttributeValue> attributeValues = new TreeMap<>(LinkOrder.STRINGS);

    final TreeMap<String, NewRelation> relations = new TreeMap<>(LinkOrder.STRINGS);

    MappingOutcome outcome;

    /** 이 파일에 담긴 항목의 키 (키를 읽은 행의 것. 건너뛴 행과 지우는 행의 것도 든다). 변경 묶음이 닫을 격리를 가린다. */
    final TreeSet<String> itemKeysInFile = new TreeSet<>(LinkOrder.STRINGS);

    /**
     * 이 파일에서 받아들일 행으로 읽힌 항목의 키: 건너뛰지도 격리하지도 지우지도 않은 행의 것이다. 판이 되지 않는 변경
     * 묶음이 닫을 격리를 가린다 (그 행은 다시 판단되어 지금의 자료와 같았다).
     */
    final TreeSet<String> acceptedItemKeys = new TreeSet<>(LinkOrder.STRINGS);

    /** 격리한 행의 칸: 행 번호에서 적어 둘 글 ({@link ReleasedRows}). 승인하면 이것을 넣는다. */
    final TreeMap<Integer, String> quarantinedCells = new TreeMap<>();

    EditionPlan(LocalDate effectiveDate) {
        this.effectiveDate = effectiveDate;
    }
}
