import { type FormEvent, useState } from "react";
import { api, type Session } from "../api/client";
import { CONNECTION_FAILED, messageOf } from "../api/problem";

// 자기 비밀번호를 스스로 바꾼다 (카드 E-28, D2 AD-459). 서버의 changeOwnPassword 를 부른다.
//
// 관리자가 정해 준 임시 비밀번호로 로그인한 사람에게는 이 화면만 보인다 (forced): 바꾸기 전에는 서버가 다른 일을 막는다.
// 비밀번호가 규칙에 맞는지, 지금의 비밀번호가 맞는지는 서버가 정한다. 화면은 두 번 적은 새 비밀번호가 같은지만 본다
// (잘못 친 비밀번호로 바뀌는 일을 막는 편의다).

export function PasswordChangePage({ forced, onChanged }: { forced: boolean; onChanged: (session: Session) => void }) {
  const [current, setCurrent] = useState("");
  const [chosen, setChosen] = useState("");
  const [again, setAgain] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [done, setDone] = useState(false);

  async function submit(event: FormEvent) {
    event.preventDefault();
    if (busy) {
      return;
    }
    setDone(false);
    if (chosen !== again) {
      setError("새 비밀번호를 두 번 같게 적어야 합니다. 다시 적으세요.");
      return;
    }
    setBusy(true);
    setError(null);
    try {
      const { data, error: problem, response } = await api.POST("/api/v1/password-changes", {
        body: { currentPassword: current, newPassword: chosen },
      });
      if (data) {
        setCurrent("");
        setChosen("");
        setAgain("");
        setDone(true);
        onChanged(data);
      } else {
        setError(messageOf(problem, response.status));
      }
    } catch {
      setError(CONNECTION_FAILED);
    } finally {
      setBusy(false);
    }
  }

  return (
    <section aria-labelledby="password-title">
      <h1 id="password-title">비밀번호 바꾸기</h1>
      {forced ? (
        <p data-testid="password-forced">
          사용자를 관리하는 사람이 정해 준 임시 비밀번호로 로그인했습니다. <strong>새 비밀번호로 바꿔야 다른 화면을 쓸 수 있습니다.</strong>
        </p>
      ) : (
        <p>바꾸면 다른 곳에 열어 둔 로그인은 끝납니다. 이 화면의 로그인은 이어집니다.</p>
      )}
      <p>
        <small>새 비밀번호는 12자 이상이고 지금의 비밀번호와 달라야 합니다.</small>
      </p>
      <form onSubmit={submit}>
        <p>
          <label>
            지금의 비밀번호{" "}
            <input
              type="password"
              autoComplete="current-password"
              value={current}
              onChange={(event) => setCurrent(event.target.value)}
              required
            />
          </label>
        </p>
        <p>
          <label>
            새 비밀번호{" "}
            <input
              type="password"
              autoComplete="new-password"
              value={chosen}
              onChange={(event) => setChosen(event.target.value)}
              required
            />
          </label>
        </p>
        <p>
          <label>
            새 비밀번호 한 번 더{" "}
            <input
              type="password"
              autoComplete="new-password"
              value={again}
              onChange={(event) => setAgain(event.target.value)}
              required
            />
          </label>
        </p>
        <p>
          <button type="submit" disabled={busy}>
            비밀번호 바꾸기
          </button>
        </p>
      </form>
      {error && <p role="alert">{error}</p>}
      {done && <p role="status">비밀번호를 바꿨습니다.</p>}
    </section>
  );
}
