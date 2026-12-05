import { useCallback, useContext, useEffect, useRef, useState } from "react";
import { api, type UnreadableRow } from "../api/client";
import { CONNECTION_FAILED, messageOf } from "../api/problem";
import { SessionContext } from "../session";
import { formatInstant } from "../time";
import { Pager } from "./Pager";
import { Badge } from "../Badge";

// 읽지 못한 행의 목록과 확인 (카드 C-37, D7 5절 "읽지 못한 행", D2 AD-562). 격리된 행의 자리에 함께 놓인다.
// 서버의 listUnreadableRows 와 acknowledgeUnreadableRow (docs/api/openapi.yaml) 의 값을 보여 준다.
//
// 이 칸은 계산하지 않는다. 어느 행이 읽지 못한 행인지, 까닭의 문구, 상태, 지금 확인할 수 있는지는 서버가 준 값이고
// 목록은 서버가 준 순서 그대로 그린다. 읽지 못한 행은 넣을 수 있는 행이 아니다: 승인은 없다.

type List =
  | { kind: "loading" }
  | { kind: "loaded"; rows: UnreadableRow[]; total: number; offset: number; limit: number }
  | { kind: "failed"; message: string };

type Done = { kind: "idle" } | { kind: "running"; id: string } | { kind: "done"; message: string } | { kind: "failed"; message: string };

const STATUS_LABEL: Record<UnreadableRow["status"], string> = {
  PENDING: "확인을 기다림",
  ACKNOWLEDGED: "확인함",
  SUPERSEDED: "뒤의 전체 판이 들어와 닫힘",
};

export function UnreadableRows({
  packId,
  refreshKey,
  mayAcknowledge,
}: {
  packId: string;
  // 판을 올리거나 격리된 행을 판정하면 바뀌는 수. 바뀌면 다시 받는다.
  refreshKey: number;
  mayAcknowledge: boolean;
}) {
  const timeZone = useContext(SessionContext)?.timeZone;
  const [list, setList] = useState<List>({ kind: "loading" });
  const [pendingOnly, setPendingOnly] = useState(true);
  const [note, setNote] = useState("");
  const [done, setDone] = useState<Done>({ kind: "idle" });
  const [offset, setOffset] = useState(0);
  const latestRequest = useRef(0);

  const load = useCallback(async () => {
    // 가장 나중에 보낸 요청의 답만 쓴다.
    const request = ++latestRequest.current;
    setList({ kind: "loading" });
    try {
      const { data, error, response } = await api.GET("/api/v1/unreadable-rows", {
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
    // 확인해 줄어든 목록의 끝을 지나 있으면 앞 쪽으로 돌아간다.
    if (list.kind === "loaded" && list.rows.length === 0 && list.total > 0 && list.offset > 0) {
      setOffset(Math.max(0, list.offset - list.limit));
    }
  }, [list]);

  async function acknowledge(row: UnreadableRow) {
    setDone({ kind: "running", id: row.id });
    try {
      const { data, error, response } = await api.POST("/api/v1/unreadable-row-acknowledgements", {
        body: { unreadableRowId: row.id, ...(note.trim() === "" ? {} : { note }) },
      });
      if (data) {
        setNote("");
        setDone({ kind: "done", message: `${data.inputSourceLabel} ${data.editionNo}판의 ${data.rowNo}행을 확인했습니다. 행은 들어오지 않았습니다.` });
      } else {
        setDone({ kind: "failed", message: messageOf(error, response.status) });
      }
    } catch {
      setDone({ kind: "failed", message: CONNECTION_FAILED });
    }
    // 되었든 안 되었든 지금의 목록을 다시 받는다 (다른 사람이 먼저 확인했거나 새 판이 들어왔을 수 있다).
    void load();
  }

  const busy = done.kind === "running";

  return (
    <div data-testid="unreadable-rows">
      <h3>읽지 못한 행</h3>
      <p>
        판에 담겨 왔지만 읽지 못해 넣지 않은 행입니다 (키가 비었다, 값의 형식이 틀렸다, 키가 겹친다 따위). 격리된 행과 달리 승인해 넣을
        수 없습니다: 원본을 고쳐 다음 판에 담아 올립니다. 같은 입력 자료에 새 전체 판이 들어오면 앞 판의 확인하지 않은 행은 닫힙니다.
        고칠 것이 아니면 확인으로 닫습니다.
      </p>
      <p>
        <label>
          <input
            type="checkbox"
            checked={pendingOnly}
            onChange={(event) => {
              setOffset(0);
              setPendingOnly(event.target.checked);
            }}
          />{" "}
          확인을 기다리는 행만 보기
        </label>
      </p>
      {mayAcknowledge && (
        <p>
          <label>
            확인의 사유 <small>(없어도 됩니다)</small>{" "}
            <input value={note} maxLength={1000} size={40} onChange={(event) => setNote(event.target.value)} />
          </label>
        </p>
      )}
      {done.kind === "done" && (
        <p role="status" data-testid="unreadable-result">
          {done.message}
        </p>
      )}
      {done.kind === "failed" && (
        <p role="alert" data-testid="unreadable-result">
          {done.message}
        </p>
      )}
      {list.kind === "loading" && <p data-testid="unreadable-loading">읽지 못한 행을 불러오는 중입니다…</p>}
      {list.kind === "failed" && <p role="alert">{list.message}</p>}
      {list.kind === "loaded" && list.total === 0 && (
        <p data-testid="unreadable-empty">{pendingOnly ? "확인을 기다리는 읽지 못한 행이 없습니다." : "읽지 못한 행이 없습니다."}</p>
      )}
      {list.kind === "loaded" && list.rows.length > 0 && (
        <>
          <table>
            <caption>읽지 못한 행</caption>
            <thead>
              <tr>
                <th scope="col">입력 자료</th>
                <th scope="col">판</th>
                <th scope="col">행</th>
                <th scope="col">읽지 못한 까닭</th>
                <th scope="col">상태</th>
                {mayAcknowledge && <th scope="col">확인</th>}
              </tr>
            </thead>
            <tbody>
              {list.rows.map((row) => (
                <tr key={row.id} data-unreadable-id={row.id} data-status={row.status}>
                  <td>{row.inputSourceLabel}</td>
                  <td>
                    {row.editionNo}판 <small>(적용일 {row.effectiveDate})</small>
                  </td>
                  <td>{row.rowNo}</td>
                  <td>
                    {/* 문구는 서버가 준 것이다: 그 판의 알림과 같다. */}
                    {row.reasons.map((reason, index) => (
                      <div key={index} data-reason-code={reason.code}>
                        {reason.message}
                      </div>
                    ))}
                  </td>
                  <td>
                    <Badge value={row.status}>{STATUS_LABEL[row.status] ?? row.status}</Badge>
                    {row.acknowledgedBy !== null && row.acknowledgedAt !== null && (
                      <small>
                        {" "}
                        {row.acknowledgedBy}, {formatInstant(row.acknowledgedAt, timeZone)}
                        {row.note !== null && `: ${row.note}`}
                      </small>
                    )}
                  </td>
                  {mayAcknowledge && (
                    <td>
                      {row.canAcknowledge && (
                        <button type="button" disabled={busy} onClick={() => void acknowledge(row)}>
                          확인
                        </button>
                      )}
                    </td>
                  )}
                </tr>
              ))}
            </tbody>
          </table>
          <Pager total={list.total} offset={list.offset} limit={list.limit} shown={list.rows.length} onMove={setOffset} disabled={busy} />
        </>
      )}
    </div>
  );
}
