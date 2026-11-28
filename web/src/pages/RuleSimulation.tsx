import { useEffect, useState } from "react";
import { api, type RuleSimulation as Simulation } from "../api/client";
import { CONNECTION_FAILED, messageOf } from "../api/problem";
import { EntityName } from "./EntityName";
import { FAILURE_GUIDE, RULE_FAILURE_GUIDE, guide } from "./UnprocessedChanges";

// 변동 하나에 지금의 규칙을 저장하지 않고 돌려 본 결과 (카드 B-21, D7 6절, D2 AD-441).
// 서버의 simulateRules (docs/api/openapi.yaml) 의 값을 그대로 보여 준다.
//
// 이 칸은 계산하지 않는다.
// - 만들어질 조치의 수, 영향 대상의 수, 저장된 조치의 수, 더는 나오지 않는 조치의 수는 서버가 준 것이다.
// - 줄의 차례는 서버가 준 것이다 (처리할 때 만드는 차례). 저장된 것과 같은지도 서버가 견준 것이다.

type View =
  | { kind: "loading" }
  | { kind: "loaded"; result: Simulation }
  | { kind: "failed"; message: string };

const STORED_STATE: Record<string, string> = {
  NEW: "새로 생깁니다",
  SAME: "이미 있습니다 (같음)",
  DIFFERENT: "이미 있습니다 (내용이 다름)",
};

export function RuleSimulation({ changeEventId }: { changeEventId: string }) {
  const [view, setView] = useState<View>({ kind: "loading" });

  useEffect(() => {
    let current = true;
    setView({ kind: "loading" });
    api
      .GET("/api/v1/rule-simulation", { params: { query: { changeEventId } } })
      .then(({ data, error, response }) => {
        if (current) {
          setView(data ? { kind: "loaded", result: data } : { kind: "failed", message: messageOf(error, response.status) });
        }
      })
      .catch(() => {
        if (current) {
          setView({ kind: "failed", message: CONNECTION_FAILED });
        }
      });
    return () => {
      current = false;
    };
  }, [changeEventId]);

  return (
    <section aria-label="규칙을 돌려 본 결과" data-change-event-id={changeEventId}>
      <h3>규칙을 돌려 본 결과</h3>
      {view.kind === "loading" && <p role="status">지금의 규칙을 돌려 보는 중입니다…</p>}
      {view.kind === "failed" && <p role="alert">{view.message}</p>}
      {view.kind === "loaded" && <Loaded result={view.result} />}
    </section>
  );
}

function Loaded({ result }: { result: Simulation }) {
  return (
    <>
      <p role="status" data-testid="simulation-outcome">
        <strong>저장하지 않았습니다.</strong> 지금 적재된 규칙으로, 지금의 자료로 돌려 본 것입니다 (적용일 {result.effectiveDate}).{" "}
        {result.outcome === "WOULD_CREATE" ? (
          <>
            만들어질 조치 {result.actionCount}.{" "}
            {result.impact !== null && (
              <>
                영향 대상 {result.impact.targetCount}
                {result.impact.truncated && <> (최대 깊이 {result.impact.maxDepth} 에서 멈췄습니다)</>}.
              </>
            )}
          </>
        ) : (
          <>
            지금 처리하면 실패합니다 ({result.failedStage === "IMPACT" ? "영향 범위 계산" : "규칙 실행"}에서).{" "}
            {guide(FAILURE_GUIDE, result.failureCode)}
          </>
        )}
      </p>
      {result.stored.compared && (
        <p data-testid="simulation-stored">
          이 변동에 저장된 조치 {result.stored.actionCount}.{" "}
          {result.outcome === "WOULD_CREATE" ? (
            <>그 가운데 지금의 규칙으로는 나오지 않는 것 {result.stored.onlyStoredCount}.</>
          ) : (
            // 실패하면 만들어질 조치가 없어 견줄 수 없다. 저장된 조치가 더는 나오지 않는다는 뜻으로 읽히지 않게 한다.
            <>지금은 실패해서 저장된 조치와 견주지 못했습니다.</>
          )}{" "}
          저장된 조치는 바뀌지 않았습니다.
        </p>
      )}
      {result.failures.length > 0 && (
        <ul aria-label="실패하는 규칙">
          {result.failures.map((failure) => (
            <li key={failure.ruleNo} data-rule-no={failure.ruleNo} data-failure-code={failure.code}>
              규칙 {failure.ruleNo}: {guide(RULE_FAILURE_GUIDE, failure.code)}
              {(failure.entityId !== null || failure.attributeName !== null || failure.value !== null) && (
                <small>
                  {" "}
                  ({[failure.entityId, failure.attributeName, failure.value].filter((part) => part !== null).join(", ")})
                </small>
              )}
            </li>
          ))}
        </ul>
      )}
      {result.actions.length > 0 && (
        <table aria-label="만들어질 조치">
          <thead>
            <tr>
              <th scope="col">규칙</th>
              <th scope="col">할 일</th>
              <th scope="col">우선순위</th>
              <th scope="col">기한</th>
              <th scope="col">대상</th>
              <th scope="col">저장된 조치와</th>
            </tr>
          </thead>
          <tbody>
            {result.actions.map((candidate) => (
              <tr key={candidate.action.id} data-rule-no={candidate.action.ruleNo}>
                <td>
                  {candidate.action.ruleNo} <small>{candidate.action.ruleLabel}</small>
                </td>
                <td>{candidate.action.actionText}</td>
                <td>{candidate.action.priority}</td>
                <td>{candidate.action.dueDate}</td>
                <td>
                  <EntityName entity={candidate.action.target} />
                </td>
                <td data-testid="stored-state">{STORED_STATE[candidate.storedState] ?? candidate.storedState}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      {result.outcome === "WOULD_CREATE" && result.actionCount === 0 && (
        <p role="status">이 변동에는 지금의 규칙 가운데 걸리는 것이 없습니다.</p>
      )}
    </>
  );
}
