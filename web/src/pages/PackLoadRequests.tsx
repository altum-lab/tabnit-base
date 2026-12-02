import { useContext, useEffect, useRef, useState } from "react";
import { api } from "../api/client";
import type { components } from "../api/schema";
import { CONNECTION_FAILED, messageOf } from "../api/problem";
import { Pager } from "./Pager";
import { SessionContext } from "../session";
import { formatInstant } from "../time";

// 승인을 기다리는 Pack 의 적재 요청 (카드 B-33, D7 10절 "적재의 승인", D2 AD-498). 승인을 요구하는 설치에서 Pack 관리
// 권한이 있는 사람에게만 보인다. 서버의 listPackLoadRequests 와 decidePackLoad 의 값을 그대로 보여 준다.
//
// 이 칸은 누가 승인할 수 있는지를 정하지 않는다: 올린 사람의 승인 단추를 가리는 것은 안내이고, 받을지는 서버가 정한다.
// 수는 서버가 준 total 이다.

type Request = components["schemas"]["PackLoadRequestRecord"];
type Warning = components["schemas"]["PackWarning"];
type PackProblem = components["schemas"]["PackProblem"];

type View =
  | { kind: "loading" }
  | { kind: "loaded"; total: number; offset: number; limit: number; requests: Request[] }
  | { kind: "failed"; message: string };

type Decided =
  | { kind: "none" }
  | { kind: "deciding" }
  | { kind: "done"; packId: string; status: string; outcome: string | null; warnings: Warning[] }
  | { kind: "refused"; packId: string; message: string; details: string[] };

const OUTCOMES: Record<string, string> = {
  LOADED: "승인해 적재했습니다",
  UPDATED: "승인해 정의를 바꿨습니다",
  UNCHANGED: "승인했습니다. 이미 있는 것과 같아 정의는 바꾸지 않았습니다",
};

type Props = {
  // 요청이 새로 생기면 바뀌는 값. 바뀌면 목록을 다시 받는다.
  refreshKey: number;
  // 승인해 적재가 끝났다. 화면이 Pack 의 목록을 다시 받고 그 정의를 보인다.
  onLoaded: (packId: string) => void;
};

export function PackLoadRequests({ refreshKey, onLoaded }: Props) {
  const session = useContext(SessionContext);
  const [view, setView] = useState<View>({ kind: "loading" });
  const [decided, setDecided] = useState<Decided>({ kind: "none" });
  const [offset, setOffset] = useState(0);
  // 이미 적재된 Pack 을 바꾸는 요청을 승인하겠다고 눌러 확인을 기다리는 중인 요청 (D2 AD-416 의 확인과 같다).
  const [confirming, setConfirming] = useState<Request | null>(null);
  const latest = useRef(0);

  async function load() {
    const turn = ++latest.current;
    try {
      const { data, error, response } = await api.GET("/api/v1/pack-load-requests", {
        params: { query: { status: "PENDING", offset } },
      });
      if (turn !== latest.current) {
        return;
      }
      // 확인을 기다리던 요청이 그 사이에 판정됐으면 (목록에 없다) 확인을 거둔다: 낡은 요청을 승인하게 두지 않는다.
      setConfirming((current) =>
        current && data?.requests.some((item) => item.packId === current.packId && item.seq === current.seq) ? current : null,
      );
      setView(
        data
          ? { kind: "loaded", total: data.total, offset: data.offset, limit: data.limit, requests: data.requests }
          : { kind: "failed", message: messageOf(error, response.status) },
      );
    } catch {
      if (turn === latest.current) {
        setView({ kind: "failed", message: CONNECTION_FAILED });
      }
    }
  }

  useEffect(() => {
    void load();
  }, [refreshKey, offset]);

  function pressApprove(request: Request) {
    if (request.previousVersion !== null) {
      // 정의가 바뀌면 그 뒤의 계산에 바로 닿는다. 한 번 확인을 받는다.
      setConfirming(request);
      return;
    }
    void decide(request, "APPROVE");
  }

  async function decide(request: Request, decision: "APPROVE" | "REJECT") {
    setConfirming(null);
    setDecided({ kind: "deciding" });
    try {
      const { data, error, response } = await api.POST("/api/v1/pack-load-decisions", {
        body: { packId: request.packId, seq: request.seq, decision },
      });
      if (data) {
        setDecided({ kind: "done", packId: data.packId, status: data.status, outcome: data.outcome, warnings: data.warnings });
        if (data.status === "APPROVED") {
          onLoaded(data.packId);
        }
      } else {
        // 받지 않은 까닭은 서버가 준 그대로다.
        const problem = error as { problems?: PackProblem[]; reasons?: string[] } | undefined;
        const details = Array.isArray(problem?.problems)
          ? problem.problems.map((item) => `${item.file} ${item.item} ${item.message}`.trim())
          : Array.isArray(problem?.reasons)
            ? problem.reasons
            : [];
        setDecided({ kind: "refused", packId: request.packId, message: messageOf(error, response.status), details });
      }
    } catch {
      setDecided({ kind: "refused", packId: request.packId, message: CONNECTION_FAILED, details: [] });
    }
    await load();
  }

  return (
    <section className="pack-load-requests" aria-labelledby="pack-load-requests-title">
      <h3 id="pack-load-requests-title">승인을 기다리는 적재 요청</h3>
      {view.kind === "loading" && <p>적재 요청을 불러오는 중입니다…</p>}
      {view.kind === "failed" && (
        <p role="alert">
          {view.message}{" "}
          <button type="button" onClick={() => void load()}>
            다시 불러오기
          </button>
        </p>
      )}
      {view.kind === "loaded" && view.total === 0 && <p data-testid="pack-load-requests-empty">기다리는 적재 요청이 없습니다.</p>}
      {view.kind === "loaded" && view.total > 0 && (
        <>
          <p>
            <small>
              기다리는 요청 <span data-testid="pack-load-requests-total">{view.total}</span>건. 올린 사람이 아닌, Pack 관리
              권한이 있는 사람이 승인하면 그때 적재됩니다. 승인 전의 Pack 은 적재되지 않은 것입니다.
            </small>
          </p>
          {/* 한 쪽에 다 들어오면 쪽을 넘기는 단추를 보이지 않는다. */}
          {(view.offset > 0 || view.total > view.requests.length) && (
            <Pager
              total={view.total}
              offset={view.offset}
              limit={view.limit}
              shown={view.requests.length}
              disabled={decided.kind === "deciding"}
              onMove={(next) => {
                setConfirming(null);
                setOffset(next);
              }}
            />
          )}
          <table aria-labelledby="pack-load-requests-title">
            <thead>
              <tr>
                <th scope="col">Pack</th>
                <th scope="col">버전</th>
                <th scope="col">바뀔 것</th>
                <th scope="col">올린 사람</th>
                <th scope="col">요청한 때</th>
                <th scope="col">판정</th>
              </tr>
            </thead>
            <tbody>
              {view.requests.map((request) => {
                const mine = session?.loginId === request.requestedBy;
                return (
                  <tr key={`${request.packId}/${request.seq}`} data-request-pack={request.packId} data-request-seq={request.seq}>
                    <td>{request.packId}</td>
                    <td>
                      {request.previousVersion === null
                        ? `${request.packVersion} (처음 적재)`
                        : `${request.previousVersion} → ${request.packVersion}`}
                    </td>
                    <td>{request.previousVersion === null ? "정의 전체" : `${request.changeCount}줄`}</td>
                    <td data-testid="request-by">{request.requestedBy}</td>
                    <td>
                      <time dateTime={request.requestedAt}>{formatInstant(request.requestedAt, session?.timeZone)}</time>
                    </td>
                    <td>
                      {mine ? (
                        <small data-testid="request-mine">내가 올린 요청입니다. 다른 사람이 승인해야 합니다. </small>
                      ) : (
                        <button
                          type="button"
                          disabled={decided.kind === "deciding" || confirming !== null}
                          onClick={() => pressApprove(request)}
                        >
                          승인
                        </button>
                      )}{" "}
                      <button type="button" disabled={decided.kind === "deciding"} onClick={() => void decide(request, "REJECT")}>
                        {mine ? "요청 거두기" : "반려"}
                      </button>
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </>
      )}

      {confirming && (
        <p data-testid="approve-confirm">
          <strong>{confirming.packId}</strong> 은(는) 이미 적재된 Pack 입니다 (버전 {confirming.previousVersion} →{" "}
          {confirming.packVersion}). 승인하면 서버의 폴더에 놓인 내용으로 지금의 정의를 바꿉니다. 바뀐 정의는 그 뒤의
          계산부터 쓰입니다.{" "}
          <button type="button" onClick={() => void decide(confirming, "APPROVE")}>
            승인해 적재
          </button>{" "}
          <button type="button" onClick={() => setConfirming(null)}>
            그만두기
          </button>
        </p>
      )}
      {decided.kind === "deciding" && <p>판정하는 중입니다…</p>}
      {decided.kind === "done" && (
        <>
          <p data-testid="request-decided">
            <strong>{decided.packId}</strong>:{" "}
            {decided.status === "APPROVED"
              ? (OUTCOMES[decided.outcome ?? ""] ?? "승인했습니다")
              : "반려했습니다. 적재하지 않았습니다"}
            .
            {decided.warnings.length > 0 && <> 경고 {decided.warnings.length}건이 있습니다. 적재는 됐습니다.</>}
          </p>
          {decided.warnings.length > 0 && (
            <ul aria-label="적재의 경고">
              {decided.warnings.map((warning, index) => (
                <li key={index}>
                  <small>
                    <code>
                      {warning.file} {warning.item}
                    </code>
                  </small>{" "}
                  {warning.message}
                </li>
              ))}
            </ul>
          )}
        </>
      )}
      {decided.kind === "refused" && (
        <>
          <p role="alert" data-testid="request-refused">
            <strong>{decided.packId}</strong> 의 요청을 판정하지 못했습니다. {decided.message}
          </p>
          {decided.details.length > 0 && (
            <ol aria-label="받지 않은 까닭">
              {decided.details.map((detail, index) => (
                <li key={index}>{detail}</li>
              ))}
            </ol>
          )}
        </>
      )}
    </section>
  );
}
