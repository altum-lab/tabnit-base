import { type FormEvent, useCallback, useContext, useEffect, useState } from "react";
import { api, type User } from "../api/client";
import { CONNECTION_FAILED, messageOf } from "../api/problem";
import { SessionContext } from "../session";
import { formatInstant } from "../time";
import { ROLE_HINT, ROLE_LABEL, ROLES, type Role, roleLabels } from "../roles";
import { Badge } from "../Badge";

// 사용자 관리 (카드 E-28, E-29, D2 AD-459, AD-486). 사용자를 관리하는 사람이 사용자를 보고, 만들고, 가진 역할을 바꾸고,
// 로그인 막힘을 풀고, 비밀번호를 다시 정하고, 쓰지 않음으로 바꾼다. 서버의 listUsers, createUser, updateUser 를 부른다.
// 한 사람이 역할을 여럿 가질 수 있다.
//
// 이 화면은 정하지 않는다: 누가 무엇을 할 수 있는지, 아이디와 비밀번호의 규칙, 사용자를 관리할 마지막 사람을 지키는 것은
// 서버가 정한다. 화면은 서버가 준 목록을 그 순서 그대로 보이고, 서버가 거부하면 그 문구를 보인다.

type View = { kind: "loading" } | { kind: "loaded"; users: User[] } | { kind: "failed"; message: string };

type Change = "ROLES" | "UNLOCK" | "PASSWORD" | "DEACTIVATE" | "ACTIVATE";

// 역할을 서버의 차례로 고른 것만 남긴다.
function picked(chosen: Set<Role>): Role[] {
  return ROLES.filter((role) => chosen.has(role));
}

export function UsersPage() {
  const session = useContext(SessionContext);
  const [view, setView] = useState<View>({ kind: "loading" });
  const [result, setResult] = useState<{ ok: boolean; message: string } | null>(null);
  const [busy, setBusy] = useState(false);
  // 만들 사용자.
  const [loginId, setLoginId] = useState("");
  const [password, setPassword] = useState("");
  const [roles, setRoles] = useState<Set<Role>>(new Set<Role>(["FIELD_OFFICER"]));
  // 역할을 바꾸려고 연 줄과 고른 역할.
  const [editing, setEditing] = useState<string | null>(null);
  const [edited, setEdited] = useState<Set<Role>>(new Set());
  // 비밀번호를 다시 정하려고 연 줄과 적은 임시 비밀번호.
  const [resetting, setResetting] = useState<string | null>(null);
  const [temporary, setTemporary] = useState("");

  const load = useCallback(async () => {
    try {
      const { data, error, response } = await api.GET("/api/v1/users");
      setView(data ? { kind: "loaded", users: data.users } : { kind: "failed", message: messageOf(error, response.status) });
    } catch {
      setView({ kind: "failed", message: CONNECTION_FAILED });
    }
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  async function create(event: FormEvent) {
    event.preventDefault();
    if (busy) {
      return;
    }
    setBusy(true);
    setResult(null);
    try {
      const { data, error, response } = await api.POST("/api/v1/users", { body: { loginId, password, roles: picked(roles) } });
      if (data) {
        setResult({
          ok: true,
          message: `사용자 ${data.loginId} 을(를) 만들었습니다. 임시 비밀번호를 그 사람에게 알려 주세요: 처음 로그인한 뒤 바꿔야 합니다.`,
        });
        setLoginId("");
        setPassword("");
        await load();
      } else {
        setResult({ ok: false, message: messageOf(error, response.status) });
      }
    } catch {
      setResult({ ok: false, message: CONNECTION_FAILED });
    } finally {
      setBusy(false);
    }
  }

  async function update(user: User, change: Change, extra: { roles?: Role[]; password?: string }, done: string) {
    if (busy) {
      return;
    }
    setBusy(true);
    setResult(null);
    try {
      const { data, error, response } = await api.POST("/api/v1/user-updates", {
        body: { loginId: user.loginId, change, ...extra },
      });
      if (data) {
        setResult({ ok: true, message: data.changed ? done : `${user.loginId}: 이미 그 상태라 바뀐 것이 없습니다.` });
        setResetting(null);
        setTemporary("");
        setEditing(null);
        await load();
      } else {
        setResult({ ok: false, message: messageOf(error, response.status) });
      }
    } catch {
      setResult({ ok: false, message: CONNECTION_FAILED });
    } finally {
      setBusy(false);
    }
  }

  return (
    <section aria-labelledby="users-title">
      <h1 id="users-title">사용자</h1>
      <p>
        사용자를 만들고, 역할을 바꾸고, 로그인 막힘을 풉니다. 역할이나 비밀번호를 바꾸거나 쓰지 않음으로 바꾸면 그 사람이
        열어 둔 로그인은 바로 끝납니다. 사용자는 지우지 않습니다: 이력과 감사 기록에 아이디가 남아 있습니다.
      </p>

      {result && (
        <p role={result.ok ? "status" : "alert"} data-testid="users-result">
          {result.message}
        </p>
      )}

      <form onSubmit={create} aria-label="사용자 만들기">
        <h2>사용자 만들기</h2>
        <p>
          <label>
            아이디{" "}
            <input
              name="newLoginId"
              autoComplete="off"
              autoCapitalize="none"
              value={loginId}
              onChange={(event) => setLoginId(event.target.value)}
              required
            />
          </label>{" "}
          <label>
            임시 비밀번호{" "}
            <input
              name="newPassword"
              type="password"
              autoComplete="new-password"
              value={password}
              onChange={(event) => setPassword(event.target.value)}
              required
            />
          </label>{" "}
          <button type="submit" disabled={busy || roles.size === 0}>
            만들기
          </button>
        </p>
        <fieldset data-testid="new-user-roles">
          <legend>역할 (하나 이상)</legend>
          {ROLES.map((role) => (
            <label key={role}>
              <input
                type="checkbox"
                checked={roles.has(role)}
                onChange={(event) => {
                  const next = new Set(roles);
                  if (event.target.checked) {
                    next.add(role);
                  } else {
                    next.delete(role);
                  }
                  setRoles(next);
                }}
              />{" "}
              {ROLE_LABEL[role]} <small>({ROLE_HINT[role]})</small>{" "}
            </label>
          ))}
        </fieldset>
        <p>
          <small>
            아이디는 영어 소문자나 숫자로 시작하고 영어 소문자, 숫자, 점, 밑줄, 붙임표만 써서 3자에서 50자입니다. 비밀번호는
            12자 이상입니다. 그 사람은 처음 로그인한 뒤 비밀번호를 바꿔야 합니다.
          </small>
        </p>
      </form>

      {view.kind === "loading" && <p role="status">사용자의 목록을 불러오는 중입니다…</p>}
      {view.kind === "failed" && (
        <p role="alert">
          {view.message}{" "}
          <button type="button" onClick={() => void load()}>
            다시 불러오기
          </button>
        </p>
      )}
      {view.kind === "loaded" && (
        <table>
          <caption>사용자 목록</caption>
          <thead>
            <tr>
              <th scope="col">아이디</th>
              <th scope="col">역할</th>
              <th scope="col">상태</th>
              <th scope="col">로그인 막힘</th>
              <th scope="col">비밀번호</th>
              <th scope="col">만든 때</th>
              <th scope="col">하는 일</th>
            </tr>
          </thead>
          <tbody>
            {view.users.map((user) => {
              const self = user.loginId === session?.loginId;
              return (
                <tr key={user.loginId} data-user-id={user.loginId}>
                  <td>
                    {user.loginId}
                    {self && <small> (나)</small>}
                  </td>
                  <td data-testid="user-role">{roleLabels(user.roles)}</td>
                  <td data-testid="user-active">
                    <Badge tone={user.active ? "ok" : "neutral"}>{user.active ? "씀" : "쓰지 않음"}</Badge>
                  </td>
                  <td data-testid="user-locked">
                    {user.locked && user.lockedUntil ? (
                      <Badge tone="hot">{`막힘 (${formatInstant(user.lockedUntil, session?.timeZone)} 까지)`}</Badge>
                    ) : (
                      "아님"
                    )}
                  </td>
                  <td data-testid="user-password">
                    <Badge tone={user.mustChangePassword ? "warn" : "neutral"}>{user.mustChangePassword ? "임시 (바꿔야 함)" : "스스로 정함"}</Badge>
                  </td>
                  <td>
                    <time dateTime={user.createdAt}>{formatInstant(user.createdAt, session?.timeZone)}</time>
                  </td>
                  <td>
                    {/* 할 수 없는 일의 단추도 보인다: 되는지는 서버가 정하고, 거부하면 까닭을 알린다. 나 자신에게 하면
                        하던 일이 끊기는 것만 감춘다. */}
                    {editing === user.loginId ? (
                      <span data-testid="roles-form">
                        {ROLES.map((role) => (
                          <label key={role}>
                            <input
                              type="checkbox"
                              checked={edited.has(role)}
                              onChange={(event) => {
                                const next = new Set(edited);
                                if (event.target.checked) {
                                  next.add(role);
                                } else {
                                  next.delete(role);
                                }
                                setEdited(next);
                              }}
                            />{" "}
                            {ROLE_LABEL[role]}{" "}
                          </label>
                        ))}
                        <button
                          type="button"
                          disabled={busy || edited.size === 0}
                          onClick={() =>
                            void update(user, "ROLES", { roles: picked(edited) }, self
                              ? `내 역할을 ${roleLabels(picked(edited))}(으)로 바꿨습니다. 열린 로그인이 끝났습니다: 다시 로그인하세요.`
                              : `${user.loginId} 의 역할을 ${roleLabels(picked(edited))}(으)로 바꿨습니다. 그 사람의 열린 로그인은 끝났습니다.`)
                          }
                        >
                          역할 정하기
                        </button>{" "}
                        <button type="button" disabled={busy} onClick={() => setEditing(null)}>
                          그만두기
                        </button>
                      </span>
                    ) : (
                      <button
                        type="button"
                        disabled={busy}
                        onClick={() => {
                          setResult(null);
                          setEdited(new Set<Role>(user.roles));
                          setEditing(user.loginId);
                        }}
                      >
                        역할 바꾸기
                      </button>
                    )}{" "}
                    {user.locked && (
                      <button
                        type="button"
                        disabled={busy}
                        onClick={() => void update(user, "UNLOCK", {}, `${user.loginId} 의 로그인 막힘을 풀었습니다.`)}
                      >
                        막힘 풀기
                      </button>
                    )}{" "}
                    {!self &&
                      (resetting === user.loginId ? (
                        <span data-testid="reset-form">
                          <label>
                            새 임시 비밀번호{" "}
                            <input
                              type="password"
                              autoComplete="new-password"
                              value={temporary}
                              onChange={(event) => setTemporary(event.target.value)}
                            />
                          </label>{" "}
                          <button
                            type="button"
                            disabled={busy || temporary === ""}
                            onClick={() =>
                              void update(user, "PASSWORD", { password: temporary }, `${user.loginId} 의 비밀번호를 다시 정했습니다. 임시 비밀번호를 알려 주세요: 그 사람의 열린 로그인은 끝났고, 다시 로그인한 뒤 바꿔야 합니다.`)
                            }
                          >
                            다시 정하기
                          </button>{" "}
                          <button
                            type="button"
                            disabled={busy}
                            onClick={() => {
                              setResetting(null);
                              setTemporary("");
                            }}
                          >
                            그만두기
                          </button>
                        </span>
                      ) : (
                        <button
                          type="button"
                          disabled={busy}
                          onClick={() => {
                            setResult(null);
                            setTemporary("");
                            setResetting(user.loginId);
                          }}
                        >
                          비밀번호 다시 정하기
                        </button>
                      ))}{" "}
                    {!self &&
                      (user.active ? (
                        <button
                          type="button"
                          disabled={busy}
                          onClick={() =>
                            void update(user, "DEACTIVATE", {}, `${user.loginId} 을(를) 쓰지 않음으로 바꿨습니다. 로그인하지 못하고, 열린 로그인은 끝났습니다.`)
                          }
                        >
                          쓰지 않음으로
                        </button>
                      ) : (
                        <button
                          type="button"
                          disabled={busy}
                          onClick={() => void update(user, "ACTIVATE", {}, `${user.loginId} 을(를) 다시 씁니다.`)}
                        >
                          다시 씀으로
                        </button>
                      ))}
                  </td>
                </tr>
              );
            })}
          </tbody>
        </table>
      )}
    </section>
  );
}
