import { type FormEvent, useContext, useEffect, useRef, useState } from "react";
import { api, type PackDefinition, type PackSummary } from "../api/client";
import type { components } from "../api/schema";
import { CONNECTION_FAILED, messageOf } from "../api/problem";
import { can } from "../roles";
import { SessionContext } from "../session";
import { formatInstant } from "../time";
import { DocumentLinkSuggestions } from "./DocumentLinkSuggestions";
import { EntityName } from "./EntityName";

// 관계의 제안 (카드 N-06, AI 기능의 7-5. D7 10-3절, D2 AD-626). 관계 지도 화면의 한 칸이다.
// 서버의 suggestRelations, listRelationSuggestions, decideRelationSuggestion (docs/api/openapi.yaml) 을 부른다.
//
// AI 가 관계로 보이는 개체의 쌍을 찾아 제안하고, 사람이 확인한 것만 관계로 등록된다. 제안은 관계가 아니다.
// 찾는 바탕은 셋이다 (설계 문서 4절): 개체의 글, 사람이 붙여 넣은 글 (같은 주소에 text 를 실어 보낸다. 서버도 화면도
// 그 글을 저장하지 않는다), 문서의 글 (문서 통합이 켜져 있을 때만. 문서와 개체의 연결의 제안이다: DocumentLinkSuggestions).
//
// 이 화면은 계산하지 않는다.
// - 무엇을 받고 무엇을 버리는지, 무엇이 이미 있는 쌍인지는 서버가 정한다. 화면은 서버가 준 제안과 수를 그대로 보인다.
// - 제안의 차례는 서버가 준 것이다 (넣은 차례). 다시 정렬하지 않는다. 목록은 서버가 나눠 준 대로 쪽으로 넘긴다
//   (전체 수, 자리, 쪽의 크기는 서버가 준 값이다).
// - 붙여 넣은 글의 한도는 설치 설정이라 화면이 정하지 않는다: 글자 수만 보이고, 넘는지는 서버가 정해 알린다.
// - 모델 자리가 꺼져 있으면 (기본) 이 칸이 보이지 않는다. 청하고 정하는 단추는 판을 올리는 권한이 있는 사람에게만 보인다.
//   그래도 최종 확인은 서버가 한다.

type Suggestion = components["schemas"]["RelationSuggestion"];
type Result = components["schemas"]["RelationSuggestionResult"];

type Packs = { kind: "loading" } | { kind: "loaded"; packs: PackSummary[] } | { kind: "failed"; message: string };

type List =
  | { kind: "idle" }
  | { kind: "loading" }
  | { kind: "loaded"; suggestions: Suggestion[]; total: number; offset: number; limit: number }
  | { kind: "failed"; message: string };

type Outcome = { kind: "idle" } | { kind: "running" } | { kind: "done"; message: string } | { kind: "failed"; message: string };

// 찾는 바탕. 문서의 글은 서버의 다른 주소 (문서의 연결의 제안)를 쓴다.
type Basis = "ENTITY_TEXT" | "PASTED_TEXT" | "DOCUMENT_TEXT";

const STATUS: Record<string, string> = { PENDING: "확인을 기다림", CONFIRMED: "확인함", REJECTED: "물리침" };

export function RelationSuggestionsPanel({ asOf }: { asOf: string }) {
  const session = useContext(SessionContext);
  const enabled = session?.documentModelEnabled ?? false;
  const canWrite = can(session, "EDITION_WRITE");

  const [packs, setPacks] = useState<Packs>({ kind: "loading" });
  const [packId, setPackId] = useState("");
  const [definition, setDefinition] = useState<PackDefinition | null>(null);
  const [relationType, setRelationType] = useState("");
  const [basis, setBasis] = useState<Basis>("ENTITY_TEXT");
  const [pasted, setPasted] = useState("");
  const [list, setList] = useState<List>({ kind: "idle" });
  const [outcome, setOutcome] = useState<Outcome>({ kind: "idle" });
  const [notes, setNotes] = useState<Record<string, string>>({});
  // 쪽을 넘기는 중인가, 넘기지 못했으면 그 까닭. 청하고 정한 결과의 알림 (outcome)과 따로 둔다: 서로 덮지 않는다.
  const [turning, setTurning] = useState<{ kind: "idle" } | { kind: "running" } | { kind: "failed"; message: string }>({ kind: "idle" });
  // 늦게 온 답이 새 답을 덮지 않게 한다.
  const latest = useRef(0);

  useEffect(() => {
    if (!enabled) {
      return;
    }
    let current = true;
    void (async () => {
      try {
        const { data, error, response } = await api.GET("/api/v1/packs");
        if (current) {
          setPacks(data ? { kind: "loaded", packs: data.packs } : { kind: "failed", message: messageOf(error, response.status) });
        }
      } catch {
        if (current) {
          setPacks({ kind: "failed", message: CONNECTION_FAILED });
        }
      }
    })();
    return () => {
      current = false;
      latest.current++;
    };
  }, [enabled]);

  if (!enabled) {
    return null;
  }

  // 붙여 넣은 글의 글자 수 (서버와 같이 코드 포인트로 센다). 글을 자르지 않는다: 한도를 넘는지는 서버가 정해 알린다.
  const pastedChars = Array.from(pasted).length;

  // 그 Pack 의 제안의 한 쪽을 받는다. 답을 받지 못하면 null 이다 (부른 쪽이 알림을 정한다).
  async function page(pack: string, offset: number) {
    return api.GET("/api/v1/relation-suggestions", { params: { query: { packId: pack, ...(offset > 0 ? { offset } : {}) } } });
  }

  // 쪽을 넘긴다. 받지 못하면 보던 쪽을 그대로 두고 까닭을 알린다.
  async function turnTo(offset: number) {
    const turn = ++latest.current;
    setTurning({ kind: "running" });
    try {
      const listed = await page(packId, offset);
      if (turn !== latest.current) {
        return;
      }
      if (listed.data) {
        setList({ kind: "loaded", ...listed.data });
        setTurning({ kind: "idle" });
      } else {
        setTurning({ kind: "failed", message: messageOf(listed.error, listed.response.status) });
      }
    } catch {
      if (turn === latest.current) {
        setTurning({ kind: "failed", message: CONNECTION_FAILED });
      }
    }
  }

  // Pack 을 고르면 그 Pack 의 관계 유형과 제안을 받는다.
  async function choose(next: string) {
    const turn = ++latest.current;
    setPackId(next);
    setDefinition(null);
    setRelationType("");
    setOutcome({ kind: "idle" });
    setTurning({ kind: "idle" });
    if (!next) {
      setList({ kind: "idle" });
      return;
    }
    setList({ kind: "loading" });
    try {
      const [defined, listed] = await Promise.all([
        api.GET("/api/v1/pack-definition", { params: { query: { packId: next } } }),
        page(next, 0),
      ]);
      if (turn !== latest.current) {
        return;
      }
      setDefinition(defined.data ?? null);
      // 정의를 받지 못하면 관계 유형을 고를 수 없다: 그렇다고 알린다.
      if (!defined.data) {
        setOutcome({ kind: "failed", message: messageOf(defined.error, defined.response.status) });
      }
      setList(
        listed.data
          ? { kind: "loaded", ...listed.data }
          : { kind: "failed", message: messageOf(listed.error, listed.response.status) },
      );
    } catch {
      if (turn === latest.current) {
        setList({ kind: "failed", message: CONNECTION_FAILED });
      }
    }
  }

  function describe(result: Result): string {
    return (
      `조회 시점 ${result.asOf} 의 자료로 모델 (${result.modelName})에 ${result.requestCount}번 물어 ${result.acceptedCount}건을 제안으로 넣었습니다. ` +
      `넣지 않은 것: 이미 있는 쌍 ${result.discardedExisting}건, 근거가 글에 없는 것 ${result.discardedMissingEvidence}건, ` +
      `보낸 것에 없는 개체 ${result.discardedUnknownEntity}건, 꼴이 틀린 것 ${result.discardedMalformed}건.`
    );
  }

  async function suggest(event: FormEvent) {
    event.preventDefault();
    // 문서의 글은 이 주소로 청하지 않는다 (아래의 칸이 청한다). 붙여 넣은 글은 아무것도 없으면 보내지 않는다.
    // 빈칸뿐인 글이 빈 글인지, 한도를 넘는지는 서버가 정한다 (화면과 서버가 다르게 보면 막을 것과 받을 것이 어긋난다).
    if (!packId || !relationType || basis === "DOCUMENT_TEXT" || (basis === "PASTED_TEXT" && pasted.length === 0)) {
      return;
    }
    const turn = ++latest.current;
    // 넣은 것이 없을 때 그대로 둘 쪽: 보던 쪽이다.
    const shown = list.kind === "loaded" ? list.offset : 0;
    setOutcome({ kind: "running" });
    try {
      const { data, error, response } = await api.POST("/api/v1/relation-suggestions", {
        // 조회 시점을 비웠으면 보내지 않는다: 서버가 오늘로 정하고 답에 그 날을 싣는다.
        // 붙여 넣은 글은 적은 그대로 보낸다 (서버가 근거의 구절을 그 글에서 글자 그대로 찾는다).
        body: { packId, relationType, ...(asOf ? { asOf } : {}), ...(basis === "PASTED_TEXT" ? { text: pasted } : {}) },
      });
      if (turn !== latest.current) {
        return;
      }
      if (data) {
        // 답의 제안은 첫 쪽이다. 새 제안은 목록의 끝에 든다 (넣은 차례): 넣은 것이 있으면 첫 새 제안이 든 쪽을, 없으면 보던 쪽을
        // 보인다 (넣은 것이 없는데 쪽을 옮기지 않는다). 자리는 서버가 준 전체 수, 넣은 수, 쪽의 크기로 정한다.
        const target =
          data.acceptedCount > 0 ? Math.floor(Math.max(0, data.total - data.acceptedCount) / data.limit) * data.limit : shown;
        setOutcome({ kind: "done", message: describe(data) });
        setTurning({ kind: "idle" });
        if (target === 0) {
          setList({ kind: "loaded", suggestions: data.suggestions, total: data.total, offset: data.offset, limit: data.limit });
        } else {
          // 그 쪽을 받지 못하면 첫 쪽을 보이고, 새 제안이 어디에 있는지 알린다.
          const hint = data.acceptedCount > 0 ? " 새 제안은 목록의 끝에 있습니다: 다음 제안으로 넘겨 보세요." : "";
          const first = () => {
            setList({ kind: "loaded", suggestions: data.suggestions, total: data.total, offset: data.offset, limit: data.limit });
            setOutcome({ kind: "done", message: describe(data) + hint });
          };
          try {
            const listed = await page(packId, target);
            if (turn === latest.current) {
              if (listed.data) {
                setList({ kind: "loaded", ...listed.data });
              } else {
                first();
              }
            }
          } catch {
            if (turn === latest.current) {
              first();
            }
          }
        }
      } else {
        setOutcome({ kind: "failed", message: messageOf(error, response.status) });
      }
    } catch {
      if (turn === latest.current) {
        setOutcome({ kind: "failed", message: CONNECTION_FAILED });
      }
    }
  }

  async function decide(suggestion: Suggestion, decision: "CONFIRM" | "REJECT") {
    const turn = ++latest.current;
    const chosen = packId;
    // 정한 뒤에 다시 받을 쪽: 보던 쪽이다.
    const shown = list.kind === "loaded" ? list.offset : 0;
    setOutcome({ kind: "running" });
    const note = (notes[suggestion.id] ?? "").trim();
    try {
      const { data, error, response } = await api.POST("/api/v1/relation-suggestion-decisions", {
        body: {
          suggestionId: suggestion.id,
          decision,
          ...(note ? { note } : {}),
          // 확인한 관계는 위의 조회 시점의 날부터 유효하다. 비웠으면 서버가 오늘로 정한다.
          ...(decision === "CONFIRM" && asOf ? { effectiveDate: asOf } : {}),
        },
      });
      if (turn !== latest.current) {
        return;
      }
      const message = data
        ? data.relation
          ? `확인했습니다. 관계를 ${data.relation.validFrom} 부터 유효한 것으로 등록했습니다 (${data.relation.basis.inputSourceLabel} ${data.relation.basis.editionNo}판).` +
            (data.processingNotStarted ? " 변동의 처리는 아직 시작하지 못했습니다: 변동 감지 화면에서 확인하세요." : "")
          : data.alreadyRegistered
            ? "확인했습니다. 이 관계는 직접 등록으로 이미 등록되어 있어 다시 등록하지 않았습니다: 제안만 확인한 것으로 닫았습니다."
            : "물리쳤습니다. 이 쌍은 다시 제안되지 않습니다."
        : messageOf(error, response.status);
      // 정한 결과를 먼저 알린다: 뒤의 목록 받기가 실패해도 정한 것은 정한 것이다.
      setOutcome(data ? { kind: "done", message } : { kind: "failed", message });
      if (data) {
        // 서버가 준 그 제안으로 그 줄을 바꾼다 (차례는 그대로다).
        setList((before) =>
          before.kind === "loaded"
            ? { ...before, suggestions: before.suggestions.map((one) => (one.id === data.suggestion.id ? data.suggestion : one)) }
            : before,
        );
      }
      // 정한 뒤에는 (받지 않았을 때도) 그 Pack 의 제안을 다시 받는다: 다른 사람이 먼저 정했을 수 있다.
      try {
        const listed = await page(chosen, shown);
        if (turn === latest.current && listed.data) {
          setList({ kind: "loaded", ...listed.data });
        }
      } catch {
        // 목록을 다시 받지 못했다. 위에서 바꾼 줄과 알림은 그대로 둔다.
      }
    } catch {
      if (turn === latest.current) {
        setOutcome({ kind: "failed", message: CONNECTION_FAILED });
      }
    }
  }

  const busy = outcome.kind === "running";

  return (
    <section aria-labelledby="relation-suggestions-title" data-testid="relation-suggestions">
      <h2 id="relation-suggestions-title">관계의 제안</h2>
      <p>
        AI 가 개체의 글 (이름과 글자로 된 속성의 값)이나 붙여 넣은 글을 읽어 관계로 보이는 쌍을 찾아 제안합니다.{" "}
        <strong>제안은 관계가 아닙니다</strong>: 사람이 확인한 것만 관계로 등록되고, 그 뒤의 영향 범위와 조치는 지금처럼 계산됩니다.
        가릴 속성의 값은 모델에 보내지 않습니다.
      </p>

      {packs.kind === "loading" && <p role="status">Pack 의 목록을 불러오는 중입니다…</p>}
      {packs.kind === "failed" && <p role="alert">{packs.message}</p>}
      {packs.kind === "loaded" && packs.packs.length === 0 && <p>적재된 Pack 이 없습니다.</p>}
      {packs.kind === "loaded" && packs.packs.length > 0 && (
        <form onSubmit={(event) => void suggest(event)}>
          <p>
            <label htmlFor="suggestion-pack">제안의 Pack</label>{" "}
            <select id="suggestion-pack" value={packId} onChange={(e) => void choose(e.target.value)} disabled={busy}>
              <option value="">Pack 을 고르세요</option>
              {packs.packs.map((candidate) => (
                <option key={candidate.packId} value={candidate.packId}>
                  {candidate.label} ({candidate.packId})
                </option>
              ))}
            </select>{" "}
            {canWrite && definition && basis !== "DOCUMENT_TEXT" && (
              <>
                <label htmlFor="suggestion-relation-type">제안받을 관계 유형</label>{" "}
                <select
                  id="suggestion-relation-type"
                  value={relationType}
                  onChange={(e) => setRelationType(e.target.value)}
                  disabled={busy}
                >
                  <option value="">관계 유형을 고르세요</option>
                  {definition.relationTypes.map((type) => (
                    <option key={type.name} value={type.name}>
                      {type.label} ({type.name})
                    </option>
                  ))}
                </select>{" "}
                <button type="submit" disabled={busy || !relationType || (basis === "PASTED_TEXT" && pasted.length === 0)}>
                  제안 받기
                </button>{" "}
                <small>
                  조회 시점 <span data-testid="suggestion-as-of">{asOf || "오늘 (서버가 정합니다)"}</span> 의 자료에서 찾습니다. 확인한
                  관계도 그 날부터 유효합니다.
                </small>
              </>
            )}
          </p>
          {canWrite && definition && (
            <fieldset disabled={busy}>
              <legend>찾을 바탕</legend>
              <label>
                <input type="radio" name="suggestion-basis" checked={basis === "ENTITY_TEXT"} onChange={() => setBasis("ENTITY_TEXT")} />{" "}
                개체의 글
              </label>{" "}
              <label>
                <input type="radio" name="suggestion-basis" checked={basis === "PASTED_TEXT"} onChange={() => setBasis("PASTED_TEXT")} />{" "}
                붙여 넣은 글
              </label>{" "}
              {session?.documentsEnabled && (
                <label>
                  <input
                    type="radio"
                    name="suggestion-basis"
                    checked={basis === "DOCUMENT_TEXT"}
                    onChange={() => setBasis("DOCUMENT_TEXT")}
                  />{" "}
                  문서의 글
                </label>
              )}
            </fieldset>
          )}
          {canWrite && definition && basis === "PASTED_TEXT" && (
            <p>
              <label htmlFor="suggestion-pasted">붙여 넣은 글</label>
              <br />
              <textarea
                id="suggestion-pasted"
                value={pasted}
                onChange={(e) => setPasted(e.target.value)}
                rows={8}
                cols={80}
                disabled={busy}
                aria-describedby="suggestion-pasted-note"
              />
              <br />
              <small id="suggestion-pasted-note">
                회의록이나 공문 같은 글을 붙여 넣습니다 (글의 한도는 서버를 운영하는 사람이 정합니다. 넘으면 알립니다). 이 글은 설치 설정에 적은 모델로
                그대로 가고, 저장하지 않습니다: 받은 제안마다 근거의 구절만 남습니다. 구절 하나에 두 개체의 이름이나 키가 모두 든 것만
                제안이 됩니다.
              </small>{" "}
              <small data-testid="suggestion-pasted-count">{pastedChars.toLocaleString("ko-KR")}자</small>
            </p>
          )}
        </form>
      )}

      {basis === "DOCUMENT_TEXT" && packId && session?.documentsEnabled && (
        <DocumentLinkSuggestions key={`${packId}|${asOf}`} packId={packId} asOf={asOf} canWrite={canWrite} />
      )}

      {outcome.kind === "running" && <p role="status">모델에 묻거나 서버에 보내는 중입니다…</p>}
      {outcome.kind === "done" && (
        <p role="status" data-testid="suggestion-outcome">
          {outcome.message}
        </p>
      )}
      {outcome.kind === "failed" && (
        <p role="alert" data-testid="suggestion-outcome">
          {outcome.message}
        </p>
      )}

      {list.kind === "loading" && <p role="status">제안을 불러오는 중입니다…</p>}
      {list.kind === "failed" && <p role="alert">{list.message}</p>}
      {list.kind === "loaded" && list.suggestions.length === 0 && list.offset > 0 && (
        // 보던 자리 뒤로 제안이 줄었다 (그 사이 목록이 바뀌었다): 이 Pack 에 제안이 없다고 말하지 않고 앞으로 돌아갈 길을 준다.
        <p data-testid="suggestions-past-end">
          이 자리에는 제안이 없습니다 (제안 {list.total}건).{" "}
          <button
            type="button"
            disabled={busy || turning.kind === "running"}
            onClick={() => void turnTo(Math.max(0, list.offset - list.limit))}
          >
            이전 제안
          </button>
        </p>
      )}
      {list.kind === "loaded" && list.suggestions.length === 0 && list.offset === 0 && (
        // 문서의 글을 골랐을 때는 관계 유형을 고르는 칸이 없다: 고르라고 하지 않고, 이 목록이 관계의 제안의 것임을 적는다
        // (문서의 연결의 제안은 위의 칸에 따로 보인다).
        <p data-testid="suggestions-none">
          {basis === "DOCUMENT_TEXT"
            ? "이 Pack 에는 관계의 제안이 없습니다."
            : `이 Pack 에는 제안이 없습니다.${canWrite ? " 관계 유형을 골라 제안을 받으세요." : ""}`}
        </p>
      )}
      {list.kind === "loaded" && list.suggestions.length > 0 && (list.total > list.suggestions.length || list.offset > 0) && (
        <p>
          <small data-testid="suggestions-range">
            제안 {list.total}건 가운데 {list.offset + 1}~{list.offset + list.suggestions.length}번째
          </small>{" "}
          <button
            type="button"
            disabled={busy || turning.kind === "running" || list.offset === 0}
            onClick={() => void turnTo(Math.max(0, list.offset - list.limit))}
          >
            이전 제안
          </button>{" "}
          <button
            type="button"
            disabled={busy || turning.kind === "running" || list.offset + list.suggestions.length >= list.total}
            onClick={() => void turnTo(list.offset + list.limit)}
          >
            다음 제안
          </button>{" "}
          {turning.kind === "running" && <span role="status">제안을 불러오는 중입니다…</span>}
          {turning.kind === "failed" && (
            <span role="alert" data-testid="suggestions-turn-failed">
              {turning.message}
            </span>
          )}
        </p>
      )}
      {list.kind === "loaded" && list.suggestions.length > 0 && (
        <table aria-label="관계의 제안">
          <thead>
            <tr>
              <th scope="col">관계 유형</th>
              <th scope="col">출발</th>
              <th scope="col">도착</th>
              <th scope="col">근거</th>
              <th scope="col">확신</th>
              <th scope="col">상태</th>
              {canWrite && <th scope="col">정하기</th>}
            </tr>
          </thead>
          <tbody>
            {list.suggestions.map((suggestion) => (
              <tr key={suggestion.id} data-suggestion-id={suggestion.id} data-status={suggestion.status}>
                <td>
                  {suggestion.relationTypeLabel} <small>({suggestion.relationType})</small>
                </td>
                <td>
                  <EntityName entity={suggestion.from} />
                </td>
                <td>
                  <EntityName entity={suggestion.to} />
                </td>
                <td data-testid="suggestion-evidence">
                  {suggestion.evidence.masked ? (
                    <small>가릴 속성의 글이라 보이지 않습니다.</small>
                  ) : (
                    <q>{suggestion.evidence.text}</q>
                  )}{" "}
                  {suggestion.evidence.basis === "PASTED_TEXT" ? (
                    <small>붙여 넣은 글의 구절 (그 글은 저장하지 않았습니다)</small>
                  ) : (
                    <small>
                      {suggestion.evidence.entityId === suggestion.from.entityId ? "출발" : "도착"} 개체의{" "}
                      {suggestion.evidence.attributeLabel} ({suggestion.asOf} 의 값)
                    </small>
                  )}
                </td>
                <td>
                  {suggestion.confidence} <small>({suggestion.modelName})</small>
                </td>
                <td data-testid="suggestion-status">
                  {STATUS[suggestion.status] ?? suggestion.status}
                  {suggestion.decidedBy !== null && suggestion.decidedAt !== null && (
                    <>
                      {" "}
                      <small>
                        {suggestion.decidedBy}, {formatInstant(suggestion.decidedAt, session?.timeZone)}
                        {suggestion.decisionNote ? `: ${suggestion.decisionNote}` : ""}
                      </small>
                    </>
                  )}
                </td>
                {canWrite && (
                  <td>
                    {suggestion.status === "PENDING" && (
                      <>
                        <label>
                          사유{" "}
                          <input
                            value={notes[suggestion.id] ?? ""}
                            onChange={(e) => setNotes({ ...notes, [suggestion.id]: e.target.value })}
                            maxLength={1000}
                            disabled={busy}
                          />
                        </label>{" "}
                        <button type="button" disabled={busy} onClick={() => void decide(suggestion, "CONFIRM")}>
                          확인
                        </button>{" "}
                        <button type="button" disabled={busy} onClick={() => void decide(suggestion, "REJECT")}>
                          물리치기
                        </button>
                      </>
                    )}
                  </td>
                )}
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </section>
  );
}
