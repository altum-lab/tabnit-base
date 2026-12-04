package com.altumlab.tabnit.api;

import com.altumlab.tabnit.link.QuarantinedRow;
import com.altumlab.tabnit.pack.AttributeDefinition;
import com.altumlab.tabnit.pack.PackDefinition;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * 판을 올리거나 돌려 볼 때 격리된 (격리될) 행 하나 (규격의 QuarantinedRowSummary, D7 5절 "품질 게이트와 격리").
 *
 * <p>순서는 link 가 준 그대로다 (행 번호 순). 점수와 기준은 link 가 준 값이다: 여기서 계산하지 않는다.
 */
record QuarantinedRowSummary(int rowNo, String itemKey, BigDecimal score, BigDecimal threshold,
		List<FailedAttribute> failedAttributes, String status, Long ruleId) {

	/** 규격의 FailedAttribute. 이름표는 Pack 의 정의에서 읽는다. 그 속성이 없어졌으면 이름을 그대로 보인다. */
	record FailedAttribute(String name, String label) {
	}

	static List<QuarantinedRowSummary> of(List<QuarantinedRow> rows, Optional<PackDefinition> pack) {
		Map<String, String> labels = labels(pack);
		return rows.stream()
			.map(row -> new QuarantinedRowSummary(row.rowNo(), row.itemKey(), row.score(), row.threshold(),
					// 남긴 판정으로 자동으로 처리한 행은 그 상태와 그 판정의 번호가 온다 (카드 C-29).
					failed(row.failedAttributes(), labels), row.status().name(), row.ruleId()))
			.toList();
	}

	/** 속성의 이름에서 이름표. 찾는 데만 쓴다. */
	static Map<String, String> labels(Optional<PackDefinition> pack) {
		Map<String, String> labels = new TreeMap<>();
		pack.ifPresent(definition -> {
			for (AttributeDefinition attribute : definition.attributes()) {
				labels.put(attribute.name(), attribute.label());
			}
		});
		return labels;
	}

	static List<FailedAttribute> failed(List<String> names, Map<String, String> labels) {
		return names.stream().map(name -> new FailedAttribute(name, labels.getOrDefault(name, name))).toList();
	}
}
