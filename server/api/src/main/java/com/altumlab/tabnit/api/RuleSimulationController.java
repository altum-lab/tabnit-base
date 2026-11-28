package com.altumlab.tabnit.api;

import com.altumlab.tabnit.rules.Action;
import com.altumlab.tabnit.rules.ActionRecords;
import com.altumlab.tabnit.rules.RuleFailure;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 변동 하나에 지금의 규칙을 저장하지 않고 돌려 본다 (카드 B-21, D7 6절, D2 AD-441). 규격은 docs/api/openapi.yaml 의
 * simulateRules 다.
 *
 * <p>영향 범위의 계산과 규칙의 평가는 처리할 때와 같은 코드가 한다 ({@link EditionProcessing#simulate}). 여기서는 그 답을
 * 응답의 모양으로 옮기고, 저장된 조치와 견준다: 같은 식별자의 조치가 저장되어 있는가, 내용이 같은가.
 */
@RestController
class RuleSimulationController {

	static final String PATH = "/api/v1/rule-simulation";

	private final EditionProcessing processing;

	private final ActionRecords actions;

	private final ActionViews actionViews;

	RuleSimulationController(EditionProcessing processing, ActionRecords actions, ActionViews actionViews) {
		this.processing = processing;
		this.actions = actions;
		this.actionViews = actionViews;
	}

	/**
	 * 규격의 RuleSimulation.
	 *
	 * @param changeStatus 그 변동 이벤트의 지금의 상태. 돌려 본다고 바뀌지 않는다
	 * @param outcome `WOULD_CREATE` (조치를 만든다. 0 개일 수 있다), `WOULD_FAIL` (처리한다면 실패한다)
	 * @param failedStage 실패한다면 어느 단계인가 (`IMPACT`, `RULES`). 아니면 null
	 * @param failureCode 그 이유의 코드. 처리할 때 변동 이벤트에 남는 것과 같다. 아니면 null
	 * @param impact 지금 계산한 영향 범위. 계산하지 못했으면 null
	 * @param actionCount 만들어질 조치의 수
	 * @param actions 만들어질 조치. 처리할 때와 같은 차례다 (우선순위, 규칙 번호, 대상의 식별자)
	 * @param failures 평가에 실패한 규칙. 규칙 번호 순
	 */
	record Response(String changeEventId, String packId, String editionId, LocalDate effectiveDate, String changeStatus,
			String outcome, String failedStage, String failureCode, Impact impact, int actionCount, List<Candidate> actions,
			List<EditionSubmissionResponse.Failure> failures, Stored stored) {
	}

	/** 지금 계산한 영향 범위의 수. 저장하지 않았다. */
	record Impact(int targetCount, boolean truncated, int maxDepth) {
	}

	/**
	 * 만들어질 조치 하나.
	 *
	 * @param action 조치. 상태는 대기이고 만든 때는 돌려 본 때다: 저장된 것이 아니다
	 * @param storedState 저장된 조치와 견준 것. `NEW` (같은 식별자의 조치가 저장되어 있지 않다), `SAME` (저장되어 있고
	 *        규칙의 이름, 문구, 우선순위, 기한, 대상, 근거가 같다), `DIFFERENT` (저장되어 있는데 그 가운데 다른 것이 있다)
	 */
	record Candidate(ActionListResponse.Item action, String storedState) {
	}

	/**
	 * 그 변동에 저장된 조치와 견준 것.
	 *
	 * @param compared 그 변동이 처리되어 저장된 영향 범위가 있는가. 없으면 견줄 것이 없다
	 * @param actionCount 저장된 조치의 수
	 * @param onlyStoredCount 저장되어 있는데 지금의 규칙으로는 나오지 않는 조치의 수
	 */
	record Stored(boolean compared, int actionCount, int onlyStoredCount) {
	}

	@GetMapping(PATH)
	@Audited(action = "simulateRules", params = "changeEventId")
	Response simulate(@RequestParam(required = false) String changeEventId) {
		if (changeEventId == null || changeEventId.isBlank()) {
			throw new ApiProblemException(HttpStatus.BAD_REQUEST, "MISSING_CHANGE_EVENT_ID", "changeEventId",
					"변동 이벤트의 식별자가 없습니다. changeEventId 에 변동 이벤트의 식별자를 넣어 다시 보내세요.");
		}
		// 저장소가 담지 못하는 글자가 든 식별자의 변동은 있을 수 없다. 저장소에 묻지 않고 없는 것으로 답한다.
		if (!ActionRecords.isReadableChangeEventId(changeEventId)) {
			throw new ApiProblemException(HttpStatus.NOT_FOUND, "CHANGE_EVENT_NOT_FOUND", "changeEventId",
					"그런 변동 이벤트가 없습니다. 변동 이벤트의 식별자를 확인하세요.");
		}
		EditionProcessing.Simulated simulated = this.processing.simulate(changeEventId);
		String outcome = simulated.failedStage() == null ? "WOULD_CREATE" : "WOULD_FAIL";
		// 어떻게 되는지를 감사 기록에 남긴다.
		AuditTrail.detail("outcome", outcome);
		List<Action> candidates = simulated.simulation() == null ? List.of() : simulated.simulation().actions();
		List<RuleFailure> failed = simulated.simulation() == null ? List.of() : simulated.simulation().failures();
		// 저장된 조치. 식별자로 찾는 데만 쓴다.
		List<Action> storedActions = this.actions.actions(changeEventId);
		Map<String, Action> storedById = new TreeMap<>();
		storedActions.forEach(action -> storedById.put(action.id(), action));
		List<ActionListResponse.Item> items = this.actionViews.items(candidates);
		List<Candidate> shown = new ArrayList<>();
		int matched = 0;
		for (int i = 0; i < candidates.size(); i++) {
			Action candidate = candidates.get(i);
			Action stored = storedById.get(candidate.id());
			if (stored != null) {
				matched++;
			}
			// 내용이 같은지는 rules 가 정한다 (상태와 만든 때는 보지 않는다).
			shown.add(new Candidate(items.get(i),
					stored == null ? "NEW" : candidate.sameContentAs(stored) ? "SAME" : "DIFFERENT"));
		}
		boolean compared = this.actions.impactTargetCounts(List.of(changeEventId)).containsKey(changeEventId);
		return new Response(changeEventId, simulated.pack().packId(), simulated.edition().id(),
				simulated.edition().effectiveDate(), simulated.event().status().name(), outcome, simulated.failedStage(),
				simulated.failureCode(),
				simulated.scope() == null ? null
						: new Impact(simulated.scope().targets().size(), simulated.scope().truncated(),
								simulated.pack().defaultMaxDepth()),
				shown.size(), shown,
				failed.stream()
					.map(failure -> new EditionSubmissionResponse.Failure(failure.ruleNo(), failure.code(), failure.entityId(),
							failure.attributeName(), failure.value()))
					.toList(),
				new Stored(compared, storedActions.size(), storedActions.size() - matched));
	}

}
