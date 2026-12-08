package com.altumlab.tabnit.api;

import com.altumlab.tabnit.core.AttributeValue;
import com.altumlab.tabnit.core.AttributeValueQuery;
import com.altumlab.tabnit.core.EntityQuery;
import com.altumlab.tabnit.core.EntityRef;
import com.altumlab.tabnit.pack.PackDefinition;
import com.altumlab.tabnit.pack.PackDefinitions;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 개체를 응답의 모양으로 옮긴다 (docs/api/openapi.yaml 의 EntityRef, D7 2절 "개체", D2 AD-349).
 *
 * <p>받고, 넘기고, 돌려준다. 유형과 키는 core 가, 유형의 이름표와 표시 이름으로 쓸 속성은 pack 이, 그 속성의 값은
 * core 가 안다. 여기서는 그것을 읽어 모을 뿐이다. 표시 이름은 넘겨받은 기준 날짜에 유효한 값이다: 없으면 null 이고
 * 앞의 값을 끌어다 쓰지 않는다 (D2 AD-55).
 */
class EntityViews {

	/** 규격의 EntityRef. */
	record Item(String entityId, String entityType, String entityTypeLabel, String entityKey, String displayName) {
	}

	private final EntityQuery entities;

	private final AttributeValueQuery values;

	private final PackDefinitions packs;

	/**
	 * 이 요청에 그 Pack 의 원본의 글을 통째로 가리는가 (D2 AD-577, {@link Masking#hidesText}). Pack 의 식별자만 아는 곳이 쓴다.
	 * 없는 Pack 이거나 쓸 수 없는 글자가 든 식별자면 가리지 않는다 (가릴 속성이 없다).
	 */
	boolean hidesText(String packId) {
		if (packId == null || packId.isEmpty() || packId.indexOf('\u0000') >= 0) {
			return false;
		}
		return Masking.hidesText(this.packs.find(packId));
	}

	EntityViews(EntityQuery entities, AttributeValueQuery values, PackDefinitions packs) {
		this.entities = entities;
		this.values = values;
		this.packs = packs;
	}

	/**
	 * 개체 여럿을 한 번에 읽어 옮긴다. 찾는 데 쓰는 모음을 돌려준다: 차례는 부르는 쪽이 정한다.
	 *
	 * @param entityIds 개체의 식별자. 겹쳐도 된다
	 * @param asOf 표시 이름을 읽을 기준 날짜
	 * @return 식별자로 찾는 개체. 저장소에 없는 개체는 들어 있지 않다
	 */
	Map<String, Item> items(Collection<String> entityIds, LocalDate asOf) {
		TreeSet<String> ids = new TreeSet<>(entityIds);
		List<EntityRef> found = this.entities.findAll(ids);
		// Pack 의 정의는 Pack 마다 한 번만 읽는다. 적재되지 않은 Pack 의 개체도 있을 수 있다 (정의 없이 넣은 자료).
		Map<String, Optional<PackDefinition>> definitions = new TreeMap<>();
		// 기준 날짜에 유효한 값을 한 번에 읽어 (개체, 속성)으로 찾는다.
		Map<String, Map<String, String>> valuesByEntity = new TreeMap<>();
		for (AttributeValue value : this.values.valuesAsOf(found.stream().map(EntityRef::id).toList(), asOf)) {
			valuesByEntity.computeIfAbsent(value.entityId(), key -> new TreeMap<>()).put(value.attributeName(), value.value());
		}
		Map<String, Item> items = new TreeMap<>();
		for (EntityRef entity : found) {
			Optional<PackDefinition> pack = definitions.computeIfAbsent(entity.packId(), this.packs::find);
			// 이름표를 알 수 없으면 유형의 이름을 그대로 준다.
			String label = pack.flatMap(definition -> definition.entityTypeLabelOf(entity.entityType()))
				.orElse(entity.entityType());
			// 표시 이름의 속성은 가릴 속성으로 적을 수 없다 (적재할 때 거부한다). 그 금지가 뚫려도 값이 나가지 않게 한 번 더
			// 묻는다 (카드 T-13).
			java.util.SortedSet<String> hidden = Masking.hidden(pack);
			String displayName = pack.flatMap(definition -> definition.displayNameAttributeOf(entity.entityType()))
				.filter(attribute -> !hidden.contains(attribute))
				.map(attribute -> valuesByEntity.getOrDefault(entity.id(), Map.of()).get(attribute))
				.orElse(null);
			items.put(entity.id(), new Item(entity.id(), entity.entityType(), label, entity.entityKey(), displayName));
		}
		return items;
	}

	/**
	 * 지도의 노드를 묶는 값 (카드 D-41, D2 AD-565).
	 *
	 * @param levels 묶는 단계의 수. 그 개체들의 Pack 이 적은 가장 큰 단계. 적지 않았으면 0
	 * @param byEntity 개체의 식별자로 찾는 값. 길이가 levels 인 목록이고 단계의 차례다. 값이 없는 자리는 null 이다
	 */
	record MapGroups(int levels, Map<String, List<String>> byEntity) {

		List<String> of(String entityId) {
			List<String> found = this.byEntity.get(entityId);
			return found != null ? found : java.util.Collections.unmodifiableList(java.util.Arrays.asList(new String[this.levels]));
		}
	}

	/**
	 * 개체마다, Pack 이 지도를 묶는 단계로 적은 속성의 기준 날짜의 값을 읽는다. 무엇으로 묶는지는 Pack 이 정한다: 여기서는
	 * 그 속성의 값을 읽어 단계의 차례로 놓을 뿐이다. 값은 저장된 값 그대로다.
	 *
	 * @param asOf 값을 읽을 기준 날짜
	 */
	MapGroups mapGroups(Collection<String> entityIds, LocalDate asOf) {
		List<EntityRef> found = this.entities.findAll(new TreeSet<>(entityIds));
		Map<String, Optional<PackDefinition>> definitions = new TreeMap<>();
		int levels = 0;
		for (EntityRef entity : found) {
			levels = Math.max(levels, definitions.computeIfAbsent(entity.packId(), this.packs::find)
				.map(PackDefinition::mapGroupLevels).orElse(0));
		}
		if (levels == 0) {
			return new MapGroups(0, Map.of());
		}
		Map<String, Map<String, String>> valuesByEntity = new TreeMap<>();
		for (AttributeValue value : this.values.valuesAsOf(found.stream().map(EntityRef::id).toList(), asOf)) {
			valuesByEntity.computeIfAbsent(value.entityId(), key -> new TreeMap<>()).put(value.attributeName(), value.value());
		}
		Map<String, List<String>> groups = new TreeMap<>();
		for (EntityRef entity : found) {
			String[] own = new String[levels];
			List<String> attributes = definitions.get(entity.packId())
				.map(definition -> definition.mapGroupAttributesOf(entity.entityType())).orElse(List.of());
			for (int level = 0; level < attributes.size() && level < levels; level++) {
				// 지도를 묶는 속성도 가릴 속성으로 적을 수 없다. 뚫려도 묶음의 이름으로 값이 나가지 않게 한 번 더 묻는다.
				if (attributes.get(level) != null && !Masking.hidden(definitions.get(entity.packId())).contains(attributes.get(level))) {
					own[level] = valuesByEntity.getOrDefault(entity.id(), Map.of()).get(attributes.get(level));
				}
			}
			groups.put(entity.id(), java.util.Collections.unmodifiableList(java.util.Arrays.asList(own)));
		}
		return new MapGroups(levels, groups);
	}

	/** 입력 자료의 이름표를 찾는 것. 답 하나를 만드는 동안 쓴다 (D2 AD-384). */
	InputSourceLabels inputSourceLabels() {
		return new InputSourceLabels(this.packs);
	}

	/** 찾은 것에서 하나를 꺼낸다. 없으면 저장소가 어긋난 것이다: 근거 없이 지어내지 않는다. */
	static Item require(Map<String, Item> items, String entityId, String what) {
		Item item = items.get(entityId);
		if (item == null) {
			throw new IllegalStateException(what + " " + entityId + " 가 저장소에 없습니다. 저장소의 상태를 확인하세요.");
		}
		return item;
	}
}
