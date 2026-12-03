import { Fragment, useCallback, useEffect, useRef, useState, useContext } from "react";
import { Link } from "react-router";
import { type Action, type ActionGroupList, api } from "../api/client";
import { CONNECTION_FAILED, isProblem, messageOf } from "../api/problem";
import { EntityName } from "./EntityName";
import { Pager } from "./Pager";
import { Badge } from "../Badge";
import { can } from "../roles";
import { SessionContext } from "../session";

// 조치를 묶어 보기 (카드 B-29, D2 AD-457). 같은 변동과 같은 규칙에서 나온 조치를 한 줄로 보이고, 묶음의 대기인 조치를
// 한 번에 확정하거나 확정인 조치를 한 번에 완료한다. 서버의 listActionGroups, listActions, decideActions 를 쓴다.
//
// 이 화면은 계산하지 않는다.
// - 무엇이 한 묶음이고 몇 건인지, 상태마다 몇 건인지, 어떤 순서인지는 서버가 정한다.
// - 한 번에 바꿀 때는 지금 서버가 주는 그 묶음의 조치와 그 바뀐 횟수를 받아 그대로 보낸다. 하나라도 안 되면 서버가
//   아무것도 바꾸지 않고 안 된 조치를 알린다. 화면은 그 문구를 보이고 묶음을 다시 받는다.

type Group = ActionGroupList["groups"][number];

type BulkKind = "CONFIRM" | "COMPLETE";

// 한 번에 하는 일과, 그 일을 할 조치의 상태.
const BULK: Record<BulkKind, { from: Action["status"]; fromLabel: string; label: string }> = {
  CONFIRM: { from: "PENDING", fromLabel: "대기", label: "확정" },
  COMPLETE: { from: "CONFIRMED", fromLabel: "확정", label: "완료" },
};

const STATUS_LABEL: Record<string, string> = {
  PENDING: "대기",
  CONFIRMED: "확정",
  DONE: "완료",
  ON_HOLD: "보류",
  REJECTED: "반려",
  WITHDRAWN: "철회",
};

// 서버가 한 번에 받는 조치의 수 (규격의 ActionBulkDecisionRequest.items).
const MAX_BULK = 500;
// 한 번에 받는 목록의 가장 큰 크기 (규격의 Limit).
const PAGE = 200;

type View =
  | { kind: "loading" }
  | { kind: "loaded"; list: ActionGroupList }
  | { kind: "failed"; message: string };

type Filters = {
  packId: string;
  status: Action["status"] | null;
  changeEventId: string | null;
  assignee: { assignee?: string; unassigned?: boolean };
  offset: string | null;
};

function keyOf(group: Group) {
  return `${group.changeEventId}\n${group.ruleNo}`;
}

function countOf(group: Group, status: string) {
  return group.counts.find((count) => count.status === status)?.count ?? 0;
}

export function ActionGroups({ filters, onMove }: { filters: Filters; onMove: (offset: number) => void }) {
  const mayDecide = can(useContext(SessionContext), "ACTION_DECIDE");
  const { packId, status, changeEventId, assignee, offset } = filters;
  const [view, setView] = useState<View>({ kind: "loading" });
  const [opened, setOpened] = useState<string[]>([]);
  // 한 번에 바꾸기 전에 한 번 더 묻는 묶음과 일.
  const [asking, setAsking] = useState<{ key: string; kind: BulkKind } | null>(null);
  const [working, setWorking] = useState(false);
  const [result, setResult] = useState<{ key: string; ok: boolean; message: string; details: string[] } | null>(null);
  const latest = useRef(0);

  const load = useCallback(
    async () => {
      const request = ++latest.current;
      setView({ kind: "loading" });
      try {
        const { data, error, response } = await api.GET("/api/v1/action-groups", {
          params: {
            query: {
              packId,
              ...(status ? { status } : {}),
              ...(changeEventId ? { changeEventId } : {}),
              ...assignee,
              ...(offset ? { offset: offset as unknown as number } : {}),
            },
          },
        });
        if (request !== latest.current) {
          return;
        }
        setView(data ? { kind: "loaded", list: data } : { kind: "failed", message: messageOf(error, response.status) });
      } catch {
        if (request === latest.current) {
          setView({ kind: "failed", message: CONNECTION_FAILED });
        }
      }
    },
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [packId, status, changeEventId, assignee.assignee, assignee.unassigned, offset],
  );

  useEffect(() => {
    void load();
  }, [load]);

  async function decideAll(group: Group, kind: BulkKind, asked: number) {
    const key = keyOf(group);
    setWorking(true);
    setResult(null);
    try {
      // 그 묶음에서 이 일을 할 조치를 지금 서버에서 받는다. 거르는 것은 묶음을 볼 때와 같다: 보이는 수가 바꿀 수다.
      const items: { actionId: string; expectedRevision: number }[] = [];
      let total = 0;
      for (let from = 0; items.length < MAX_BULK; from += PAGE) {
        const { data, error, response } = await api.GET("/api/v1/actions", {
          params: {
            query: {
              packId,
              status: BULK[kind].from,
              changeEventId: group.changeEventId,
              ruleNo: group.ruleNo,
              ...assignee,
              offset: from,
              limit: PAGE,
            },
          },
        });
        if (!data) {
          setResult({ key, ok: false, message: messageOf(error, response.status), details: [] });
          return;
        }
        total = data.total;
        for (const action of data.actions) {
          if (items.length < MAX_BULK) {
            items.push({ actionId: action.id, expectedRevision: action.revision });
          }
        }
        if (data.actions.length === 0 || from + data.actions.length >= data.total) {
          break;
        }
      }
      if (total !== asked) {
        // 물은 수는 묶음을 받았을 때의 것이다. 그 사이 조치가 바뀌어 수가 달라졌으면 보내지 않는다: 사용자가 본 적
        // 없는 조치를 바꾸지 않는다. 묶음을 다시 받아 지금의 수로 다시 묻게 한다.
        setResult({
          key,
          ok: false,
          message:
            `${BULK[kind].fromLabel} 상태의 조치가 보신 뒤에 ${asked}건에서 ${total}건으로 바뀌었습니다. 아무것도 바꾸지` +
            " 않았습니다. 묶음을 다시 받았습니다. 지금의 수를 확인하고 다시 누르세요.",
          details: [],
        });
        void load();
        return;
      }
      const { data, error, response } = await api.POST("/api/v1/action-bulk-decisions", {
        body: { decision: kind, items },
      });
      if (data) {
        const left = total - data.changed;
        setResult({
          key,
          ok: true,
          message:
            `조치 ${data.changed}건을 ${BULK[kind].label}했습니다.` +
            (left > 0 ? ` 한 번에 ${MAX_BULK}건까지 합니다. 남은 ${left}건은 다시 누르세요.` : ""),
          details: [],
        });
      } else {
        // 하나라도 안 되면 서버가 아무것도 바꾸지 않는다. 안 된 조치의 까닭을 서버가 준 문구로 보인다.
        const refusals =
          response.status === 409 && isProblem(error)
            ? ((error as { refusals?: { detail: string }[] }).refusals ?? []).map((refusal) => refusal.detail)
            : [];
        setResult({
          key,
          ok: false,
          message:
            isProblem(error) && error.code === "INVALID_ITEMS"
              ? // 조치를 나눠 받는 사이에 목록이 움직여 같은 조치가 두 번 들었다. 아무것도 바뀌지 않았다.
                "조치를 받는 사이에 묶음이 바뀌었습니다. 아무것도 바꾸지 않았습니다. 묶음을 다시 받았습니다. 다시 누르세요."
              : messageOf(error, response.status),
          details: refusals,
        });
      }
      void load();
    } catch {
      setResult({ key, ok: false, message: CONNECTION_FAILED, details: [] });
    } finally {
      setWorking(false);
      setAsking(null);
    }
  }

  if (view.kind === "loading") {
    return <p role="status">조치의 묶음을 불러오는 중입니다…</p>;
  }
  if (view.kind === "failed") {
    return (
      <p role="alert">
        {view.message}{" "}
        <button type="button" onClick={() => void load()}>
          다시 불러오기
        </button>
      </p>
    );
  }
  const list = view.list;
  return (
    <>
      <p>
        묶음 <span data-testid="group-total">{list.total}개</span>. 같은 변동과 같은 규칙에서 나온 조치를 한 줄로 묶었습니다.
        조치 하나하나는 그대로입니다.
      </p>
      {result && (
        <div role={result.ok ? "status" : "alert"} data-testid="bulk-result">
          <p>{result.message}</p>
          {result.details.length > 0 && (
            <ul>
              {result.details.slice(0, 10).map((detail) => (
                <li key={detail}>{detail}</li>
              ))}
              {result.details.length > 10 && <li>그 밖에 {result.details.length - 10}건이 더 있습니다.</li>}
            </ul>
          )}
        </div>
      )}
      {list.total > 0 && (
        <Pager total={list.total} offset={list.offset} limit={list.limit} shown={list.groups.length} onMove={onMove} />
      )}
      {list.groups.length === 0 ? (
        <p role="status">{list.total === 0 ? "해당하는 조치가 없습니다." : "이 자리에는 묶음이 없습니다. 앞쪽으로 가세요."}</p>
      ) : (
        <table>
          <caption>조치 묶음 목록</caption>
          <thead>
            <tr>
              <th scope="col">가장 이른 기한</th>
              <th scope="col">우선순위</th>
              <th scope="col">해야 할 일</th>
              <th scope="col">변동 이벤트</th>
              <th scope="col">조치 수</th>
              <th scope="col">상태별 수</th>
              <th scope="col">한 번에 하기</th>
              <th scope="col">묶음의 조치</th>
            </tr>
          </thead>
          <tbody>
            {list.groups.map((group) => {
              const key = keyOf(group);
              const isOpen = opened.includes(key);
              const isAsking = asking?.key === key;
              return [
                <tr key={key} data-group-rule={group.ruleNo} data-group-event={group.changeEventId}>
                  <td>
                    <time>{group.earliestDueDate}</time>
                    {group.latestDueDate !== group.earliestDueDate && (
                      <>
                        <br />
                        <small>
                          가장 늦은 기한 <time>{group.latestDueDate}</time>
                        </small>
                      </>
                    )}
                  </td>
                  <td>{group.priority}</td>
                  <td>
                    {group.actionText}
                    <br />
                    <small>
                      규칙 {group.ruleNo} {group.ruleLabel}
                    </small>
                  </td>
                  <td>
                    <Link to={`/impact?${new URLSearchParams({ changeEventId: group.changeEventId })}`}>
                      {group.changeEventId}
                    </Link>
                  </td>
                  <td data-testid="group-count">{group.total}건</td>
                  <td data-testid="group-statuses">
                    {group.counts.map((count, index) => (
                      <Fragment key={count.status}>
                        {index > 0 && ", "}
                        <Badge value={count.status}>
                          {STATUS_LABEL[count.status] ?? count.status} {count.count}
                        </Badge>
                      </Fragment>
                    ))}
                  </td>
                  <td>
                    {/* 묶음을 한 번에 바꾸는 단추는 조치 결정 권한이 있는 사람에게만 보인다 (카드 D-25). */}
                    {mayDecide && (Object.keys(BULK) as BulkKind[]).map((kind) => {
                      const count = countOf(group, BULK[kind].from);
                      if (count === 0) {
                        return null;
                      }
                      return isAsking && asking.kind === kind ? (
                        <span key={kind} data-testid="bulk-ask">
                          {BULK[kind].fromLabel} 상태의 조치 {count}건을 {BULK[kind].label}합니다.
                          {count > MAX_BULK && ` 한 번에 ${MAX_BULK}건까지 합니다: 이번에는 앞의 ${MAX_BULK}건입니다.`}
                          {kind === "COMPLETE" && " 완료는 되돌릴 수 없습니다."}{" "}
                          <button type="button" disabled={working} onClick={() => void decideAll(group, kind, count)}>
                            {BULK[kind].label}하기
                          </button>{" "}
                          <button type="button" disabled={working} onClick={() => setAsking(null)}>
                            그만두기
                          </button>
                        </span>
                      ) : (
                        <button
                          key={kind}
                          type="button"
                          disabled={working}
                          onClick={() => {
                            setResult(null);
                            setAsking({ key, kind });
                          }}
                        >
                          {BULK[kind].fromLabel} {count}건 {BULK[kind].label}
                        </button>
                      );
                    })}
                  </td>
                  <td>
                    <button
                      type="button"
                      aria-expanded={isOpen}
                      onClick={() =>
                        setOpened((current) => (isOpen ? current.filter((k) => k !== key) : [...current, key]))
                      }
                    >
                      {isOpen ? "조치 닫기" : "조치 보기"}
                    </button>
                  </td>
                </tr>,
                isOpen && (
                  <tr key={`${key}#members`}>
                    <td colSpan={8} data-members-of={group.ruleNo}>
                      <Members filters={filters} group={group} />
                    </td>
                  </tr>
                ),
              ];
            })}
          </tbody>
        </table>
      )}
    </>
  );
}

// 묶음에 든 조치. 서버가 준 순서 그대로, 한 쪽만 보인다. 근거와 이력, 조치마다의 일은 조치의 목록에서 한다.
function Members({ filters, group }: { filters: Filters; group: Group }) {
  const [view, setView] = useState<
    { kind: "loading" } | { kind: "loaded"; total: number; actions: Action[] } | { kind: "failed"; message: string }
  >({ kind: "loading" });

  const load = useCallback(
    async () => {
      setView({ kind: "loading" });
      try {
        const { data, error, response } = await api.GET("/api/v1/actions", {
          params: {
            query: {
              packId: filters.packId,
              ...(filters.status ? { status: filters.status } : {}),
              changeEventId: group.changeEventId,
              ruleNo: group.ruleNo,
              ...filters.assignee,
            },
          },
        });
        setView(
          data
            ? { kind: "loaded", total: data.total, actions: data.actions }
            : { kind: "failed", message: messageOf(error, response.status) },
        );
      } catch {
        setView({ kind: "failed", message: CONNECTION_FAILED });
      }
    },
    // 묶음의 수가 바뀌면 (한 번에 바꾼 뒤) 다시 받는다.
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [filters.packId, filters.status, filters.assignee.assignee, filters.assignee.unassigned, group.changeEventId, group.ruleNo, group.counts.map((c) => `${c.status}${c.count}`).join()],
  );

  useEffect(() => {
    void load();
  }, [load]);

  const listLink = `/actions?${new URLSearchParams({
    packId: filters.packId,
    status: filters.status ?? "ALL",
    changeEventId: group.changeEventId,
    ruleNo: group.ruleNo,
  })}`;

  if (view.kind === "loading") {
    return <p role="status">묶음의 조치를 불러오는 중입니다…</p>;
  }
  if (view.kind === "failed") {
    return (
      <p role="alert">
        {view.message}{" "}
        <button type="button" onClick={() => void load()}>
          다시 불러오기
        </button>
      </p>
    );
  }
  return (
    <section aria-label="묶음의 조치">
      <p>
        이 묶음의 조치 {view.total}건{view.actions.length < view.total && ` 가운데 앞의 ${view.actions.length}건`}.{" "}
        <Link to={listLink}>조치의 목록에서 보기 (근거와 이력, 조치마다 바꾸기)</Link>
      </p>
      <table>
        <caption>묶음의 조치</caption>
        <thead>
          <tr>
            <th scope="col">기한</th>
            <th scope="col">대상</th>
            <th scope="col">상태</th>
            <th scope="col">담당자</th>
          </tr>
        </thead>
        <tbody>
          {view.actions.map((action) => (
            <tr key={action.id} data-member-id={action.id}>
              <td>
                <time>{action.dueDate}</time>
              </td>
              <td>
                <EntityName entity={action.target} />
              </td>
              <td data-testid="member-status">
                <Badge value={action.status}>{STATUS_LABEL[action.status] ?? action.status}</Badge>
              </td>
              <td>{action.assignee ?? "미배정"}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </section>
  );
}
