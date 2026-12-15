import { useCallback, useContext, useEffect, useRef, useState } from "react";
import { Link } from "react-router";
import { api, type NotificationList } from "../api/client";
import { CONNECTION_FAILED, messageOf } from "../api/problem";
import { SessionContext } from "../session";
import { formatInstant } from "../time";
import { Pager } from "./Pager";
import { Badge } from "../Badge";
import { announceFocus } from "../Assistant";

// 수신함 화면 (카드 B-28, D7 7절 "수신함", D2 AD-455). 로그인한 사람이 받은 알림을 본다.
// 서버의 listNotifications (docs/api/openapi.yaml) 의 값을 그대로 보여 준다.
//
// 이 화면은 계산하지 않는다.
// - 알림을 거르거나 다시 정렬하거나 세지 않는다. 줄과 순서(가장 최근 것부터), 전체 수, 안 읽은 수는 서버가 준 것이다.
// - 누구의 알림인지는 서버가 로그인한 사람으로 정한다. 화면은 받는 사람을 보내지 않는다.
// - 보는 것으로 읽음이 되지 않는다: 읽음으로 표시하는 단추를 눌러야 한다.
// - 메일은 실제로 보내지 않는다. 알림의 제목과 본문이 메일로 보낼 내용이고, 서버가 보내지 않았다고 (NOT_SENT) 또는
//   모의로 보냈다고 (MOCK_SENT, 설치 설정으로 모의 발송을 켠 동안. D2 AD-508) 알려 준다. 화면은 그 값을 옮겨 적는다.

// 안 읽은 수가 바뀌었다고 위 띠에 알린다. 위 띠는 이 일을 받으면 서버에 다시 묻는다.
export const INBOX_CHANGED = "tabnit:inbox-changed";

const KIND_LABEL: Record<NotificationList["notifications"][number]["kind"], string> = {
  ASSIGNED: "배정",
  UNASSIGNED: "담당자 바뀜",
  CONFIRMED: "확정",
  DONE: "완료",
  ON_HOLD: "보류",
  REJECTED: "반려",
  WITHDRAWN: "철회",
  RESTORED: "되살아남",
  CHANGE_DETECTED: "변동 감지",
};

type View = { kind: "loading" } | { kind: "loaded"; list: NotificationList } | { kind: "failed"; message: string };

export function InboxPage() {
  const timeZone = useContext(SessionContext)?.timeZone;
  const [unreadOnly, setUnreadOnly] = useState(false);
  const [offset, setOffset] = useState(0);
  const [view, setView] = useState<View>({ kind: "loading" });
  const [opened, setOpened] = useState<number[]>([]);
  const [refused, setRefused] = useState<string | null>(null);
  const latest = useRef(0);
  // AI 도우미에게 내용을 열어 둔 알림을 알린다. "이 알림"이 그것이다: 여럿을 열었으면 마지막에 연 것, 모두 접으면 없다.
  // 지금 화면에 보이는 알림 가운데에서만 고른다: 쪽을 옮기거나 걸러서 보이지 않게 된 알림은 "이 알림"이 아니다.
  useEffect(() => {
    const shown = view.kind === "loaded" ? view.list.notifications.map((item) => item.id) : [];
    const visible = opened.filter((id) => shown.includes(id));
    announceFocus(visible.length > 0 ? String(visible[visible.length - 1]) : null);
  }, [opened, view]);

  const load = useCallback(async (onlyUnread: boolean, from: number) => {
    const turn = ++latest.current;
    setView({ kind: "loading" });
    try {
      const { data, error, response } = await api.GET("/api/v1/notifications", {
        params: { query: { ...(onlyUnread ? { unreadOnly: true } : {}), offset: from } },
      });
      if (turn !== latest.current) {
        return;
      }
      if (data && data.notifications.length === 0 && data.total > 0 && from > 0) {
        // 읽음으로 표시해 이 쪽이 비었다 (안 읽은 것만 볼 때). 빈 표를 보이지 않고 앞쪽으로 옮긴다.
        setOffset(Math.max(0, from - data.limit));
        return;
      }
      setView(data ? { kind: "loaded", list: data } : { kind: "failed", message: messageOf(error, response.status) });
    } catch {
      if (turn === latest.current) {
        setView({ kind: "failed", message: CONNECTION_FAILED });
      }
    }
  }, []);

  useEffect(() => {
    void load(unreadOnly, offset);
  }, [load, unreadOnly, offset]);

  async function markRead(body: { ids: number[] } | { all: true }) {
    setRefused(null);
    try {
      const { data, error, response } = await api.POST("/api/v1/notification-reads", { body });
      if (!data) {
        setRefused(messageOf(error, response.status));
        return;
      }
      // 위 띠의 안 읽은 수와 이 목록을 서버의 지금 것으로 고친다.
      window.dispatchEvent(new Event(INBOX_CHANGED));
      await load(unreadOnly, offset);
    } catch {
      setRefused(CONNECTION_FAILED);
    }
  }

  return (
    <section aria-labelledby="inbox-title">
      <h1 id="inbox-title">수신함</h1>
      <p>
        내가 담당자인 조치가 배정되거나, 담당자가 바뀌거나, 상태가 바뀔 때 생기는 알림입니다. 가장 최근 것부터 보입니다. 내가
        한 일은 나에게 알리지 않습니다. 실제 메일은 보내지 않습니다: 알림의 내용이 메일로 보낼 내용입니다.
      </p>
      <p>
        <label>
          <input
            type="checkbox"
            checked={unreadOnly}
            onChange={(e) => {
              setOffset(0);
              setUnreadOnly(e.target.checked);
            }}
          />{" "}
          안 읽은 것만
        </label>{" "}
        <button
          type="button"
          disabled={view.kind !== "loaded" || view.list.unread === 0}
          onClick={() => void markRead({ all: true })}
        >
          모두 읽음으로 표시
        </button>
      </p>
      {refused && <p role="alert">{refused}</p>}
      {view.kind === "loading" && <p role="status">알림을 불러오는 중입니다…</p>}
      {view.kind === "failed" && <p role="alert">{view.message}</p>}
      {view.kind === "loaded" && (
        <>
          <p data-testid="inbox-unread">안 읽은 알림 {view.list.unread}건</p>
          {view.list.total === 0 ? (
            <p role="status">{unreadOnly ? "안 읽은 알림이 없습니다." : "받은 알림이 없습니다."}</p>
          ) : (
            <>
              <Pager
                total={view.list.total}
                offset={view.list.offset}
                limit={view.list.limit}
                shown={view.list.notifications.length}
                onMove={(next) => setOffset(next)}
              />
              <table aria-label="알림" className="inbox">
                <thead>
                  <tr>
                    <th scope="col">언제</th>
                    <th scope="col">무엇</th>
                    <th scope="col">제목</th>
                    <th scope="col">누가</th>
                    <th scope="col">읽음</th>
                    <th scope="col">내용</th>
                  </tr>
                </thead>
                <tbody>
                  {view.list.notifications.flatMap((item) => {
                    const isOpen = opened.includes(item.id);
                    return [
                      <tr key={item.id} data-notification-id={item.id} data-unread={item.readAt === null}>
                        <td>
                          <time dateTime={item.createdAt} title={`협정 세계시 ${item.createdAt}`}>
                            {formatInstant(item.createdAt, timeZone)}
                          </time>
                        </td>
                        <td>
                          <Badge value={item.kind}>{KIND_LABEL[item.kind] ?? item.kind}</Badge>
                        </td>
                        <td>
                          {item.readAt === null ? <strong>{item.title}</strong> : item.title}
                          <br />
                          {/* 판의 알림 (변동 감지)은 조치가 아니라 판을 가리킨다: 변동 감지 화면의 그 Pack 으로 간다. */}
                          {item.actionId !== null && item.changeEventId !== null ? (
                            <Link
                              to={`/actions?${new URLSearchParams({ packId: item.packId, status: "ALL", changeEventId: item.changeEventId })}`}
                            >
                              그 변동의 조치 보기
                            </Link>
                          ) : (
                            <Link to={`/changes?${new URLSearchParams({ packId: item.packId })}`}>그 Pack 의 변동 보기</Link>
                          )}
                        </td>
                        <td>{item.actor ?? (item.kind === "CHANGE_DETECTED" ? "예약 수집" : "배정 표")}</td>
                        <td data-testid="read-state">
                          {item.readAt === null ? (
                            <button type="button" onClick={() => void markRead({ ids: [item.id] })}>
                              읽음으로 표시
                            </button>
                          ) : (
                            "읽음"
                          )}
                        </td>
                        <td>
                          <button
                            type="button"
                            aria-expanded={isOpen}
                            onClick={() =>
                              setOpened((current) => (isOpen ? current.filter((id) => id !== item.id) : [...current, item.id]))
                            }
                          >
                            {isOpen ? "내용 접기" : "내용 보기"}
                          </button>
                        </td>
                      </tr>,
                      isOpen && (
                        <tr key={`${item.id}#body`}>
                          <td colSpan={6} data-body-of={item.id}>
                            <pre>{item.body}</pre>
                            <small data-testid="mail-status">
                              {item.mailStatus === "NOT_SENT" ? (
                                "메일로 보낼 내용입니다. 메일은 보내지 않았습니다."
                              ) : item.mailStatus === "MOCK_SENT" && item.mailSentAt !== null ? (
                                <>
                                  <Badge value="MOCK_SENT" tone="accent">
                                    모의 발송됨
                                  </Badge>{" "}
                                  <time dateTime={item.mailSentAt} title={`협정 세계시 ${item.mailSentAt}`}>
                                    {formatInstant(item.mailSentAt, timeZone)}
                                  </time>
                                  에 모의로 보냈습니다. 실제로 나간 메일은 없습니다.
                                </>
                              ) : (
                                `메일의 상태: ${item.mailStatus}`
                              )}
                            </small>
                          </td>
                        </tr>
                      ),
                    ];
                  })}
                </tbody>
              </table>
            </>
          )}
        </>
      )}
    </section>
  );
}
