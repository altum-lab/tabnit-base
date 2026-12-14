import { useCallback, useEffect, useRef, useState } from "react";
import { Navigate, NavLink, Route, Routes, useLocation } from "react-router";
import { api, SESSION_ENDED, type Session } from "./api/client";
import { CONNECTION_FAILED, messageOf } from "./api/problem";
import { ActionsPage } from "./pages/ActionsPage";
import { AuditPage } from "./pages/AuditPage";
import { ChangesPage } from "./pages/ChangesPage";
import { ContractPage } from "./pages/ContractPage";
import { DocumentsPage } from "./pages/DocumentsPage";
import { DashboardPage } from "./pages/DashboardPage";
import { Assistant } from "./Assistant";
import { Brand } from "./Brand";
import { GlobalSearch } from "./GlobalSearch";
import { ImpactPage } from "./pages/ImpactPage";
import { InboxPage, INBOX_CHANGED } from "./pages/InboxPage";
import { MockMailsPage } from "./pages/MockMailsPage";
import { BackupsPage } from "./pages/BackupsPage";
import { SessionContext } from "./session";
import { LoginPage } from "./pages/LoginPage";
import { GlossaryPage } from "./pages/GlossaryPage";
import { PackDefinitionPage } from "./pages/PackDefinitionPage";
import { RuleWorkbenchPage } from "./pages/RuleWorkbenchPage";
import { RelationsPage } from "./pages/RelationsPage";
import { PasswordChangePage } from "./pages/PasswordChangePage";
import { SourcesPage } from "./pages/SourcesPage";
import { UsersPage } from "./pages/UsersPage";
import { rememberPack } from "./lastPack";
import { can, type Permission, roleLabels } from "./roles";

// 화면의 뼈대. 주소로 화면을 가른다 (D2 AD-257).
//
// 화면마다의 주소는 여기 한 곳에 둔다. 화면을 더하면 SCREENS 에 한 줄을 더한다.
// 틀은 위 띠 (이름, 수신함, 로그인한 사람)와 왼쪽의 메뉴와 본문이다 (카드 D-26: 시연 앱의 틀을 따른다).
//
// 로그인하지 않으면 어느 주소에서도 로그인 화면만 보인다 (E-02, D7 9절). 로그인했는지는 서버에 묻는다:
// 화면은 세션을 들고 있지 않다. 주소는 바꾸지 않으므로 로그인하면 열려던 화면이 나온다.

// needs: 그 권한이 있는 사람에게만 메뉴에 보인다 (감사 기록, D2 AD-414). 감추는 것은 편의일 뿐이다: 주소로 열면 그 화면이
// 볼 수 없다고 알리고, 권한은 서버가 확인한다.
// 메뉴의 그림. 선으로만 그린 작은 그림이고 뜻은 옆의 글자가 전한다 (화면 낭독기에는 숨긴다).
const ICONS = {
  home: "M3 11 12 3l9 8v9a1 1 0 0 1-1 1h-5v-6H9v6H4a1 1 0 0 1-1-1v-9Z",
  bolt: "M13 2 4 14h7l-1 8 9-12h-7l1-8Z",
  scope: "M12 3v3M12 18v3M3 12h3M18 12h3M12 8a4 4 0 1 0 0 8 4 4 0 0 0 0-8Z",
  check: "M4 12.5 9.5 18 20 6.5",
  map: "M9 4 3 6v14l6-2 6 2 6-2V4l-6 2-6-2ZM9 4v14M15 6v14",
  layers: "m12 3 9 5-9 5-9-5 9-5ZM3 13l9 5 9-5M3 17l9 5 9-5",
  book: "M5 4h11a3 3 0 0 1 3 3v13H8a3 3 0 0 1-3-3V4ZM5 17a3 3 0 0 1 3-3h11",
  shield: "M12 3 4 6v6c0 4.5 3.3 8 8 9 4.7-1 8-4.5 8-9V6l-8-3Z",
  users: "M9 11a3.5 3.5 0 1 0 0-7 3.5 3.5 0 0 0 0 7ZM2.5 20a6.5 6.5 0 0 1 13 0M16 4.5a3.5 3.5 0 0 1 0 6.5M17.5 14a6 6 0 0 1 4 6",
  database: "M4 6c0-1.7 3.6-3 8-3s8 1.3 8 3-3.6 3-8 3-8-1.3-8-3ZM4 6v6c0 1.7 3.6 3 8 3s8-1.3 8-3V6M4 12v6c0 1.7 3.6 3 8 3s8-1.3 8-3v-6",
  inbox: "M3 13 6 4h12l3 9v6H3v-6ZM3 13h5l1 3h6l1-3h5",
} as const;

function Icon({ name }: { name: keyof typeof ICONS }) {
  return (
    <svg className="icon" viewBox="0 0 24 24" width="16" height="16" fill="none" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      <path d={ICONS[name]} />
    </svg>
  );
}

// 관계 지도는 주소의 개체가 바뀌면 새로 연다 (카드 D-38): 관계 지도를 보는 중에 위 띠의 개체 찾기로 다른 개체를 고르면
// 주소만 바뀐다. 화면은 처음 열릴 때의 주소만 읽으므로 주소가 바뀌면 다시 만든다. 화면 안에서 바꾼 것은 주소에 적지
// 않으니 그때는 다시 만들지 않는다.
function RelationsRoute() {
  const location = useLocation();
  return <RelationsPage key={location.search} />;
}

// group: 메뉴에서 묶이는 자리. icon: 메뉴의 그림 (ICONS 의 이름).
const SCREENS: {
  path: string;
  label: string;
  element: React.ReactElement;
  needs: Permission | null;
  group: string;
  icon: keyof typeof ICONS;
  // 설정으로 켜는 묶음의 화면. 꺼져 있으면 메뉴에 없다 (문서 통합: 기본은 꺼짐. D2 AD-592).
  feature?: "documents";
}[] = [
  { path: "/dashboard", label: "대시보드", element: <DashboardPage />, needs: null, group: "개요", icon: "home" },
  { path: "/changes", label: "변동 감지", element: <ChangesPage />, needs: null, group: "변동 대응", icon: "bolt" },
  { path: "/impact", label: "영향 범위", element: <ImpactPage />, needs: null, group: "변동 대응", icon: "scope" },
  { path: "/actions", label: "조치", element: <ActionsPage />, needs: null, group: "변동 대응", icon: "check" },
  { path: "/relations", label: "관계 지도", element: <RelationsRoute />, needs: null, group: "관계와 정의", icon: "map" },
  { path: "/pack-definition", label: "Pack 정의", element: <PackDefinitionPage />, needs: null, group: "관계와 정의", icon: "layers" },
  { path: "/rule-workbench", label: "규칙 워크벤치", element: <RuleWorkbenchPage />, needs: "PACK_MANAGE", group: "관계와 정의", icon: "layers" },
  { path: "/glossary", label: "용어 사전", element: <GlossaryPage />, needs: null, group: "관계와 정의", icon: "book" },
  { path: "/contract", label: "데이터 계약", element: <ContractPage />, needs: null, group: "관계와 정의", icon: "book" },
  { path: "/documents", label: "문서", element: <DocumentsPage />, needs: null, group: "관계와 정의", icon: "book", feature: "documents" },
  { path: "/audit", label: "감사 기록", element: <AuditPage />, needs: "AUDIT_READ", group: "운영", icon: "shield" },
  { path: "/users", label: "사용자", element: <UsersPage />, needs: "USER_MANAGE", group: "운영", icon: "users" },
  { path: "/sources", label: "소스", element: <SourcesPage />, needs: "SYSTEM", group: "운영", icon: "database" },
  { path: "/mock-mails", label: "모의 발송함", element: <MockMailsPage />, needs: "SYSTEM", group: "운영", icon: "inbox" },
  { path: "/backups", label: "백업", element: <BackupsPage />, needs: "SYSTEM", group: "운영", icon: "database" },
];

// 위 띠의 수신함 링크와 안 읽은 알림의 수 (카드 B-28, D2 AD-455). 수는 서버가 센 것이다 (getNotificationCount).
// 화면을 옮길 때와, 수신함에서 읽음으로 표시했을 때 다시 묻는다. 받지 못하면 수 없이 링크만 보인다.
function InboxLink() {
  const location = useLocation();
  const [unread, setUnread] = useState<number | null>(null);

  const ask = useCallback(async () => {
    try {
      // 수만 주는 길이다. 화면을 옮길 때마다 묻는 것이라 서버가 감사 기록에 남기지 않는다 (D2 AD-455).
      const { data } = await api.GET("/api/v1/notification-count");
      setUnread(data ? data.unread : null);
    } catch {
      setUnread(null);
    }
  }, []);

  useEffect(() => {
    void ask();
  }, [ask, location.pathname]);

  useEffect(() => {
    const changed = () => void ask();
    window.addEventListener(INBOX_CHANGED, changed);
    return () => window.removeEventListener(INBOX_CHANGED, changed);
  }, [ask]);

  return (
    <NavLink to="/inbox" className="inbox-link">
      <Icon name="inbox" />
      수신함{unread !== null && unread > 0 && <span data-testid="inbox-badge"> ({unread})</span>}
    </NavLink>
  );
}


// 어느 화면에서든 주소에 Pack 이 있으면 그것을 마지막에 본 Pack 으로 적어 둔다 (카드 D-32).
function RememberPack({ loginId }: { loginId: string }) {
  const location = useLocation();
  useEffect(() => {
    const packId = new URLSearchParams(location.search).get("packId");
    if (packId) {
      rememberPack(loginId, packId);
    }
  }, [location.search, loginId]);
  return null;
}

const SESSION_ENDED_NOTICE = "로그인이 끝났습니다. 다시 로그인하세요.";

// 401 을 받고 내 정보를 다시 물었을 때도 401 이면, 이만큼 기다렸다가 한 번 더 묻는다 (카드 E-37).
const SESSION_RECHECK_WAIT_MS = 500;

// 확인하고 있음, 로그인하지 않음, 로그인함, 확인하지 못함.
type SessionState =
  | { kind: "checking" }
  | { kind: "anonymous"; notice: string | null }
  | { kind: "signedIn"; session: Session }
  | { kind: "failed"; message: string };

export function App() {
  const [state, setState] = useState<SessionState>({ kind: "checking" });
  const [logoutError, setLogoutError] = useState<string | null>(null);
  // AI 도우미의 칸을 열어 두었는가. 화면을 옮겨도 그대로다.
  const [assistantOpen, setAssistantOpen] = useState(false);

  // 서버에 내 정보를 묻는다. 이 응답과 함께 위조 요청 방어의 토큰 쿠키가 온다.
  const check = useCallback(async (notice: string | null) => {
    try {
      const { data, error, response } = await api.GET("/api/v1/session");
      if (data) {
        setState({ kind: "signedIn", session: data });
      } else if (response.status === 401) {
        setState({ kind: "anonymous", notice });
      } else {
        setState({ kind: "failed", message: messageOf(error, response.status) });
      }
    } catch {
      setState({ kind: "failed", message: CONNECTION_FAILED });
    }
  }, []);

  useEffect(() => {
    void check(null);
  }, [check]);

  // 쓰는 도중에 어느 요청이 401 을 받았다. 곧바로 로그인이 끝난 것으로 보지 않고 내 정보를 한 번 다시 묻는다
  // (카드 E-37, D2 AD-559): 비밀번호를 바꾸면 서버가 세션의 번호를 새로 내주어, 그 순간 옛 번호로 가던 요청은 401 을
  // 받지만 로그인은 살아 있다. 내 정보의 답이 401 일 때만 로그인 화면으로 돌아가고 까닭을 알린다. 답을 받지 못했으면
  // (연결이 끊겼다) 그대로 둔다: 다음 요청이 다시 알린다.
  const rechecking = useRef(false);
  useEffect(() => {
    const ended = async () => {
      if (rechecking.current) {
        return;
      }
      rechecking.current = true;
      try {
        let { data, response } = await api.GET("/api/v1/session");
        if (!data && response.status === 401) {
          // 한 번 더 묻는다: 비밀번호를 바꾼 답 (새 세션 쿠키)이 도착하기 직전에 물었다면 이 물음도 옛 번호로 갔다.
          await new Promise((resolve) => window.setTimeout(resolve, SESSION_RECHECK_WAIT_MS));
          ({ data, response } = await api.GET("/api/v1/session"));
        }
        if (data) {
          const session = data;
          setState((current) => (current.kind === "signedIn" ? { kind: "signedIn", session } : current));
        } else if (response.status === 401) {
          setState((current) => (current.kind === "signedIn" ? { kind: "anonymous", notice: SESSION_ENDED_NOTICE } : current));
        }
      } catch {
        // 연결하지 못했다. 로그인이 끝났는지 알 수 없으니 화면을 바꾸지 않는다.
      } finally {
        rechecking.current = false;
      }
    };
    const listener = () => void ended();
    window.addEventListener(SESSION_ENDED, listener);
    return () => window.removeEventListener(SESSION_ENDED, listener);
  }, []);

  async function logout() {
    setLogoutError(null);
    try {
      const { error, response } = await api.DELETE("/api/v1/session");
      if (!response.ok) {
        setLogoutError(messageOf(error, response.status));
        return;
      }
    } catch {
      setLogoutError(CONNECTION_FAILED);
      return;
    }
    // 로그아웃하면 토큰도 버려진다. 내 정보를 다시 물어 새 토큰을 받는다.
    await check(null);
  }

  if (state.kind === "checking") {
    return (
      <main>
        <p role="status">로그인했는지 확인하고 있습니다.</p>
      </main>
    );
  }
  if (state.kind === "failed") {
    return (
      <main>
        <p role="alert">{state.message}</p>
        <button type="button" onClick={() => void check(null)}>
          다시 시도
        </button>
      </main>
    );
  }
  if (state.kind === "anonymous") {
    return <LoginPage notice={state.notice} onLogin={(session) => setState({ kind: "signedIn", session })} />;
  }

  // 임시 비밀번호로 로그인했다: 바꾸기 전에는 이 화면만 보인다 (서버도 다른 일을 막는다, D2 AD-459).
  if (state.session.mustChangePassword) {
    return (
      <>
        <header>
          <Brand />
          <p>
            <span data-testid="session-user">
              {state.session.loginId} ({roleLabels(state.session.roles)})
            </span>{" "}
            <button type="button" onClick={() => void logout()}>
              로그아웃
            </button>
          </p>
          {logoutError && <p role="alert">{logoutError}</p>}
        </header>
        <main>
          <PasswordChangePage forced onChanged={(session) => setState({ kind: "signedIn", session })} />
        </main>
      </>
    );
  }

  // 메뉴를 묶음마다 모은다. 묶음과 그 안의 차례는 SCREENS 에 적힌 차례다.
  const groups: { name: string; screens: typeof SCREENS }[] = [];
  for (const screen of SCREENS) {
    if (screen.needs && !can(state.session, screen.needs)) {
      continue;
    }
    // 문서 통합이 꺼져 있으면 메뉴가 지금과 같다. 켜져 있는지는 서버가 내 정보의 답에 준다.
    if (screen.feature === "documents" && !state.session.documentsEnabled) {
      continue;
    }
    const last = groups[groups.length - 1];
    if (last && last.name === screen.group) {
      last.screens.push(screen);
    } else {
      groups.push({ name: screen.group, screens: [screen] });
    }
  }

  return (
    <>
      <header>
        <Brand />
        <GlobalSearch />
        <p className="session">
          {state.session.assistantEnabled && (
            <>
              <button type="button" aria-expanded={assistantOpen} onClick={() => setAssistantOpen((current) => !current)} data-testid="assistant-toggle">
                AI 도우미
              </button>{" "}
            </>
          )}
          <InboxLink />{" "}
          <span data-testid="session-user" className="user-chip">
            {state.session.loginId} ({roleLabels(state.session.roles)})
          </span>{" "}
          <NavLink to="/password">비밀번호 바꾸기</NavLink>{" "}
          <button type="button" onClick={() => void logout()}>
            로그아웃
          </button>
        </p>
        {logoutError && <p role="alert">{logoutError}</p>}
      </header>
      <div className="shell">
      <nav aria-label="화면" className="side">
        {groups.map((group) => (
          <div key={group.name} className="nav-group">
            <p className="nav-group-name">{group.name}</p>
            <ul>
              {group.screens.map((screen) => (
                <li key={screen.path}>
                  <NavLink to={screen.path}>
                    <Icon name={screen.icon} />
                    {screen.label}
                  </NavLink>
                </li>
              ))}
            </ul>
          </div>
        ))}
      </nav>
      <main>
        <SessionContext.Provider value={state.session}>
        <RememberPack loginId={state.session.loginId} />
        <Routes>
          <Route path="/inbox" element={<InboxPage />} />
          <Route
            path="/password"
            element={<PasswordChangePage forced={false} onChanged={(session) => setState({ kind: "signedIn", session })} />}
          />
          {/* 첫 화면은 대시보드다 (카드 D-31). */}
          <Route path="/" element={<Navigate to="/dashboard" replace />} />
          {SCREENS.map((screen) => (
            <Route key={screen.path} path={screen.path} element={screen.element} />
          ))}
          <Route path="*" element={<NotFound />} />
        </Routes>
        </SessionContext.Provider>
      </main>
      {/* AI 도우미: 서버가 켠 설치에서만 있다 (기본은 없다). 화면을 옮겨도 대화가 이어지게 뼈대에 둔다. */}
      {state.session.assistantEnabled && <Assistant open={assistantOpen} onClose={() => setAssistantOpen(false)} />}
      </div>
    </>
  );
}

function NotFound() {
  return (
    <section aria-labelledby="not-found-title">
      <h1 id="not-found-title">없는 화면입니다</h1>
      <p>주소를 확인하거나 왼쪽의 메뉴에서 고르세요.</p>
    </section>
  );
}
