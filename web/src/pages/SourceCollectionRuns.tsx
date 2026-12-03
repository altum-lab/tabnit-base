import { useContext, useEffect, useRef, useState } from "react";
import { api } from "../api/client";
import type { components } from "../api/schema";
import { CONNECTION_FAILED, messageOf } from "../api/problem";
import { Pager } from "./Pager";
import { SessionContext } from "../session";
import { formatInstant } from "../time";

// 소스 하나의 수집의 이력 (카드 C-26, D7 "수집의 예약과 증분", D2 AD-499). 서버의 listSourceCollectionRuns 의 값을 그대로
// 보여 준다: 때, 누가 돌렸는지, 결과, 읽은 행의 수, 증분 건수, 생긴 변동의 수. 수는 서버가 준 것이고 차례도 서버가 준
// 그대로다 (새것부터). "다음 날로 미룸"은 그 날 이미 넣은 행이 다시 바뀌어 다음 날의 수집으로 미룬 행의 수다 (서버가 준다).
// 이 칸은 수집을 돌리지 않는다.

type Run = components["schemas"]["SourceCollectionRun"];

type View =
  | { kind: "loading" }
  | { kind: "loaded"; total: number; offset: number; limit: number; runs: Run[] }
  | { kind: "failed"; message: string };

const OUTCOMES: Record<Run["outcome"], string> = {
  ACCEPTED: "판이 생김",
  UNCHANGED: "바뀐 것 없음",
  REJECTED: "판으로 받아들이지 않음",
  FAILED: "읽어 오지 못함",
  SKIPPED: "다른 수집이 돌고 있어 건너뜀",
};

const MODES: Record<string, string> = { FULL: "전체 판", INCREMENT: "바뀐 것만 (변경 묶음)" };

type Props = { sourceId: string; sourceName: string };

export function SourceCollectionRuns({ sourceId, sourceName }: Props) {
  const session = useContext(SessionContext);
  const [view, setView] = useState<View>({ kind: "loading" });
  const [offset, setOffset] = useState(0);
  const latest = useRef(0);

  async function load() {
    const turn = ++latest.current;
    setView({ kind: "loading" });
    try {
      const { data, error, response } = await api.GET("/api/v1/source-collection-runs", {
        params: { query: { sourceId, offset } },
      });
      if (turn !== latest.current) {
        return;
      }
      setView(
        data
          ? { kind: "loaded", total: data.total, offset: data.offset, limit: data.limit, runs: data.runs }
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
  }, [sourceId, offset]);

  const title = `runs-title-${sourceId}`;
  return (
    <section aria-labelledby={title} data-testid="source-runs">
      <h3 id={title}>{sourceName} 의 수집 이력</h3>
      {view.kind === "loading" && <p role="status">수집의 이력을 불러오는 중입니다…</p>}
      {view.kind === "failed" && (
        <p role="alert">
          {view.message}{" "}
          <button type="button" onClick={() => void load()}>
            다시 불러오기
          </button>
        </p>
      )}
      {view.kind === "loaded" && view.total === 0 && (
        <p data-testid="source-runs-empty">이 소스에서 수집한 적이 없습니다. 예약한 때가 되거나 읽어 오면 여기에 남습니다.</p>
      )}
      {view.kind === "loaded" && view.total > 0 && (
        <>
          {(view.offset > 0 || view.total > view.runs.length) && (
            <Pager total={view.total} offset={view.offset} limit={view.limit} shown={view.runs.length} onMove={setOffset} />
          )}
          <table aria-labelledby={title}>
            <thead>
              <tr>
                <th scope="col">차례</th>
                <th scope="col">수집한 때</th>
                <th scope="col">누가</th>
                <th scope="col">결과</th>
                <th scope="col">넣은 법</th>
                <th scope="col">읽은 행</th>
                <th scope="col">증분 건수</th>
                <th scope="col">다음 날로 미룸</th>
                <th scope="col">생긴 변동</th>
              </tr>
            </thead>
            <tbody>
              {view.runs.map((run) => (
                <tr key={run.seq} data-run-seq={run.seq}>
                  <td>{run.seq}</td>
                  <td>
                    <time dateTime={run.startedAt}>{formatInstant(run.startedAt, session?.timeZone)}</time>
                  </td>
                  <td data-testid="run-actor">{run.trigger === "SCHEDULED" ? "예약" : run.actor}</td>
                  <td data-testid="run-outcome">
                    {OUTCOMES[run.outcome]}
                    {run.reasonCode !== null && (
                      <>
                        {" "}
                        <small>
                          (<code>{run.reasonCode}</code>)
                        </small>
                      </>
                    )}
                  </td>
                  <td>{run.mode === null ? "읽기 전에 끝남" : (MODES[run.mode] ?? run.mode)}</td>
                  <td>{run.rowCount ?? "—"}</td>
                  <td data-testid="run-increment">{run.incrementCount ?? "—"}</td>
                  <td data-testid="run-deferred">{run.deferredCount ?? "—"}</td>
                  <td>{run.changeCount ?? "—"}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </>
      )}
    </section>
  );
}
