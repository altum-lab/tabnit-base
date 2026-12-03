import { useCallback, useContext, useEffect, useRef, useState } from "react";
import { Link, useSearchParams } from "react-router";
import { api, type ChangeEventList, type EditionList, type PackList } from "../api/client";
import { CONNECTION_FAILED, messageOf } from "../api/problem";
import { Badge } from "../Badge";
import { forgetPack, recallPack } from "../lastPack";
import { SessionContext } from "../session";
import { formatInstant } from "../time";
import { EntityName } from "./EntityName";

// 대시보드 (카드 D-30). 고른 Pack 의 흐름 (변동 → 영향 → 조치 → 확정)을 수로 보이고, 최근의 변동과 판을 보인다.
//
// 이 화면은 세지 않는다: 수는 서버의 목록 API 가 답한 전체 수 (total) 그대로다 (D7 2절 "나눠 주기").
// 새 API 는 없다. 변동 이벤트의 목록, 조치의 목록, 판의 목록을 조건을 달리해 묻는다. 수를 누르면 그 조건의 화면으로 간다.
// Pack 은 주소에 남긴다 (packId): 새로 고쳐도, 주소를 남에게 줘도 같은 Pack 이다.

const KINDS: Record<string, string> = { ADDED: "추가", CHANGED: "변경", REMOVED: "삭제" };
const EVENT_STATUS: Record<string, string> = { PENDING: "대기", PROCESSED: "처리됨", FAILED: "실패", WITHDRAWN: "철회됨" };
// 최근의 것으로 보이는 줄의 수. 서버에 이만큼만 달라고 한다.
const RECENT = 5;

type Packs = { kind: "loading" } | { kind: "loaded"; packs: PackList["packs"] } | { kind: "failed"; message: string };

type Numbers = {
  changeEvents: number;
  processed: number;
  failed: number;
  waiting: number;
  actionsPending: number;
  actionsConfirmed: number;
  actionsDone: number;
  editions: number;
};

type View =
  | { kind: "loading" }
  | { kind: "loaded"; numbers: Numbers; recent: ChangeEventList["changes"]; editions: EditionList["editions"] }
  | { kind: "failed"; message: string };

// 응답 하나가 실패했다는 것을 문구와 함께 던진다. 받는 쪽이 그 문구를 화면에 보인다.
class Failed extends Error {}

export function DashboardPage() {
  const session = useContext(SessionContext);
  const timeZone = session?.timeZone;
  const loginId = session?.loginId;
  const [params, setParams] = useSearchParams();
  const packId = params.get("packId") ?? "";
  const [packs, setPacks] = useState<Packs>({ kind: "loading" });
  const [view, setView] = useState<View>({ kind: "loading" });
  const latest = useRef(0);

  const loadPacks = useCallback(async () => {
    setPacks({ kind: "loading" });
    try {
      const { data, error, response } = await api.GET("/api/v1/packs");
      setPacks(data ? { kind: "loaded", packs: data.packs } : { kind: "failed", message: messageOf(error, response.status) });
    } catch {
      setPacks({ kind: "failed", message: CONNECTION_FAILED });
    }
  }, []);

  useEffect(() => {
    void loadPacks();
  }, [loadPacks]);

  // 주소에 Pack 이 없으면 마지막에 본 Pack 으로 연다 (카드 D-32). 서버가 준 목록에 있는 Pack 일 때만이다.
  useEffect(() => {
    if (packId || packs.kind !== "loaded" || !loginId) {
      return;
    }
    const last = recallPack(loginId);
    if (last && packs.packs.some((pack) => pack.packId === last)) {
      setParams({ packId: last }, { replace: true });
    }
  }, [packId, packs, loginId, setParams]);

  const load = useCallback(async () => {
    if (!packId) {
      return;
    }
    // 가장 나중에 보낸 요청의 답만 쓴다.
    const request = ++latest.current;
    setView({ kind: "loading" });
    const events = async (status: "PROCESSED" | "FAILED" | "PENDING" | null, limit: number) => {
      const { data, error, response } = await api.GET("/api/v1/change-events", {
        params: { query: { packId, limit, ...(status ? { status } : {}) } },
      });
      if (!data) {
        throw new Failed(messageOf(error, response.status));
      }
      return data;
    };
    const actions = async (status: "PENDING" | "CONFIRMED" | "DONE") => {
      const { data, error, response } = await api.GET("/api/v1/actions", { params: { query: { packId, status, limit: 1 } } });
      if (!data) {
        throw new Failed(messageOf(error, response.status));
      }
      return data.total;
    };
    const received = async () => {
      const { data, error, response } = await api.GET("/api/v1/editions", { params: { query: { packId, limit: RECENT } } });
      if (!data) {
        throw new Failed(messageOf(error, response.status));
      }
      return data;
    };
    try {
      const [all, processed, failed, waiting, pending, confirmed, done, editions] = await Promise.all([
        events(null, RECENT),
        events("PROCESSED", 1),
        events("FAILED", 1),
        events("PENDING", 1),
        actions("PENDING"),
        actions("CONFIRMED"),
        actions("DONE"),
        received(),
      ]);
      if (request !== latest.current) {
        return;
      }
      setView({
        kind: "loaded",
        numbers: {
          changeEvents: all.total,
          processed: processed.total,
          failed: failed.total,
          waiting: waiting.total,
          actionsPending: pending,
          actionsConfirmed: confirmed,
          actionsDone: done,
          editions: editions.total,
        },
        recent: all.changes,
        editions: editions.editions,
      });
    } catch (problem) {
      if (request === latest.current) {
        setView({ kind: "failed", message: problem instanceof Failed ? problem.message : CONNECTION_FAILED });
      }
    }
  }, [packId]);

  useEffect(() => {
    void load();
  }, [load]);

  const to = (path: string, extra: Record<string, string> = {}) => `${path}?${new URLSearchParams({ packId, ...extra })}`;

  return (
    <section aria-labelledby="dashboard-title">
      <h1 id="dashboard-title">대시보드</h1>
      <p>고른 Pack 의 변동이 영향 범위와 조치를 거쳐 확정되기까지를 수로 봅니다. 수를 누르면 그 목록으로 갑니다.</p>

      {packs.kind === "loading" && <p role="status">Pack 의 목록을 불러오는 중입니다…</p>}
      {packs.kind === "failed" && (
        <p role="alert">
          {packs.message}{" "}
          <button type="button" onClick={() => void loadPacks()}>
            다시 불러오기
          </button>
        </p>
      )}
      {packs.kind === "loaded" && packs.packs.length === 0 && (
        <p role="status">적재된 Pack 이 없습니다. Pack 을 먼저 적재한 뒤 다시 여세요.</p>
      )}
      {packs.kind === "loaded" && packs.packs.length > 0 && (
        <form onSubmit={(event) => event.preventDefault()}>
          <p>
            <label htmlFor="dashboard-pack">Pack</label>{" "}
            <select id="dashboard-pack" value={packId} onChange={(event) => {
                // 고르지 않음으로 돌리면 기억한 것도 지운다: 그러지 않으면 곧바로 그 Pack 으로 되돌아간다.
                if (!event.target.value && loginId) {
                  forgetPack(loginId);
                }
                setParams(event.target.value ? { packId: event.target.value } : {});
              }}>
              <option value="">Pack 을 고르세요</option>
              {packs.packs.map((pack) => (
                <option key={pack.packId} value={pack.packId}>
                  {pack.label} ({pack.packId})
                </option>
              ))}
            </select>{" "}
            {packId && (
              <button type="button" onClick={() => void load()}>
                다시 불러오기
              </button>
            )}
          </p>
        </form>
      )}

      {!packId && packs.kind === "loaded" && packs.packs.length > 0 && (
        <p role="status" data-testid="dashboard-guide">
          Pack 을 고르면 그 Pack 의 변동과 조치의 수가 나옵니다.
        </p>
      )}

      {packId && view.kind === "loading" && <p role="status">수를 불러오는 중입니다…</p>}
      {packId && view.kind === "failed" && <p role="alert">{view.message}</p>}

      {packId && view.kind === "loaded" && (
        <>
          <ol className="pipeline" aria-label="변동에서 확정까지">
            <li>
              <Link to={to("/changes")} className="stat">
                <span className="stat-step">1 변동 감지</span>
                <strong data-testid="stat-change-events">{view.numbers.changeEvents}</strong>
                <span className="stat-name">변동 이벤트</span>
                <small>
                  받은 판 <span data-testid="stat-editions">{view.numbers.editions}</span>
                </small>
              </Link>
            </li>
            <li>
              <Link to={to("/changes")} className="stat">
                <span className="stat-step">2 영향 범위</span>
                <strong data-testid="stat-processed">{view.numbers.processed}</strong>
                <span className="stat-name">처리된 변동</span>
                <small>
                  실패 <span data-testid="stat-failed">{view.numbers.failed}</span> · 대기{" "}
                  <span data-testid="stat-waiting">{view.numbers.waiting}</span>
                </small>
              </Link>
            </li>
            <li>
              <Link to={to("/actions", { status: "PENDING" })} className="stat" data-tone={view.numbers.actionsPending > 0 ? "warn" : undefined}>
                <span className="stat-step">3 조치</span>
                <strong data-testid="stat-actions-pending">{view.numbers.actionsPending}</strong>
                <span className="stat-name">대기 조치</span>
                <small>확정을 기다립니다</small>
              </Link>
            </li>
            <li>
              <Link to={to("/actions", { status: "CONFIRMED" })} className="stat">
                <span className="stat-step">4 확정</span>
                <strong data-testid="stat-actions-confirmed">{view.numbers.actionsConfirmed}</strong>
                <span className="stat-name">확정한 조치</span>
                <small>
                  완료 <span data-testid="stat-actions-done">{view.numbers.actionsDone}</span>
                </small>
              </Link>
            </li>
          </ol>

          {view.numbers.failed > 0 && (
            <p role="alert">
              처리에 실패한 변동이 {view.numbers.failed}건 있습니다. 조치가 만들어지지 않았습니다.{" "}
              <Link to={to("/changes")}>변동 감지에서 까닭을 봅니다</Link>
            </p>
          )}

          <section aria-labelledby="dashboard-recent-title">
            <h2 id="dashboard-recent-title">최근의 변동 이벤트</h2>
            {view.recent.length === 0 ? (
              <p role="status">이 Pack 에는 변동 이벤트가 없습니다. 둘째 판부터 변동이 생깁니다.</p>
            ) : (
              <table>
                <caption className="same-as-heading">최근의 변동 이벤트</caption>
                <thead>
                  <tr>
                    <th scope="col">판</th>
                    <th scope="col">종류</th>
                    <th scope="col">주 개체</th>
                    <th scope="col">상태</th>
                    <th scope="col">조치</th>
                    <th scope="col">영향 범위</th>
                  </tr>
                </thead>
                <tbody>
                  {view.recent.map((change) => (
                    <tr key={change.changeEventId} data-change-event-id={change.changeEventId}>
                      <td>
                        {change.inputSourceLabel} {change.editionNo}번째 판 <small>(적용일 {change.effectiveDate})</small>
                      </td>
                      <td>
                        <Badge value={change.kind}>{KINDS[change.kind] ?? change.kind}</Badge>
                      </td>
                      <td>
                        <EntityName entity={change.primaryEntity} />
                      </td>
                      <td>
                        <Badge value={change.status}>{EVENT_STATUS[change.status] ?? change.status}</Badge>
                      </td>
                      <td>
                        {change.actionCount > 0 ? (
                          <Link to={to("/actions", { status: "ALL", changeEventId: change.changeEventId })}>{change.actionCount}건</Link>
                        ) : (
                          "0건"
                        )}
                      </td>
                      <td>
                        {change.impactTargetCount === null ? (
                          "없음"
                        ) : (
                          <Link to={`/impact?${new URLSearchParams({ changeEventId: change.changeEventId })}`}>
                            대상 {change.impactTargetCount}
                          </Link>
                        )}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            )}
            <p>
              <Link to={to("/changes")}>변동 이벤트 모두 보기</Link>
            </p>
          </section>

          <section aria-labelledby="dashboard-editions-title">
            <h2 id="dashboard-editions-title">최근에 받은 판</h2>
            {view.editions.length === 0 ? (
              <p role="status">이 Pack 에 받은 판이 없습니다. 변동 감지에서 파일을 올리세요.</p>
            ) : (
              <table>
                <caption className="same-as-heading">최근에 받은 판</caption>
                <thead>
                  <tr>
                    <th scope="col">받은 때</th>
                    <th scope="col">입력 자료</th>
                    <th scope="col">판</th>
                    <th scope="col">적용일</th>
                    <th scope="col">항목</th>
                    <th scope="col">바뀐 항목</th>
                  </tr>
                </thead>
                <tbody>
                  {view.editions.map((edition) => (
                    <tr key={edition.editionId}>
                      <td>
                        <time dateTime={edition.receivedAt}>{formatInstant(edition.receivedAt, timeZone)}</time>
                      </td>
                      <td>{edition.inputSourceLabel}</td>
                      <td>{edition.editionNo}판</td>
                      <td>
                        <time dateTime={edition.effectiveDate}>{edition.effectiveDate}</time>
                      </td>
                      <td>{edition.itemCount}</td>
                      <td>{edition.changeCount}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            )}
          </section>
        </>
      )}
    </section>
  );
}
