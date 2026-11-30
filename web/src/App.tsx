import { useCallback, useEffect, useState } from "react";
import { Navigate, NavLink, Route, Routes, useLocation } from "react-router";
import { api, SESSION_ENDED, type Session } from "./api/client";
import { CONNECTION_FAILED, messageOf } from "./api/problem";
import { ActionsPage } from "./pages/ActionsPage";
import { AuditPage } from "./pages/AuditPage";
import { ChangesPage } from "./pages/ChangesPage";
import { Brand } from "./Brand";
import { ImpactPage } from "./pages/ImpactPage";
import { InboxPage, INBOX_CHANGED } from "./pages/InboxPage";
import { SessionContext } from "./session";
import { LoginPage } from "./pages/LoginPage";
import { GlossaryPage } from "./pages/GlossaryPage";
import { PackDefinitionPage } from "./pages/PackDefinitionPage";
import { RelationsPage } from "./pages/RelationsPage";
import { PasswordChangePage } from "./pages/PasswordChangePage";
import { SourcesPage } from "./pages/SourcesPage";
import { UsersPage } from "./pages/UsersPage";
import { can, type Permission, roleLabels } from "./roles";

// 화면의 뼈대. 주소로 화면을 가른다 (D2 AD-257).
//
// 화면마다의 주소는 여기 한 곳에 둔다. 화면을 더하면 SCREENS 에 한 줄을 더한다.
// 모양은 꾸밈 없이 둔다. 시연 앱의 모양을 입히는 일은 뒤에 한다 (D2 AD-255).
//
// 로그인하지 않으면 어느 주소에서도 로그인 화면만 보인다 (E-02, D7 9절). 로그인했는지는 서버에 묻는다:
// 화면은 세션을 들고 있지 않다. 주소는 바꾸지 않으므로 로그인하면 열려던 화면이 나온다.

// needs: 그 권한이 있는 사람에게만 메뉴에 보인다 (감사 기록, D2 AD-414). 감추는 것은 편의일 뿐이다: 주소로 열면 그 화면이
// 볼 수 없다고 알리고, 권한은 서버가 확인한다.
const SCREENS: { path: string; label: string; element: React.ReactElement; needs: Permission | null }[] = [
  { path: "/changes", label: "변동 감지", element: <ChangesPage />, needs: null },
  { path: "/impact", label: "영향 범위", element: <ImpactPage />, needs: null },
  { path: "/actions", label: "조치", element: <ActionsPage />, needs: null },
  { path: "/relations", label: "관계 지도", element: <RelationsPage />, needs: null },
  { path: "/pack-definition", label: "Pack 정의", element: <PackDefinitionPage />, needs: null },
  { path: "/glossary", label: "용어 사전", element: <GlossaryPage />, needs: null },
  { path: "/audit", label: "감사 기록", element: <AuditPage />, needs: "AUDIT_READ" },
  { path: "/users", label: "사용자", element: <UsersPage />, needs: "USER_MANAGE" },
  { path: "/sources", label: "소스", element: <SourcesPage />, needs: "SYSTEM" },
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
    <NavLink to="/inbox">
      수신함{unread !== null && unread > 0 && <span data-testid="inbox-badge"> ({unread})</span>}
    </NavLink>
  );
}


const SESSION_ENDED_NOTICE = "로그인이 끝났습니다. 다시 로그인하세요.";

// 확인하고 있음, 로그인하지 않음, 로그인함, 확인하지 못함.
type SessionState =
  | { kind: "checking" }
  | { kind: "anonymous"; notice: string | null }
  | { kind: "signedIn"; session: Session }
  | { kind: "failed"; message: string };

export function App() {
  const [state, setState] = useState<SessionState>({ kind: "checking" });
  const [logoutError, setLogoutError] = useState<string | null>(null);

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

  // 쓰는 도중에 세션이 끝났다: 로그인 화면으로 돌아가고 까닭을 알린다.
  useEffect(() => {
    const ended = () =>
      setState((current) => (current.kind === "signedIn" ? { kind: "anonymous", notice: SESSION_ENDED_NOTICE } : current));
    window.addEventListener(SESSION_ENDED, ended);
    return () => window.removeEventListener(SESSION_ENDED, ended);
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

  return (
    <>
      <header>
        <Brand />
        <nav aria-label="화면">
          <ul>
            {SCREENS.filter((screen) => !screen.needs || can(state.session, screen.needs)).map((screen) => (
              <li key={screen.path}>
                <NavLink to={screen.path}>{screen.label}</NavLink>
              </li>
            ))}
          </ul>
        </nav>
        <p>
          <InboxLink />{" "}
          <span data-testid="session-user">
            {state.session.loginId} ({roleLabels(state.session.roles)})
          </span>{" "}
          <NavLink to="/password">비밀번호 바꾸기</NavLink>{" "}
          <button type="button" onClick={() => void logout()}>
            로그아웃
          </button>
        </p>
        {logoutError && <p role="alert">{logoutError}</p>}
      </header>
      <main>
        <SessionContext.Provider value={state.session}>
        <Routes>
          <Route path="/inbox" element={<InboxPage />} />
          <Route
            path="/password"
            element={<PasswordChangePage forced={false} onChanged={(session) => setState({ kind: "signedIn", session })} />}
          />
          <Route path="/" element={<Navigate to="/changes" replace />} />
          {SCREENS.map((screen) => (
            <Route key={screen.path} path={screen.path} element={screen.element} />
          ))}
          <Route path="*" element={<NotFound />} />
        </Routes>
        </SessionContext.Provider>
      </main>
    </>
  );
}

function NotFound() {
  return (
    <section aria-labelledby="not-found-title">
      <h1 id="not-found-title">없는 화면입니다</h1>
      <p>주소를 확인하거나 위의 화면 목록에서 고르세요.</p>
    </section>
  );
}
