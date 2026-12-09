package com.altumlab.tabnit.api;

import com.altumlab.tabnit.core.AttributeValue;
import com.altumlab.tabnit.core.AttributeValueQuery;
import com.altumlab.tabnit.core.Relation;
import com.altumlab.tabnit.core.RelationQuery;
import com.altumlab.tabnit.core.ValidityPeriod;
import com.altumlab.tabnit.document.Document;
import com.altumlab.tabnit.document.DocumentBinding;
import com.altumlab.tabnit.document.DocumentRevision;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.TreeSet;

/**
 * 문서가 낡았는가 (기능 6-6. D3 8-1절 "낡은 문서", 카드 M-07).
 *
 * <p>문서가 낡았다는 것은 조회 시점에 유효한 그 문서의 개정이 가리키는 개체 가운데 하나라도, 그 개체의 속성 값이나 관계가
 * 그 개정의 유효 시작일 <b>뒤</b>에 (조회 시점까지) 바뀌었다는 뜻이다. 계산은 여기서 한다: 연결은 문서 모듈에서, 개체의 값과
 * 관계는 core 의 날짜를 받는 조회로 읽는다. 문서 모듈은 엔진을 모른다.
 */
final class DocumentStaleness {

	private final AttributeValueQuery values;

	private final RelationQuery relations;

	DocumentStaleness(AttributeValueQuery values, RelationQuery relations) {
		this.values = values;
		this.relations = relations;
	}

	/**
	 * 낡았다는 근거 하나: 어느 개체의 무엇이 어느 날에 바뀌었는가.
	 *
	 * @param changedOn 바뀐 날: 그 값이나 관계의 유효기간의 시작일이나 종료일
	 * @param kind ATTRIBUTE (속성 값)나 RELATION (관계)
	 * @param name 속성이나 관계 유형의 이름
	 * @param change STARTED (그 날부터 유효하다)나 ENDED (그 날로 끝났다)
	 */
	record Reason(LocalDate changedOn, String entityId, String kind, String name, String change) {
	}

	/** 근거의 차례: 바뀐 날, 개체의 식별자, 속성이나 관계 유형의 이름. 같으면 종류와 바뀐 것으로 가린다. */
	private static final Comparator<Reason> ORDER = Comparator.comparing(Reason::changedOn).thenComparing(Reason::entityId)
		.thenComparing(Reason::name).thenComparing(Reason::kind).thenComparing(Reason::change);

	/**
	 * 한 요청 안에서 읽은 것: 개체와 날마다 그 날부터 유효한 값과 관계. 문서 여럿이 같은 개체를 가리킬 때 다시 읽지 않는다.
	 * 요청마다 새로 만든다 (요청 사이에 두지 않는다: 자료가 바뀐다).
	 */
	static final class Read {

		private final java.util.Map<String, List<AttributeValue>> values = new java.util.HashMap<>();

		private final java.util.Map<String, List<Relation>> relations = new java.util.HashMap<>();
	}

	/**
	 * @param effective 조회 시점에 유효한 개정. 없으면 null (낡을 것이 없다)
	 * @param linked 그 날 유효한 연결이 가리키는 개체들
	 * @param bindings 그 Pack 의 문서 통합의 선언. 문서가 개체를 가리키는 관계는 세지 않는다 (그것이 바뀐 것은 문서가 바뀐 것이다)
	 * @param read 이 요청에서 읽은 것
	 * @return 근거. 없으면 낡지 않았다. 겹치는 것은 하나로 한다
	 */
	List<Reason> reasons(Document document, DocumentRevision effective, List<String> linked, List<DocumentBinding> bindings, LocalDate asOf,
			Read read) {
		if (effective == null || linked.isEmpty() || !asOf.isAfter(effective.validFrom())) {
			return List.of();
		}
		LocalDate from = effective.validFrom();
		TreeSet<Reason> found = new TreeSet<>(ORDER);
		// 개정의 유효 시작일부터 하루라도 유효한 것을 읽어, 시작일이나 종료일이 그 날 뒤이고 조회 시점과 같거나 앞인 것을 고른다.
		// 아직 읽지 않은 개체의 값은 한 번에 읽는다.
		List<String> unread = linked.stream().filter(entityId -> !read.values.containsKey(entityId + "\n" + from)).toList();
		if (!unread.isEmpty()) {
			for (String entityId : unread) {
				read.values.put(entityId + "\n" + from, new ArrayList<>());
			}
			for (AttributeValue value : this.values.valuesInEffectFrom(unread, from)) {
				read.values.get(value.entityId() + "\n" + from).add(value);
			}
		}
		for (String entityId : linked) {
			for (AttributeValue value : read.values.get(entityId + "\n" + from)) {
				add(found, value.period(), from, asOf, value.entityId(), "ATTRIBUTE", value.attributeName());
			}
			for (Relation relation : read.relations.computeIfAbsent(entityId + "\n" + from,
					ignored -> this.relations.relationsInEffectFrom(entityId, from))) {
				if (!fromDocuments(relation, document.packId(), bindings)) {
					add(found, relation.period(), from, asOf, entityId, "RELATION", relation.relationType());
				}
			}
		}
		return List.copyOf(found);
	}

	private static void add(TreeSet<Reason> found, ValidityPeriod period, LocalDate from, LocalDate asOf, String entityId, String kind,
			String name) {
		// 개정의 유효 시작일의 것은 그 개정이 본 것으로 친다 (낡은 것이 아니다).
		if (period.from().isAfter(from) && !period.from().isAfter(asOf)) {
			found.add(new Reason(period.from(), entityId, kind, name, "STARTED"));
		}
		if (period.to() != null && period.to().isAfter(from) && !period.to().isAfter(asOf)) {
			found.add(new Reason(period.to(), entityId, kind, name, "ENDED"));
		}
	}

	/** 문서 통합이 넣은 관계인가: 선언한 문서 유형의 개체에서 나가는, 선언한 관계 유형의 관계. */
	private static boolean fromDocuments(Relation relation, String packId, List<DocumentBinding> bindings) {
		for (DocumentBinding binding : bindings) {
			if (relation.sourceEntityId().startsWith(packId + "|" + binding.documentType() + "|")
					&& binding.targets().stream().anyMatch(target -> target.relationType().equals(relation.relationType()))) {
				return true;
			}
		}
		return false;
	}

	/** 근거를 답에 싣는 수의 한도. 넘으면 앞의 것만 싣고 전체 수를 함께 준다. */
	static final int MAX_REASONS = 200;

	static List<Reason> head(List<Reason> reasons) {
		return reasons.size() <= MAX_REASONS ? reasons : new ArrayList<>(reasons.subList(0, MAX_REASONS));
	}
}
