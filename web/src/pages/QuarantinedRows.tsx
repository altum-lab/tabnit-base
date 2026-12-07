import { Masked } from "./Masked";
import { useCallback, useContext, useEffect, useRef, useState } from "react";
import { api, type QuarantinedRow, type QuarantinedRowSummary, type QuarantineRuleList } from "../api/client";
import { CONNECTION_FAILED, messageOf } from "../api/problem";
import { SessionContext } from "../session";
import { can } from "../roles";
import { formatInstant } from "../time";
import { Pager } from "./Pager";
import { Badge } from "../Badge";
import { UnreadableRows } from "./UnreadableRows";

// 격리된 행의 목록과 판정 (D7 5절 "품질 게이트와 격리", D2 AD-471, AD-496).
// 서버의 listQuarantinedRows 와 decideQuarantinedRow (docs/api/openapi.yaml) 의 값을 보여 준다.
//
// 이 화면은 계산하지 않는다. 점수와 기준과 어긴 속성은 서버가 준 값이고, 목록은 서버가 준 순서 그대로 그린다.
// 단추는 서버가 준 "지금 내릴 수 있는 판정"으로만 보인다.

type List =
  | { kind: "loading" }
  | { kind: "loaded"; rows: QuarantinedRow[]; total: number; offset: number; limit: number }
  | { kind: "failed"; message: string };

type Decision =
  | { kind: "idle" }
  | { kind: "running"; id: string }
  | { kind: "done"; message: string }
  | { kind: "failed"; message: string };

const STATUS_LABEL: Record<string, string> = {
  PENDING: "판정을 기다림",
  APPROVED: "승인해 넣음",
  REJECTED: "반려",
  SUPERSEDED: "뒤의 투입이 다시 판단해 닫힘",
  // 남긴 판정으로 사람을 기다리지 않고 처리했다 (카드 C-29).
  AUTO_APPROVED: "남긴 판정으로 자동 승인",
  AUTO_REJECTED: "남긴 판정으로 자동 반려",
};

// 점수는 소수 둘째 자리까지 적는다 (서버가 그 자리까지 준다).
export function score(value: number): string {
  return value.toFixed(2);
}

// 판을 올리거나 돌려 본 답의 격리된 (격리될) 행. 올린 결과, 지난 판의 결과, 돌려 본 결과가 함께 쓴다.
export function QuarantinedSummary({ rows, caption }: { rows: QuarantinedRowSummary[]; caption: string }) {
  if (rows.length === 0) {
    return null;
  }
  return (
    <table data-testid="quarantined-summary">
      <caption>{caption}</caption>
      <thead>
        <tr>
          <th scope="col">행</th>
          <th scope="col">항목의 키</th>
          <th scope="col">점수</th>
          <th scope="col">기준</th>
          <th scope="col">제약을 어긴 속성</th>
          <th scope="col">처리</th>
        </tr>
      </thead>
      <tbody>
        {rows.map((row) => (
          <tr key={row.rowNo} data-row-no={row.rowNo} data-status={row.status}>
            <td>{row.rowNo}</td>
            <td>{row.itemKey}</td>
            <td>{score(row.score)}</td>
            <td>{score(row.threshold)}</td>
            <td>{row.failedAttributes.map((attribute) => attribute.label).join(", ")}</td>
            <td>
              {/* 서버가 준 값을 옮겨 적는다: 격리했는가, 남긴 판정으로 자동으로 처리했는가. */}
              {row.status === "PENDING" ? "격리 (판정을 기다림)" : (STATUS_LABEL[row.status] ?? row.status)}
              {row.ruleId != null && ` (남긴 판정 ${row.ruleId}번)`}
            </td>
          </tr>
        ))}
      </tbody>
    </table>
  );
}

export function QuarantinedRows({
  packId,
  refreshKey,
  onDecided,
}: {
  packId: string;
  refreshKey: number;
  // 판정이 끝났다 (되었든 안 되었든). 화면이 다른 목록을 다시 받게 한다: 승인하면 판과 변동이 생긴다.
  onDecided?: () => void;
}) {
  const session = useContext(SessionContext);
  const [list, setList] = useState<List>({ kind: "loading" });
  const [decision, setDecision] = useState<Decision>({ kind: "idle" });
  const [pendingOnly, setPendingOnly] = useState(true);
  const [note, setNote] = useState("");
  // 다음에도 이렇게 (카드 C-29): 이번 판정을 남길지. 판정마다 다시 고른다.
  const [remember, setRemember] = useState(false);
  // 남긴 판정의 목록을 다시 받게 하는 수.
  const [rulesKey, setRulesKey] = useState(0);
  // 목록의 자리. 서버가 나눠 준다 (D7 2절 "나눠 주기"): 화면은 건너뛸 수만 정해 보낸다.
  const [offset, setOffset] = useState(0);
  const latestRequest = useRef(0);

  const load = useCallback(async () => {
    // 가장 나중에 보낸 요청의 답만 쓴다.
    const request = ++latestRequest.current;
    setList({ kind: "loading" });
    try {
      const { data, error, response } = await api.GET("/api/v1/quarantined-rows", {
        params: { query: pendingOnly ? { packId, status: "PENDING", offset } : { packId, offset } },
      });
      if (request !== latestRequest.current) {
        return;
      }
      setList(
        data
          ? { kind: "loaded", rows: data.rows, total: data.total, offset: data.offset, limit: data.limit }
          : { kind: "failed", message: messageOf(error, response.status) },
      );
    } catch {
      if (request === latestRequest.current) {
        setList({ kind: "failed", message: CONNECTION_FAILED });
      }
    }
  }, [packId, pendingOnly, offset]);

  useEffect(() => {
    void load();
  }, [load, refreshKey]);

  useEffect(() => {
    // 판정해 줄어든 목록의 끝을 지나 있으면 (이 쪽의 마지막 행을 판정했다) 앞 쪽으로 돌아간다.
    if (list.kind === "loaded" && list.rows.length === 0 && list.total > 0 && list.offset > 0) {
      setOffset(Math.max(0, list.offset - list.limit));
    }
  }, [list]);

  useEffect(() => {
    // 다른 Pack 의 판정 결과가 이 Pack 의 것처럼 보이지 않게 지운다.
    setDecision({ kind: "idle" });
  }, [packId]);

  async function decide(row: QuarantinedRow, what: "APPROVE" | "REJECT") {
    setDecision({ kind: "running", id: row.id });
    try {
      const { data, error, response } = await api.POST("/api/v1/quarantine-decisions", {
        body: {
          quarantinedRowId: row.id,
          decision: what,
          ...(note.trim() === "" ? {} : { note }),
          ...(remember ? { remember: true } : {}),
        },
      });
      if (data) {
        setNote("");
        setRemember(false);
        setDecision({
          kind: "done",
          message:
            decided(row, data.row.status, data.released) +
            (data.rule ? ` 이 판정을 남겼습니다 (남긴 판정 ${data.rule.id}번): 같은 행이 같은 값으로 다시 오면 이대로 처리합니다.` : ""),
        });
      } else {
        setDecision({ kind: "failed", message: messageOf(error, response.status) });
      }
    } catch {
      setDecision({ kind: "failed", message: CONNECTION_FAILED });
    }
    // 되었든 안 되었든 지금의 목록을 다시 받는다 (다른 사람이 먼저 판정했을 수 있다).
    void load();
    setRulesKey((key) => key + 1);
    onDecided?.();
  }

  const mayDecide = can(session, "EDITION_WRITE");
  const busy = decision.kind === "running";

  return (
    <section aria-labelledby="quarantined-title" data-testid="quarantined">
      <h2 id="quarantined-title">격리된 행</h2>
      <p>
        품질의 점수가 그 입력 자료의 기준에 못 미쳐 넣지 않은 행입니다. 점수는 제약을 지킨 속성의 수를 제약이 걸린 속성의
        수로 나눈 값입니다. 승인하면 그 행이 그 판의 적용일로 들어오고 (그 뒤에 더 늦은 적용일의 변경 묶음이 들어와 있으면 그
        날로), 반려하면 들어오지 않습니다. 값을 고쳐 다음 판에 담아 올려도 됩니다: 새 판이 그 행을 다시 판단하면 앞 판의
        판정하지 않은 행은 닫힙니다 (전체 판은 모든 행을, 변경 묶음은 담긴 행을 다시 판단합니다).
      </p>
      <p>
        <label>
          <input
            type="checkbox"
            checked={pendingOnly}
            onChange={(event) => {
              setPendingOnly(event.target.checked);
              setOffset(0);
            }}
          />{" "}
          판정을
          기다리는 행만 보기
        </label>
      </p>

      {list.kind === "loading" && <p role="status">격리된 행을 불러오는 중입니다…</p>}

      {list.kind === "failed" && (
        <p role="alert">
          {list.message}{" "}
          <button type="button" onClick={() => void load()}>
            다시 불러오기
          </button>
        </p>
      )}

      {list.kind === "loaded" && list.rows.length === 0 && (
        <p role="status" data-testid="quarantined-empty">
          {pendingOnly ? "판정을 기다리는 격리된 행이 없습니다." : "격리된 행이 없습니다."}
        </p>
      )}

      {list.kind === "loaded" && list.rows.length > 0 && (
        <>
          {mayDecide && (
            <p>
              <label>
                판정의 사유 (적지 않아도 됩니다){" "}
                <input
                  type="text"
                  value={note}
                  maxLength={1000}
                  onChange={(event) => setNote(event.target.value)}
                  disabled={busy}
                />
              </label>{" "}
              <label>
                <input type="checkbox" checked={remember} onChange={(event) => setRemember(event.target.checked)} disabled={busy} />{" "}
                다음에도 이렇게
              </label>{" "}
              <small>고르고 판정하면, 같은 키의 행이 같은 값으로 다시 왔을 때 사람을 기다리지 않고 그 판정대로 처리합니다.</small>
            </p>
          )}
          <table>
            <caption className="same-as-heading">격리된 행</caption>
            <thead>
              <tr>
                <th scope="col">판과 행</th>
                <th scope="col">항목의 키</th>
                <th scope="col">점수 / 기준</th>
                <th scope="col">제약을 어긴 속성</th>
                <th scope="col">그 행의 값</th>
                <th scope="col">상태와 판정</th>
              </tr>
            </thead>
            <tbody>
              {list.rows.map((row) => (
                <tr key={row.id} data-quarantined-row-id={row.id} data-status={row.status}>
                  <td>
                    {row.inputSourceLabel} {row.editionNo}판, 적용일 {row.effectiveDate}, {row.rowNo}번째 행
                  </td>
                  <td>{row.itemKey}</td>
                  <td>
                    {score(row.score)} / {score(row.threshold)}
                  </td>
                  <td>{row.failedAttributes.map((attribute) => attribute.label).join(", ")}</td>
                  <td>
                    <ul>
                      {row.cells.map((cell) => (
                        <li key={cell.column}>
                          {cell.column}: {cell.masked ? <Masked /> : cell.value === "" ? <em>(빈 칸)</em> : cell.value}
                        </li>
                      ))}
                    </ul>
                  </td>
                  <td>
                    <p>{STATUS_LABEL[row.status] ?? row.status}</p>
                    {row.ruleId != null && (
                      <p data-testid="row-rule">
                        <small>남긴 판정 {row.ruleId}번에서 왔습니다 (아래 "남긴 판정").</small>
                      </p>
                    )}
                    {row.decidedBy != null && (
                      <p>
                        <small>
                          {row.decidedBy}
                          {row.note != null ? `: ${row.note}` : ""}
                        </small>
                      </p>
                    )}
                    {mayDecide && row.allowedDecisions.includes("APPROVE") && (
                      <button type="button" onClick={() => void decide(row, "APPROVE")} disabled={busy}>
                        승인해 넣기
                      </button>
                    )}{" "}
                    {mayDecide && row.allowedDecisions.includes("REJECT") && (
                      <button type="button" onClick={() => void decide(row, "REJECT")} disabled={busy}>
                        반려
                      </button>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
          {list.total > list.rows.length && (
            <p data-testid="quarantined-paging">
              {/* 전체 수와 자리는 서버가 준 값이다. */}
              모두 {list.total}개 가운데 {list.offset + 1}번째부터 {list.offset + list.rows.length}번째까지입니다.{" "}
              <button type="button" onClick={() => setOffset(Math.max(0, list.offset - list.limit))} disabled={list.offset === 0}>
                앞의 행
              </button>{" "}
              <button
                type="button"
                onClick={() => setOffset(list.offset + list.limit)}
                disabled={list.offset + list.rows.length >= list.total}
              >
                다음 행
              </button>
            </p>
          )}
          {!mayDecide && <p data-testid="quarantine-decide-not-allowed">판정은 판을 올리는 권한이 있는 사람이 합니다.</p>}
        </>
      )}

      {decision.kind === "running" && <p role="status">판정하는 중입니다…</p>}

      {decision.kind === "failed" && <p role="alert">{decision.message}</p>}

      {decision.kind === "done" && (
        <p role="status" data-testid="quarantine-decision-result">
          {decision.message}
        </p>
      )}

      <QuarantineRulesList packId={packId} refreshKey={refreshKey + rulesKey} mayDisable={mayDecide} />
      {/* 읽지 못한 행 (카드 C-37, D2 AD-562): 넣을 수 없는 행이라 따로 보인다. 판을 올리거나 판정하면 다시 받는다. */}
      <UnreadableRows packId={packId} refreshKey={refreshKey + rulesKey} mayAcknowledge={mayDecide} />
    </section>
  );
}

type Rules =
  | { kind: "loading" }
  | { kind: "loaded"; list: QuarantineRuleList }
  | { kind: "failed"; message: string };

// 남긴 판정의 목록 (카드 C-29, D7 5절 "남긴 판정"). 서버의 listQuarantineRules 의 값을 그대로 보인다: 줄과 차례 (최근에
// 남긴 것부터), 전체 수, 적용한 수는 서버가 준 것이다. 끄는 것은 판 올리기 권한이 있는 사람만 한다.
function QuarantineRulesList({ packId, refreshKey, mayDisable }: { packId: string; refreshKey: number; mayDisable: boolean }) {
  const timeZone = useContext(SessionContext)?.timeZone;
  const [rules, setRules] = useState<Rules>({ kind: "loading" });
  const [offset, setOffset] = useState(0);
  const [refused, setRefused] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const latest = useRef(0);

  const load = useCallback(async () => {
    const turn = ++latest.current;
    try {
      const { data, error, response } = await api.GET("/api/v1/quarantine-rules", { params: { query: { packId, offset } } });
      if (turn !== latest.current) {
        return;
      }
      setRules(data ? { kind: "loaded", list: data } : { kind: "failed", message: messageOf(error, response.status) });
    } catch {
      if (turn === latest.current) {
        setRules({ kind: "failed", message: CONNECTION_FAILED });
      }
    }
  }, [packId, offset]);

  useEffect(() => {
    void load();
  }, [load, refreshKey]);

  async function disable(ruleId: number) {
    setBusy(true);
    setRefused(null);
    try {
      const { data, error, response } = await api.POST("/api/v1/quarantine-rule-updates", { body: { ruleId, active: false } });
      if (!data) {
        setRefused(messageOf(error, response.status));
      }
    } catch {
      setRefused(CONNECTION_FAILED);
    } finally {
      setBusy(false);
    }
    // 되었든 안 되었든 지금의 목록을 다시 받는다.
    void load();
  }

  if (rules.kind === "loading") {
    return null;
  }
  return (
    <div data-testid="quarantine-rules">
      <h3>남긴 판정</h3>
      <p>
        "다음에도 이렇게"로 남긴 판정입니다. 그 입력 자료에서 같은 키의 행이 판정했을 때와 같은 값으로 다시 오면 사람을 기다리지 않고
        이 판정대로 처리합니다. 값이 하나라도 달라지면 다시 격리됩니다. 끄면 그때부터 다시 격리되어 사람이 봅니다.
      </p>
      {refused && <p role="alert">{refused}</p>}
      {rules.kind === "failed" && <p role="alert">{rules.message}</p>}
      {rules.kind === "loaded" && rules.list.total === 0 && (
        <p role="status" data-testid="quarantine-rules-empty">
          남긴 판정이 없습니다.
        </p>
      )}
      {rules.kind === "loaded" && rules.list.total > 0 && (
        <>
          <Pager
            total={rules.list.total}
            offset={rules.list.offset}
            limit={rules.list.limit}
            shown={rules.list.rules.length}
            onMove={(next) => setOffset(next)}
          />
          <table aria-label="남긴 판정">
            <thead>
              <tr>
                <th scope="col">번호</th>
                <th scope="col">입력 자료</th>
                <th scope="col">항목의 키</th>
                <th scope="col">판정</th>
                <th scope="col">남긴 사람과 때</th>
                <th scope="col">자동으로 처리한 행</th>
                <th scope="col">상태</th>
              </tr>
            </thead>
            <tbody>
              {rules.list.rules.map((rule) => (
                <tr key={rule.id} data-rule-id={rule.id} data-active={rule.active}>
                  <td>{rule.id}</td>
                  <td>{rule.inputSourceLabel}</td>
                  <td>{rule.itemKey}</td>
                  <td data-testid="rule-decision">{rule.decision === "APPROVED" ? "다음에도 넣는다" : "다음에도 넣지 않는다"}</td>
                  <td>
                    {rule.createdBy},{" "}
                    <time dateTime={rule.createdAt} title={`협정 세계시 ${rule.createdAt}`}>
                      {formatInstant(rule.createdAt, timeZone)}
                    </time>
                  </td>
                  <td data-testid="rule-applied">{rule.appliedCount}</td>
                  <td data-testid="rule-state">
                    {rule.active ? (
                      <>
                        <Badge tone="ok">켜짐</Badge>{" "}
                        {mayDisable && (
                          <button type="button" disabled={busy} onClick={() => void disable(rule.id)}>
                            끄기
                          </button>
                        )}
                      </>
                    ) : (
                      <>
                        <Badge tone="neutral">꺼짐</Badge> <small>{rule.disabledBy} 이(가) 껐습니다.</small>
                      </>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </>
      )}
    </div>
  );
}

// 판정한 결과의 문구. 값은 서버가 준 것이다.
function decided(
  row: QuarantinedRow,
  status: string,
  released: { outcome: string; editionId: string | null; changeEventIds: string[]; processingNotStarted: boolean } | null,
): string {
  if (status === "REJECTED") {
    return `${row.itemKey} 의 행을 반려했습니다. 넣지 않습니다.`;
  }
  if (released == null || released.outcome !== "ACCEPTED") {
    return `${row.itemKey} 의 행을 승인했습니다. 지금의 자료와 같아 바뀐 것이 없습니다.`;
  }
  if (released.processingNotStarted) {
    return `${row.itemKey} 의 행을 승인해 넣었습니다. 바뀐 항목의 처리를 시작하지 못했습니다: 조치는 아직 만들어지지 않았습니다. 다음에 판을 올릴 때 함께 처리됩니다.`;
  }
  return `${row.itemKey} 의 행을 승인해 넣었습니다. 생긴 변동은 아래의 변동 이벤트에서 봅니다.`;
}
