import { Fragment, useCallback, useContext, useEffect, useState } from "react";
import { api } from "../api/client";
import { CONNECTION_FAILED, messageOf } from "../api/problem";
import { SessionContext } from "../session";
import { formatInstant } from "../time";
import { can } from "../roles";
import { Badge } from "../Badge";

// 변동 이벤트를 철회하고 그 철회를 되돌린다 (카드 B-31, D2 AD-460). 변동 감지 화면의 변동 이벤트 목록 아래에 나온다.
// 서버의 listChangeEventWithdrawals, listActionGroups, withdrawChangeEvent 를 부른다.
//
// 이 화면은 정하지 않는다: 어느 조치가 거둬지고 되살아나는지는 서버가 정한다. 화면은 누르기 전에 지금 그 변동의 조치가
// 상태마다 몇 건인지를 서버에서 받아 보이고 (서버가 센 수다), 사유를 받아 보낸다.

const STATUS_LABEL: Record<string, string> = {
  PENDING: "대기",
  CONFIRMED: "확정",
  DONE: "완료",
  ON_HOLD: "보류",
  REJECTED: "반려",
  WITHDRAWN: "철회",
};

const EVENT_STATUS: Record<string, string> = { PENDING: "대기", PROCESSED: "처리됨", FAILED: "실패", WITHDRAWN: "철회됨" };

type Props = {
  packId: string;
  changeEventId: string;
  // 철회하거나 되돌린 뒤에 목록을 다시 받게 한다.
  onChanged: () => void;
};

type History = {
  status: string;
  withdrawals: { seq: number; kind: string; decidedBy: string; decidedAt: string; note: string }[];
};

type View =
  | { kind: "loading" }
  | { kind: "loaded"; history: History; counts: { status: string; count: number }[] }
  | { kind: "failed"; message: string };

export function ChangeWithdrawal({ packId, changeEventId, onChanged }: Props) {
  const session = useContext(SessionContext);
  const [view, setView] = useState<View>({ kind: "loading" });
  const [note, setNote] = useState("");
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState<{ ok: boolean; message: string } | null>(null);

  const load = useCallback(async () => {
    setView({ kind: "loading" });
    try {
      const history = await api.GET("/api/v1/change-event-withdrawals", { params: { query: { changeEventId } } });
      if (!history.data) {
        setView({ kind: "failed", message: messageOf(history.error, history.response.status) });
        return;
      }
      // 그 변동의 조치가 상태마다 몇 건인지: 묶음마다 서버가 센 수를 상태별로 모은다 (한 변동의 묶음은 규칙의 수만큼이다).
      const totals = new Map<string, number>();
      for (let offset = 0; ; ) {
        const groups = await api.GET("/api/v1/action-groups", {
          params: { query: { packId, changeEventId, offset, limit: 200 } },
        });
        if (!groups.data) {
          setView({ kind: "failed", message: messageOf(groups.error, groups.response.status) });
          return;
        }
        for (const group of groups.data.groups) {
          for (const count of group.counts) {
            totals.set(count.status, (totals.get(count.status) ?? 0) + count.count);
          }
        }
        offset += groups.data.groups.length;
        if (groups.data.groups.length === 0 || offset >= groups.data.total) {
          break;
        }
      }
      const counts = Object.keys(STATUS_LABEL)
        .filter((status) => totals.has(status))
        .map((status) => ({ status, count: totals.get(status) ?? 0 }));
      setView({ kind: "loaded", history: history.data, counts });
    } catch {
      setView({ kind: "failed", message: CONNECTION_FAILED });
    }
  }, [packId, changeEventId]);

  useEffect(() => {
    void load();
  }, [load]);

  async function send(change: "WITHDRAW" | "RESTORE") {
    if (busy) {
      return;
    }
    setBusy(true);
    setResult(null);
    try {
      const { data, error, response } = await api.POST("/api/v1/change-event-withdrawals", {
        body: { changeEventId, change, note },
      });
      if (data) {
        setResult({
          ok: true,
          message:
            change === "WITHDRAW"
              ? `변동을 철회했습니다. 조치 ${data.changedActions}건을 거뒀습니다.`
              : `철회를 되돌렸습니다. 조치 ${data.changedActions}건이 되살아났습니다.`,
        });
        setNote("");
        onChanged();
      } else {
        setResult({ ok: false, message: messageOf(error, response.status) });
      }
      await load();
    } catch {
      setResult({ ok: false, message: CONNECTION_FAILED });
    } finally {
      setBusy(false);
    }
  }

  // 변동을 철회하고 되돌리는 것은 "변동 관리" 권한이 있는 사람이 한다 (D2 AD-460, AD-486).
  const admin = can(session, "CHANGE_MANAGE");
  return (
    <section aria-labelledby="change-withdrawal-title" data-withdrawal-of={changeEventId}>
      <h3 id="change-withdrawal-title">변동의 철회</h3>
      <p>
        <small>변동 이벤트 {changeEventId}</small>
      </p>
      {view.kind === "loading" && <p role="status">불러오는 중입니다…</p>}
      {view.kind === "failed" && (
        <p role="alert">
          {view.message}{" "}
          <button type="button" onClick={() => void load()}>
            다시 불러오기
          </button>
        </p>
      )}
      {result && (
        <p role={result.ok ? "status" : "alert"} data-testid="withdrawal-result">
          {result.message}
        </p>
      )}
      {view.kind === "loaded" && (
        <>
          <p>
            지금의 상태: <Badge value={view.history.status}>
              <strong data-testid="withdrawal-status">{EVENT_STATUS[view.history.status] ?? view.history.status}</strong>
            </Badge>
            {" · "}이 변동의 조치:{" "}
            <span data-testid="withdrawal-counts">
              {view.counts.length === 0
                ? "없음"
                : view.counts.map((count, index) => (
                    <Fragment key={count.status}>
                      {index > 0 && ", "}
                      <Badge value={count.status}>
                        {STATUS_LABEL[count.status] ?? count.status} {count.count}
                      </Badge>
                    </Fragment>
                  ))}
            </span>
          </p>
          {view.history.status === "WITHDRAWN" ? (
            <p data-testid="withdrawal-explain">
              철회를 되돌리면 변동은 철회하기 전의 상태로 돌아가고, 이 철회로 거둔 조치만 거두기 전의 상태 (대기 또는
              보류)로 되살아납니다. 사람이 조치에 직접 철회한 것은 그대로입니다.
            </p>
          ) : (
            <p data-testid="withdrawal-explain">
              철회하면 이 변동의 <strong>대기와 보류인 조치가 모두 철회</strong>됩니다. 확정한 조치와 끝난 조치 (완료,
              반려, 철회)는 그대로입니다. 올린 판의 자료는 바뀌지 않습니다: 자료를 바로잡으려면 고친 판을 올립니다. 철회는
              되돌릴 수 있습니다.
            </p>
          )}
          {admin ? (
            <p>
              <label>
                사유{" "}
                <input
                  value={note}
                  onChange={(event) => setNote(event.target.value)}
                  maxLength={1000}
                  size={40}
                  aria-describedby="change-withdrawal-title"
                />
              </label>{" "}
              {view.history.status === "WITHDRAWN" ? (
                <button type="button" disabled={busy || note.trim() === ""} onClick={() => void send("RESTORE")}>
                  철회 되돌리기
                </button>
              ) : (
                <button type="button" disabled={busy || note.trim() === ""} onClick={() => void send("WITHDRAW")}>
                  이 변동을 철회하기
                </button>
              )}
            </p>
          ) : (
            <p data-testid="withdrawal-admin-only">변동을 철회하거나 되돌리는 것은 시스템 운영자가 합니다.</p>
          )}
          {view.history.withdrawals.length > 0 && (
            <table aria-label="철회의 차례">
              <thead>
                <tr>
                  <th scope="col">차례</th>
                  <th scope="col">무엇을</th>
                  <th scope="col">누가</th>
                  <th scope="col">언제</th>
                  <th scope="col">사유</th>
                </tr>
              </thead>
              <tbody>
                {view.history.withdrawals.map((one) => (
                  <tr key={one.seq}>
                    <td>{one.seq}</td>
                    <td>{one.kind === "WITHDRAWN" ? "철회" : "철회를 되돌림"}</td>
                    <td>{one.decidedBy}</td>
                    <td>
                      <time dateTime={one.decidedAt}>{formatInstant(one.decidedAt, session?.timeZone)}</time>
                    </td>
                    <td>{one.note}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </>
      )}
    </section>
  );
}
