import { useEffect, useRef, useState } from "react";
import { Link, useLocation } from "react-router";
import { api } from "./api/client";
import { CONNECTION_FAILED, messageOf } from "./api/problem";
import type { components } from "./api/schema";

// AI 도우미 (기능 7-2 ~ 7-4, D2 AD-618, AD-622, AD-623, 카드 N-03): 화면의 오른쪽에 여닫는 칸.
//
// 보던 화면은 그대로 두고 옆에서 묻는다. 화면은 물음과 앞의 대화를 서버에 보내고, 서버가 준 답을 그대로 보인다.
// 답은 둘이다 (D2 AD-624): 자료 (서버가 데이터베이스에서 읽어 그대로 실은 것)와 설명 (AI 가 그 자료를 말로 푼 글. 서버가
// 자료와 대조해 지난 것만 온다). 자료를 설명의 위에 둔다. 화면은 답을 고치지도, 자료를 세거나 줄 세우지도 않는다. 대화는 이 칸이 들고 있는 동안만 있다 (서버는 저장하지 않는다).
// 서버가 AI 도우미를 켜지 않았으면 (기본) 이 칸과 단추는 없다.

type Event = components["schemas"]["AssistantEvent"];
type Fact = components["schemas"]["AssistantFact"];
type QuestionId = NonNullable<components["schemas"]["AssistantQuestion"]["questionId"]>;
type ScreenName = components["schemas"]["AssistantQuestion"]["screen"];

// 조치 화면이 근거와 이력을 연 조치를 알리는 신호. "이 조치"가 무엇인지를 칸이 안다.
export const ASSISTANT_FOCUS = "tabnit:assistant-focus";

// asOf: 그 화면이 보고 있는 조회 시점 (서버가 답한 날). 주면 AI 도우미가 같은 날의 자료를 읽는다.
type Focus = { id: string; asOf?: string };

// 마지막으로 알린 것과 그것을 알린 화면의 주소. 칸이 아직 듣고 있지 않을 때 (화면이 먼저 뜬다) 알린 것도 놓치지 않는다.
let announced: { path: string; focus: Focus | null } = { path: "", focus: null };

function announcedFor(path: string): Focus | null {
  return announced.path === path ? announced.focus : null;
}

// Pack 을 주소에 두지 않는 화면 (Pack 정의, 용어 사전)이 고른 Pack 을 칸에 알린다. 열어 둔 것과 같이 주소와 함께 들어 둔다.
export const ASSISTANT_PACK = "tabnit:assistant-pack";

let announcedPack: { path: string; packId: string } = { path: "", packId: "" };

function announcedPackFor(path: string): string {
  return announcedPack.path === path ? announcedPack.packId : "";
}

export function announcePack(packId: string) {
  announcedPack = { path: window.location.pathname, packId };
  window.dispatchEvent(new CustomEvent<string>(ASSISTANT_PACK, { detail: packId }));
}

export function announceFocus(id: string | null, asOf?: string) {
  announced = { path: window.location.pathname, focus: id === null ? null : { id, ...(asOf ? { asOf } : {}) } };
  window.dispatchEvent(new CustomEvent<Focus | null>(ASSISTANT_FOCUS, { detail: id === null ? null : { id, ...(asOf ? { asOf } : {}) } }));
}

// 답하는 화면과 그 화면의 물음의 보기 (D2 AD-618: 대표가 화면마다 고른 것의 앞의 셋). 서버가 답하는 화면과 같아야 한다.
// 보기의 물음은 정해진 물음이다: 무엇을 읽을지를 서버가 정해 두었다 (id 를 함께 보낸다).
// focus: 그 화면에서 열어 둔 것을 부르는 말. needs: 묻기 전에 화면에서 무엇이 있어야 하는가. pack 은 고른 Pack, focus 는
// 열어 둔 것 (그것의 Pack 으로 묻는다), none 은 아무것도 (운영 화면: 사용 설명서만 읽는다).
const USAGE = "이 화면에서 무엇을 하나요?";

const SCREENS: Record<
  string,
  { name: ScreenName; label: string; focus: string; needs: "pack" | "focus" | "none"; examples: { id: QuestionId; text: string; opened?: boolean }[] }
> = {
  "/dashboard": {
    name: "dashboard",
    label: "대시보드",
    focus: "Pack",
    needs: "pack",
    examples: [
      { id: "dashboard.first", text: "지금 내가 먼저 봐야 할 것은 무엇인가요?" },
      { id: "dashboard.recent", text: "최근에 어떤 판이 들어왔나요?" },
      { id: "dashboard.usage", text: USAGE },
    ],
  },
  "/contract": {
    name: "contract",
    label: "데이터 계약",
    focus: "견준 결과",
    needs: "none",
    examples: [
      // 견준 뒤에만 나온다: 열어 둔 것이 방금 견준 결과다 (서버가 30분 동안 기억한다).
      { id: "contract.result", text: "이 견준 결과에서 무엇이 깨지나요?", opened: true },
      { id: "contract.spec", text: "제품의 API 규격에 무엇이 있나요?" },
      { id: "contract.verdict", text: "견준 결과의 통과와 경고는 무슨 뜻인가요?" },
      { id: "contract.usage", text: USAGE },
    ],
  },
  "/audit": { name: "audit", label: "감사 기록", focus: "", needs: "none", examples: [{ id: "audit.usage", text: USAGE }] },
  "/users": { name: "users", label: "사용자", focus: "", needs: "none", examples: [{ id: "users.usage", text: USAGE }] },
  "/sources": { name: "sources", label: "소스", focus: "", needs: "none", examples: [{ id: "sources.usage", text: USAGE }] },
  "/mock-mails": { name: "mockMails", label: "모의 발송함", focus: "", needs: "none", examples: [{ id: "mockMails.usage", text: USAGE }] },
  "/backups": { name: "backups", label: "백업", focus: "", needs: "none", examples: [{ id: "backups.usage", text: USAGE }] },
  "/actions": {
    name: "actions",
    label: "조치",
    focus: "조치",
    needs: "pack",
    examples: [
      { id: "actions.why", text: "이 조치는 왜 생겼나요?" },
      { id: "actions.due", text: "이 조치의 기한과 우선순위는 어떻게 정해졌나요?" },
      { id: "actions.mine", text: "내가 먼저 처리할 조치는 무엇인가요?" },
      { id: "actions.usage", text: USAGE },
    ],
  },
  "/changes": {
    name: "changes",
    label: "변동 감지",
    focus: "판",
    needs: "pack",
    examples: [
      { id: "changes.recent", text: "최근에 들어온 판에서 무엇이 바뀌었나요?" },
      { id: "changes.failed", text: "처리에 실패한 변동이 있나요? 왜 실패했나요?" },
      { id: "changes.events", text: "어떤 변동에서 조치가 생겼나요?" },
      { id: "changes.usage", text: USAGE },
    ],
  },
  "/impact": {
    name: "impact",
    label: "영향 범위",
    focus: "변동",
    needs: "focus",
    examples: [
      { id: "impact.scope", text: "영향 대상은 어떤 길로 영향을 받나요?" },
      { id: "impact.actions", text: "이 변동으로 어떤 조치가 생겼나요?" },
      { id: "impact.usage", text: USAGE },
    ],
  },
  // 수신함은 Pack 도 열어 둔 것도 없이 묻는다 (needs 가 none 이다): 묻는 사람의 알림을 읽는다. "이 알림"의 물음은 알림의 내용을
  // 열어야 답한다 (열지 않았으면 서버가 무엇을 하면 되는지 알린다).
  "/inbox": {
    name: "inbox",
    label: "수신함",
    focus: "알림",
    needs: "none",
    examples: [
      { id: "inbox.unread", text: "안 읽은 알림을 요약해 주세요" },
      { id: "inbox.why", text: "이 알림은 왜 왔나요?" },
      { id: "inbox.todo", text: "이 알림으로 내가 할 일은 무엇인가요?" },
      { id: "inbox.usage", text: USAGE },
    ],
  },
  "/pack-definition": {
    name: "definition",
    label: "Pack 정의",
    focus: "Pack",
    needs: "pack",
    examples: [
      { id: "definition.overview", text: "이 Pack 은 무엇을 다루나요?" },
      { id: "definition.types", text: "이 Pack 의 유형과 관계는 무슨 뜻인가요?" },
      { id: "definition.inputs", text: "입력 자료는 어떤 파일을 받나요?" },
      { id: "definition.usage", text: USAGE },
    ],
  },
  "/glossary": {
    name: "glossary",
    label: "용어 사전",
    focus: "Pack",
    needs: "pack",
    examples: [
      { id: "glossary.terms", text: "이 Pack 의 용어를 설명해 주세요" },
      { id: "glossary.rules", text: "이 Pack 에는 어떤 규칙이 있나요?" },
      { id: "glossary.product", text: "제품의 용어 (판, 변동, 조회 시점)는 무슨 뜻인가요?" },
      { id: "glossary.usage", text: USAGE },
    ],
  },
  "/relations": {
    name: "relations",
    label: "관계 지도",
    focus: "개체",
    needs: "focus",
    examples: [
      { id: "relations.neighbors", text: "이 개체는 무엇과 이어져 있나요?" },
      { id: "relations.about", text: "이 개체에 대해 알려 주세요" },
      { id: "relations.impact", text: "이 개체가 바뀌면 무엇이 영향을 받나요?" },
      { id: "relations.usage", text: USAGE },
    ],
  },
  // 규칙 워크벤치: 열어 둔 것은 고치려고 연 규칙이다. 검토의 물음은 규칙을 열지 않아도 묻는다.
  "/rule-workbench": {
    name: "workbench",
    label: "규칙 워크벤치",
    focus: "규칙",
    needs: "pack",
    examples: [
      { id: "workbench.rule", text: "이 규칙은 언제 무엇을 만드나요?" },
      { id: "workbench.actions", text: "이 규칙으로 지금까지 어떤 조치가 나왔나요?" },
      { id: "workbench.review", text: "이 검토에서 무엇이 걸렸나요?" },
      { id: "workbench.usage", text: USAGE },
    ],
  },
  // 문서 (문서 통합을 켠 설치에만 있는 화면): 열어 둔 것은 상세를 연 문서다.
  "/documents": {
    name: "documents",
    label: "문서",
    focus: "문서",
    needs: "pack",
    examples: [
      { id: "documents.about", text: "이 문서는 무엇을 다루나요?" },
      { id: "documents.stale", text: "이 문서는 왜 낡았다고 나오나요?" },
      { id: "documents.revisions", text: "개정 사이에 무엇이 달라졌나요?" },
      { id: "documents.usage", text: USAGE },
    ],
  },
};


type Said =
  | { role: "user"; text: string }
  | { role: "assistant"; text: string | null; answer: Event };

type Status = { kind: "idle" } | { kind: "running"; reading: string[] } | { kind: "failed"; message: string };

// 근거가 가리키는 화면으로 가는 길. 그 화면이 주소에서 읽는 값만 싣는다.
function linkOf(source: Fact): string {
  const pack = `packId=${encodeURIComponent(source.packId ?? "")}`;
  switch (source.kind) {
    case "action":
    case "actions":
      return `/actions?${pack}`;
    case "notifications":
    case "notification":
      return "/inbox";
    case "impactScope":
      return source.id ? `/impact?changeEventId=${encodeURIComponent(source.id)}` : "/impact";
    case "editions":
    case "edition":
    case "unprocessedChanges":
    case "changeEvents":
      return `/changes?${pack}`;
    case "manual":
      return "#";
    case "apiContract":
    case "apiContractComparison":
      return "/contract";
    case "entities":
    case "rules":
    case "inputSources":
    case "ontology":
      return `/pack-definition?${pack}`;
    case "entityAttributes":
    case "relations":
    case "relationPath":
    case "impact":
      return source.id ? `/relations?entityId=${encodeURIComponent(source.id)}` : "/relations";
    case "rule":
      return `/pack-definition?${pack}`;
    case "workbenchRule":
    case "ruleDraft":
      return "/rule-workbench";
    case "documents":
    case "document":
    case "documentFragments":
    case "documentSearch":
      return "/documents";
  }
}

export function Assistant({ open, onClose }: { open: boolean; onClose: () => void }) {
  const location = useLocation();
  const screen = SCREENS[location.pathname] ?? null;
  // 고른 Pack: 주소에 있으면 그것, 없으면 그 화면이 알린 것.
  const [told, setTold] = useState(() => announcedPackFor(location.pathname));
  const packId = new URLSearchParams(location.search).get("packId") ?? told;
  const [focus, setFocus] = useState<Focus | null>(() => announcedFor(location.pathname));
  const [said, setSaid] = useState<Said[]>([]);
  const [draft, setDraft] = useState("");
  const [status, setStatus] = useState<Status>({ kind: "idle" });
  const running = useRef<AbortController | null>(null);

  useEffect(() => {
    const heard = (event: globalThis.Event) => setFocus((event as CustomEvent<Focus | null>).detail);
    window.addEventListener(ASSISTANT_FOCUS, heard);
    return () => window.removeEventListener(ASSISTANT_FOCUS, heard);
  }, []);
  // 다른 화면으로 옮기면 열어 둔 것은 그 화면의 것이 아니다. 대화는 이어진다.
  useEffect(() => setFocus(announcedFor(location.pathname)), [location.pathname]);
  useEffect(() => {
    const heard = (event: globalThis.Event) => setTold((event as CustomEvent<string>).detail);
    window.addEventListener(ASSISTANT_PACK, heard);
    return () => window.removeEventListener(ASSISTANT_PACK, heard);
  }, []);
  useEffect(() => setTold(announcedPackFor(location.pathname)), [location.pathname]);
  // 칸이 사라질 때 기다리던 물음을 그만둔다.
  useEffect(() => () => running.current?.abort(), []);

  if (!open) {
    return null;
  }
  // 물을 수 있는가: Pack 을 고르는 화면이면 Pack 이, 아니면 열어 둔 것이 있어야 한다.
  const ready = screen !== null && (screen.needs === "pack" ? packId !== "" : screen.needs === "focus" ? focus !== null : true);

  async function ask(question: string, questionId?: QuestionId) {
    if (!screen || !ready || question.trim() === "" || status.kind === "running") {
      return;
    }
    // 설명이 없는 답 (자료만 온 답)은 앞의 대화로 보내지 않는다.
    const history = said
      .filter((one) => one.text !== null && one.text !== "")
      .slice(-20)
      .map((one) => ({ role: one.role, content: (one.text ?? "").slice(0, 8000) }));
    setSaid((current) => [...current, { role: "user", text: question.trim() }]);
    setDraft("");
    setStatus({ kind: "running", reading: [] });
    const controller = new AbortController();
    running.current = controller;
    try {
      const { data, error, response } = await api.POST("/api/v1/assistant-answers", {
        body: {
          screen: screen.name,
          ...(packId && screen.needs !== "none" ? { packId } : {}),
          ...(focus ? { focusId: focus.id } : {}),
          ...(focus?.asOf ? { asOf: focus.asOf } : {}),
          history,
          question: question.trim(),
          ...(questionId ? { questionId } : {}),
        },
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
          setSaid((current) => [...current, { role: "assistant", text: event.text ?? null, answer: event }]);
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
        <small>자료는 데이터베이스와 사용 설명서에서 읽은 그대로이고, 설명은 AI 의 글입니다. 읽기만 합니다: 바꾸는 일은 화면에서 직접 하세요.</small>
      </p>
      {!screen && <p data-testid="assistant-unsupported">이 화면에서는 답하지 않습니다. 다른 화면에서 물어 주세요.</p>}
      {screen && !ready && (
        <p data-testid="assistant-no-pack">{screen.needs === "pack" ? "먼저 화면에서 Pack 을 고르세요." : `먼저 화면에서 ${screen.focus}${screen.focus === "변동" ? "을" : "를"} 여세요.`}</p>
      )}
      {screen && ready && (
        <>
          <p className="assistant-context" data-testid="assistant-context">
            <small>
              {screen.label} 화면
              {packId && screen.needs !== "none" ? ` · Pack ${packId}` : ""}
              {focus ? (screen.name === "contract" ? " · 방금 견준 결과" : ` · 열어 둔 ${screen.focus} ${focus.id}`) : ""}
              {focus?.asOf ? ` · 조회 시점 ${focus.asOf}` : ""}
            </small>
          </p>
          <div className="assistant-talk" aria-live="polite">
            {said.length === 0 && status.kind === "idle" && (
              <ul className="assistant-examples" aria-label="물음의 보기">
                {screen.examples.filter((example) => !example.opened || focus !== null).map((example) => (
                  <li key={example.id}>
                    <button type="button" onClick={() => void ask(example.text, example.id)}>
                      {example.text}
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
                  {(one.answer.facts ?? []).length > 0 && (
                    <section aria-label="자료" className="assistant-facts">
                      <p>
                        <small>
                          {(one.answer.facts ?? []).every((fact) => fact.kind === "manual")
                            ? "자료 (사용 설명서에서 읽은 그대로"
                            : "자료 (데이터베이스에서 읽은 그대로"}
                          {one.answer.basis?.packId ? `. Pack ${one.answer.basis.packId} ${one.answer.basis.packVersion ?? ""}` : ""}
                          {one.answer.basis?.asOf ? `, 조회 시점 ${one.answer.basis.asOf}` : ""})
                        </small>
                      </p>
                      {(one.answer.facts ?? []).map((fact, at) => (
                        <div key={at} className="assistant-fact" data-testid="assistant-fact">
                          <p>
                            {fact.kind === "manual" ? <strong>{fact.title}</strong> : <Link to={linkOf(fact)}>{fact.title}</Link>}
                            {fact.refused && <small> (읽지 못함)</small>}
                          </p>
                          {fact.fields.length > 0 && (
                            <dl>
                              {fact.fields.map((field, row) => (
                                <div key={row}>
                                  <dt>{field.label}</dt>
                                  <dd>{field.value}</dd>
                                </div>
                              ))}
                            </dl>
                          )}
                          {fact.lines.length > 0 && (
                            <ul>
                              {fact.lines.map((line, row) => (
                                <li key={row}>{line}</li>
                              ))}
                            </ul>
                          )}
                        </div>
                      ))}
                    </section>
                  )}
                  {one.text !== null && (
                    <section aria-label="설명">
                      <p>
                        <small>설명 (AI {one.answer.modelName} 의 글. 수, 날짜, 식별자, 따옴표의 글만 위의 자료와 대조했습니다)</small>
                      </p>
                      <p className="assistant-text">{one.text}</p>
                    </section>
                  )}
                  {one.answer.notice && <p role="note">{one.answer.notice}</p>}
                  {one.answer.cutShort && <p role="note">한도를 넘어 더 읽지 못했습니다. 읽은 데까지의 답입니다.</p>}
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
