package com.altumlab.tabnit.api;

import com.altumlab.tabnit.rules.ActionGroup;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * 조치의 묶음 목록의 응답 (docs/api/openapi.yaml 의 ActionGroupList, D7 7절 "묶어 보기").
 *
 * <p>묶음의 순서와 수는 rules 가 준 그대로다. 여기서 바꾸거나 다시 세지 않는다.
 */
record ActionGroupListResponse(String packId, String status, String changeEventId, String assignee, boolean unassigned,
		int total, int offset, int limit, List<Group> groups) {

	/** 그 상태의 조치의 수. */
	record Count(String status, int count) {
	}

	record Group(String changeEventId, String ruleNo, String ruleLabel, String actionText, int priority, int total,
			List<Count> counts, LocalDate earliestDueDate, LocalDate latestDueDate) {
	}

	static ActionGroupListResponse of(String packId, String status, String changeEventId, String assignee, boolean unassigned,
			int total, PageRequest page, List<ActionGroup> groups) {
		List<Group> items = new ArrayList<>();
		for (ActionGroup group : groups) {
			List<Count> counts = new ArrayList<>();
			// 상태의 차례대로다 (rules 가 그렇게 준다). 0 인 상태는 없다.
			group.countsByStatus().forEach((state, count) -> counts.add(new Count(state.name(), count)));
			items.add(new Group(group.changeEventId(), group.ruleNo(), group.ruleLabel(), group.actionText(), group.priority(),
					group.total(), List.copyOf(counts), group.earliestDueDate(), group.latestDueDate()));
		}
		return new ActionGroupListResponse(packId, status, changeEventId, assignee, unassigned, total, page.offset(),
				page.limit(), List.copyOf(items));
	}
}
