package com.altumlab.tabnit.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.altumlab.tabnit.rules.ActionStatus;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * B-23: 조치에 하는 일의 이름이 rules 의 상태와 빠짐없이 짝을 이룬다 (D2 AD-447).
 * 상태를 더하고 이름을 안 더하면 조치의 목록이 실행 중에 실패한다: 여기서 먼저 잡는다.
 */
class ActionDecisionKindTest {

	@Test
	void 갈_수_있는_상태마다_일의_이름이_하나씩_있고_차례는_전이의_표_그대로다() {
		List<ActionStatus> reached = new ArrayList<>();
		for (ActionStatus status : ActionStatus.values()) {
			// 어느 상태에서도 던지지 않는다.
			List<String> allowed = ActionDecisionKind.allowedFor(status);
			assertThat(allowed).as(status.name()).hasSameSizeAs(status.next()).doesNotHaveDuplicates();
			for (int i = 0; i < allowed.size(); i++) {
				assertThat(ActionDecisionKind.of(allowed.get(i)).to()).as(status.name()).isEqualTo(status.next().get(i));
			}
			reached.addAll(status.next());
		}
		// 일의 이름은 갈 수 있는 상태마다 정확히 하나다. 대기로 가는 일은 없다.
		assertThat(ActionDecisionKind.values()).extracting(ActionDecisionKind::to).doesNotHaveDuplicates()
			.containsExactlyInAnyOrderElementsOf(reached.stream().distinct().toList())
			.doesNotContain(ActionStatus.PENDING);
		assertThat(ActionDecisionKind.of("CANCEL")).isNull();
		assertThat(ActionDecisionKind.of("confirm")).isNull();
		assertThat(ActionDecisionKind.CHOICES)
			.isEqualTo("CONFIRM (확정), COMPLETE (완료), HOLD (보류), REJECT (반려), WITHDRAW (철회)");
	}
}
