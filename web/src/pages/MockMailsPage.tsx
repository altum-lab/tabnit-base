import { useCallback, useContext, useEffect, useRef, useState } from "react";
import { api, type MockMailList } from "../api/client";
import { CONNECTION_FAILED, messageOf } from "../api/problem";
import { can } from "../roles";
import { SessionContext } from "../session";
import { formatInstant } from "../time";
import { Pager } from "./Pager";
import { Badge } from "../Badge";

// 모의 발송함 화면 (카드 B-34, D7 7절 "모의 발송함", D2 AD-508). 설치 설정으로 메일의 모의 발송을 켠 동안 생긴
// 알림마다 한 줄이다: 받는 사람, 제목, 내용, 보낸 때. 서버의 listMockMails (docs/api/openapi.yaml) 의 값을 그대로 보인다.
//
// 이 화면은 계산하지 않는다.
// - 줄을 거르거나 다시 정렬하거나 세지 않는다. 줄과 순서 (가장 최근에 보낸 것부터), 전체 수는 서버가 준 것이다.
// - 켜져 있는지는 서버가 알려 준다 (enabled). 화면에서 켜고 끌 수 없다: 설치 설정이다.
// - 실제로 나간 메일은 없다. 그것을 화면에 늘 적는다 (모의로 보낸 것과 실제로 보낸 것을 헷갈리지 않게).
// - 시스템 권한이 없으면 서버에 묻지 않고 볼 수 없다고 알린다 (서버도 403 으로 거부한다).

type View = { kind: "loading" } | { kind: "loaded"; list: MockMailList } | { kind: "failed"; message: string };

export function MockMailsPage() {
  const session = useContext(SessionContext);
  const allowed = can(session, "SYSTEM");
  const timeZone = session?.timeZone;
  const [offset, setOffset] = useState(0);
  const [view, setView] = useState<View>({ kind: "loading" });
  const [opened, setOpened] = useState<number[]>([]);
  const latest = useRef(0);

  const load = useCallback(async (from: number) => {
    const turn = ++latest.current;
    setView({ kind: "loading" });
    try {
      const { data, error, response } = await api.GET("/api/v1/mock-mails", { params: { query: { offset: from } } });
      if (turn !== latest.current) {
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
    if (allowed) {
      void load(offset);
    }
  }, [allowed, load, offset]);

  return (
    <section aria-labelledby="mock-mails-title">
      <h1 id="mock-mails-title">모의 발송함</h1>
      <p data-testid="mock-mail-notice">
        메일의 모의 발송을 켠 동안 생긴 알림마다 보낸 것으로 적은 기록입니다. <strong>실제로 나간 메일은 없습니다</strong>: 제품은
        메일 서버에 연결하지 않습니다. 가장 최근에 보낸 것부터 보입니다.
      </p>
      {!allowed ? (
        <p role="status" data-testid="mock-mail-not-allowed">
          모의 발송함은 시스템 권한이 있는 사람만 볼 수 있습니다. 내가 받은 알림은 수신함에서 보세요.
        </p>
      ) : (
        <>
          {view.kind === "loading" && <p role="status">모의 발송함을 불러오는 중입니다…</p>}
          {view.kind === "failed" && <p role="alert">{view.message}</p>}
          {view.kind === "loaded" && (
            <>
              <p data-testid="mock-mail-setting" data-enabled={view.list.enabled}>
                {view.list.enabled
                  ? "지금 모의 발송이 켜져 있습니다. 새 알림마다 모의로 보낸 기록이 남습니다."
                  : "지금 모의 발송이 꺼져 있습니다. 새 알림은 모의로 보내지 않습니다. 켜려면 설치 설정 TABNIT_MAIL_MOCK_DELIVERY 를 true 로 두고 다시 띄우세요."}
              </p>
              {view.list.total === 0 ? (
                <p role="status" data-testid="mock-mail-empty">
                  모의로 보낸 메일이 없습니다.
                </p>
              ) : (
                <>
                  <Pager
                    total={view.list.total}
                    offset={view.list.offset}
                    limit={view.list.limit}
                    shown={view.list.mails.length}
                    onMove={(next) => setOffset(next)}
                  />
                  <table aria-label="모의 발송" className="inbox">
                    <thead>
                      <tr>
                        <th scope="col">보낸 때</th>
                        <th scope="col">받는 사람</th>
                        <th scope="col">제목</th>
                        <th scope="col">상태</th>
                        <th scope="col">내용</th>
                      </tr>
                    </thead>
                    <tbody>
                      {view.list.mails.flatMap((item) => {
                        const isOpen = opened.includes(item.id);
                        return [
                          <tr key={item.id} data-mail-id={item.id}>
                            <td>
                              <time dateTime={item.sentAt} title={`협정 세계시 ${item.sentAt}`}>
                                {formatInstant(item.sentAt, timeZone)}
                              </time>
                            </td>
                            <td data-testid="mail-recipient">{item.recipient}</td>
                            <td data-testid="mail-title">{item.title}</td>
                            <td data-testid="mail-state">
                              <Badge value={item.mailStatus} tone="accent">
                                모의 발송됨
                              </Badge>
                            </td>
                            <td>
                              <button
                                type="button"
                                aria-expanded={isOpen}
                                onClick={() =>
                                  setOpened((current) =>
                                    isOpen ? current.filter((id) => id !== item.id) : [...current, item.id],
                                  )
                                }
                              >
                                {isOpen ? "내용 접기" : "내용 보기"}
                              </button>
                            </td>
                          </tr>,
                          isOpen && (
                            <tr key={`${item.id}#body`}>
                              <td colSpan={5} data-body-of={item.id}>
                                <pre>{item.body}</pre>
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
        </>
      )}
    </section>
  );
}
