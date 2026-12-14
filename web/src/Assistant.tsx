import { useEffect, useRef, useState } from "react";
import { Link, useLocation } from "react-router";
import { api } from "./api/client";
import { CONNECTION_FAILED, messageOf } from "./api/problem";
import type { components } from "./api/schema";

// AI 도우미 (기능 7-2 ~ 7-4, D2 AD-618, AD-622, AD-623, 카드 N-03): 화면의 오른쪽에 여닫는 칸.
//
// 보던 화면은 그대로 두고 옆에서 묻는다. 화면은 물음과 앞의 대화를 서버에 보내고, 서버가 준 답과 근거를 그대로 보인다:
// 화면은 답을 고치지도, 근거를 세거나 줄 세우지도 않는다. 대화는 이 칸이 들고 있는 동안만 있다 (서버는 저장하지 않는다).
// 서버가 AI 도우미를 켜지 않았으면 (기본) 이 칸과 단추는 없다.

type Event = components["schemas"]["AssistantEvent"];
type Source = components["schemas"]["AssistantSource"];
type ScreenName = components["schemas"]["AssistantQuestion"]["screen"];

// 조치 화면이 근거와 이력을 연 조치를 알리는 신호. "이 조치"가 무엇인지를 칸이 안다.
export const ASSISTANT_FOCUS = "tabnit:assistant-focus";

export function announceFocus(id: string | null) {
  window.dispatchEvent(new CustomEvent<string | null>(ASSISTANT_FOCUS, { detail: id }));
}

// 답하는 화면과 그 화면의 물음의 보기 (D2 AD-618: 대표가 화면마다 고른 것의 앞의 셋). 서버가 답하는 화면과 같아야 한다.
const SCREENS: Record<string, { name: ScreenName; label: string; examples: string[] }> = {
  "/actions": {
    name: "actions",
    label: "조치",
    examples: ["이 조치는 왜 생겼나요?", "이 조치의 기한과 우선순위는 어떻게 정해졌나요?", "내가 먼저 처리할 조치는 무엇인가요?"],
  },
};

type Said =
  | { role: "user"; text: string }
  | { role: "assistant"; text: string; answer: Event };

type Status = { kind: "idle" } | { kind: "running"; reading: string[] } | { kind: "failed"; message: string };

// 근거가 가리키는 화면으로 가는 길. 그 화면이 주소에서 읽는 값만 싣는다.
function linkOf(source: Source): string {
  const pack = `packId=${encodeURIComponent(source.packId)}`;
  switch (source.kind) {
    case "action":
    case "actions":
      return `/actions?${pack}`;
    case "impactScope":
      return source.id ? `/impact?changeEventId=${encodeURIComponent(source.id)}` : "/impact";
    case "changeEvents":
      return `/changes?${pack}`;
    case "rule":
      return `/pack-definition?${pack}`;
  }
}

export function Assistant({ open, onClose }: { open: boolean; onClose: () => void }) {
  const location = useLocation();
  const screen = SCREENS[location.pathname] ?? null;
  const packId = new URLSearchParams(location.search).get("packId") ?? "";
  const [focus, setFocus] = useState<string | null>(null);
  const [said, setSaid] = useState<Said[]>([]);
  const [draft, setDraft] = useState("");
  const [status, setStatus] = useState<Status>({ kind: "idle" });
  const running = useRef<AbortController | null>(null);

  useEffect(() => {
    const heard = (event: globalThis.Event) => setFocus((event as CustomEvent<string | null>).detail);
    window.addEventListener(ASSISTANT_FOCUS, heard);
    return () => window.removeEventListener(ASSISTANT_FOCUS, heard);
  }, []);
  // 다른 화면으로 옮기면 열어 둔 것은 그 화면의 것이 아니다. 대화는 이어진다.
  useEffect(() => setFocus(null), [location.pathname]);
  // 칸이 사라질 때 기다리던 물음을 그만둔다.
  useEffect(() => () => running.current?.abort(), []);

  if (!open) {
    return null;
  }

  async function ask(question: string) {
    if (!screen || !packId || question.trim() === "" || status.kind === "running") {
      return;
    }
    const history = said.slice(-20).map((one) => ({ role: one.role, content: one.text.slice(0, 8000) }));
    setSaid((current) => [...current, { role: "user", text: question.trim() }]);
    setDraft("");
    setStatus({ kind: "running", reading: [] });
    const controller = new AbortController();
    running.current = controller;
    try {
      const { data, error, response } = await api.POST("/api/v1/assistant-answers", {
        body: { screen: screen.name, packId, ...(focus ? { focusId: focus } : {}), history, question: question.trim() },
        parseAs: "stream",
        signal: controller.signal,
      });
      if (!data) {
        setStatus({ kind: "failed", message: messageOf(error, response.status) });
        return;
      }
      // 답은 줄마다 JSON 하나다: 읽는 중의 줄이 오다가 마지막 줄이 답이거나 실패다.
      const reader = (data as unknown as ReadableStream<Uint8Array>).getReader();
      const decoder = new TextDecoder();
      let pending = "";
      let finished = false;
      const take = (line: string) => {
        if (line.trim() === "") {
          return;
        }
        const event = JSON.parse(line) as Event;
        if (event.type === "reading") {
          setStatus((current) => (current.kind === "running" ? { kind: "running", reading: [...current.reading, event.label ?? ""] } : current));
        } else if (event.type === "answer") {
          finished = true;
          setSaid((current) => [...current, { role: "assistant", text: event.text ?? "", answer: event }]);
          setStatus({ kind: "idle" });
        } else {
          finished = true;
          setStatus({ kind: "failed", message: event.message ?? CONNECTION_FAILED });
        }
      };
      for (;;) {
        const { value, done } = await reader.read();
        if (done) {
          break;
        }
        pending += decoder.decode(value, { stream: true });
        const lines = pending.split("\n");
        pending = lines.pop() ?? "";
        lines.forEach(take);
      }
      take(pending + decoder.decode());
      if (!finished) {
        setStatus({ kind: "failed", message: "답이 끝나기 전에 연결이 끊겼습니다. 다시 물어 주세요." });
      }
    } catch {
      setStatus(controller.signal.aborted ? { kind: "idle" } : { kind: "failed", message: CONNECTION_FAILED });
    } finally {
      if (running.current === controller) {
        running.current = null;
      }
    }
  }

  const last = said[said.length - 1];
  const followUps = status.kind === "idle" && last?.role === "assistant" ? (last.answer.followUps ?? []) : [];
  return (
    <aside className="assistant" aria-label="AI 도우미" data-testid="assistant">
      <div className="assistant-head">
        <h2>AI 도우미</h2>
        <button type="button" onClick={onClose}>
          닫기
        </button>
      </div>
      <p className="assistant-note">
        <small>AI 의 답입니다. 근거를 확인하세요. 읽기만 합니다: 바꾸는 일은 화면에서 직접 하세요.</small>
      </p>
      {!screen && <p data-testid="assistant-unsupported">이 화면에서는 아직 답하지 않습니다. 조치 화면에서 물어 주세요.</p>}
      {screen && !packId && <p data-testid="assistant-no-pack">먼저 화면에서 Pack 을 고르세요.</p>}
      {screen && packId && (
        <>
          <p className="assistant-context" data-testid="assistant-context">
            <small>
              {screen.label} 화면 · Pack {packId}
              {focus ? ` · 열어 둔 조치 ${focus}` : ""}
            </small>
          </p>
          <div className="assistant-talk" aria-live="polite">
            {said.length === 0 && status.kind === "idle" && (
              <ul className="assistant-examples" aria-label="물음의 보기">
                {screen.examples.map((example) => (
                  <li key={example}>
                    <button type="button" onClick={() => void ask(example)}>
                      {example}
                    </button>
                  </li>
                ))}
              </ul>
            )}
            {said.map((one, index) =>
              one.role === "user" ? (
                <p key={index} className="assistant-question" data-testid="assistant-question">
                  {one.text}
                </p>
              ) : (
                <div key={index} className="assistant-answer" data-testid="assistant-answer">
                  <p className="assistant-text">{one.text}</p>
                  {one.answer.notice && <p role="note">{one.answer.notice}</p>}
                  {one.answer.cutShort && <p role="note">한도를 넘어 더 읽지 못했습니다. 읽은 데까지의 답입니다.</p>}
                  {(one.answer.sources ?? []).length > 0 && (
                    <>
                      <p>
                        <small>읽은 것 (모델 {one.answer.modelName})</small>
                      </p>
                      <ul aria-label="읽은 것">
                        {(one.answer.sources ?? []).map((source, at) => (
                          <li key={at}>
                            <Link to={linkOf(source)}>{source.label}</Link>
                            {source.refused && <small> (읽지 못함)</small>}
                          </li>
                        ))}
                      </ul>
                    </>
                  )}
                </div>
              ),
            )}
            {status.kind === "running" && (
              <div role="status" data-testid="assistant-reading">
                <p>답을 만드는 중입니다…</p>
                <ul>
                  {status.reading.map((label, index) => (
                    <li key={index}>{label}</li>
                  ))}
                </ul>
                <button type="button" onClick={() => running.current?.abort()}>
                  그만두기
                </button>
              </div>
            )}
            {status.kind === "failed" && <p role="alert">{status.message}</p>}
            {followUps.length > 0 && (
              <ul className="assistant-examples" aria-label="이어서 물을 것">
                {followUps.map((next) => (
                  <li key={next}>
                    <button type="button" onClick={() => void ask(next)}>
                      {next}
                    </button>
                  </li>
                ))}
              </ul>
            )}
          </div>
          <form
            className="assistant-form"
            onSubmit={(event) => {
              event.preventDefault();
              void ask(draft);
            }}
          >
            <label htmlFor="assistant-draft">물음</label>
            <textarea id="assistant-draft" rows={3} maxLength={2000} value={draft} onChange={(event) => setDraft(event.target.value)} />
            <button type="submit" disabled={draft.trim() === "" || status.kind === "running"}>
              묻기
            </button>
          </form>
        </>
      )}
    </aside>
  );
}
