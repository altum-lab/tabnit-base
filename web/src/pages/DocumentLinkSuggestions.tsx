import { type FormEvent, useEffect, useRef, useState } from "react";
import { Link as RouterLink } from "react-router";
import { api } from "../api/client";
import type { components } from "../api/schema";
import { CONNECTION_FAILED, messageOf } from "../api/problem";
import { Masked } from "./Masked";

// 관계의 제안의 첫째 바탕: 문서의 글 (카드 N-06, 설계 문서 4절. D2 AD-620, AD-611). 관계 지도 화면의 "관계의 제안" 칸 안에
// 문서 통합이 켜져 있을 때만 보인다. 만들어 둔 연결 제안 (M-15)을 그대로 쓴다: 서버의 listDocuments, getDocument,
// listDocumentLinks, suggestDocumentLinks, decideDocumentLink (docs/api/openapi.yaml) 을 부른다. 새 주소는 없다.
//
// 여기서 제안되는 것은 문서와 개체의 연결이다 (개체와 개체의 관계가 아니다). 연결의 제안은 초안인 개정에서만 받고,
// 사람이 확인한 연결만 그 개정을 확정할 때 판으로 엔진에 넘어간다 (확정은 문서 화면에서 한다).
//
// 이 화면은 계산하지 않는다.
// - 무엇을 받고 버리는지는 서버가 정한다. 화면은 서버가 준 연결과 수를 그대로, 준 차례대로 보인다.
// - 개정의 고르는 목록에는 서버가 준 개정 가운데 초안인 것만 싣는다 (제안은 초안에서만 받는다: 서버의 규칙이다).
// - 문서의 목록은 서버가 나눠 준 그대로 쪽으로 넘긴다 (전체 수와 자리는 서버가 준 것이다).
// - 같은 값의 개체가 여럿이라 서버가 정하지 못한 제안은 서버가 준 후보 가운데 하나를 사람이 골라 확인한다.

type Document = components["schemas"]["Document"];
type Revision = components["schemas"]["DocumentRevision"];
type Link = components["schemas"]["DocumentLink"];
type Result = components["schemas"]["DocumentLinkSuggestionResult"];

type Documents =
  | { kind: "loading" }
  | { kind: "loaded"; documents: Document[]; total: number; offset: number; limit: number }
  | { kind: "failed"; message: string };

type Revisions = { kind: "idle" } | { kind: "loading" } | { kind: "loaded"; drafts: Revision[] } | { kind: "failed"; message: string };

type Links =
  | { kind: "idle" }
  | { kind: "loading" }
  | { kind: "loaded"; links: Link[]; revisionStatus: string }
  | { kind: "failed"; message: string };

type Outcome = { kind: "idle" } | { kind: "running" } | { kind: "done"; message: string } | { kind: "failed"; message: string };

const LINK_STATUS: Record<Link["status"], string> = { PROPOSED: "확인을 기다림", CONFIRMED: "확정", REJECTED: "물리침" };

const METHOD: Record<Link["method"], string> = {
  IDENTIFIER: "식별자의 일치",
  NAME: "이름의 일치",
  MODEL: "모델의 제안",
  MANUAL: "사람이 더함",
};

export function DocumentLinkSuggestions({ packId, asOf, canWrite }: { packId: string; asOf: string; canWrite: boolean }) {
  const [q, setQ] = useState("");
  const [sought, setSought] = useState("");
  // 문서의 목록에서 보는 자리 (서버에 보내는 offset). 찾는 글자가 바뀌면 처음으로 돌아간다. 조회 시점이나 Pack 이 바뀌면
  // 이 칸을 처음부터 다시 그린다 (부르는 쪽이 key 로 정한다).
  const [offset, setOffset] = useState(0);
  // 후보가 여럿인 제안에서 고른 개체 (제안의 차례 → 개체의 식별자).
  const [chosen, setChosen] = useState<Record<number, string>>({});
  const [documents, setDocuments] = useState<Documents>({ kind: "loading" });
  const [documentId, setDocumentId] = useState("");
  const [revisions, setRevisions] = useState<Revisions>({ kind: "idle" });
  const [revisionNo, setRevisionNo] = useState("");
  const [links, setLinks] = useState<Links>({ kind: "idle" });
  const [outcome, setOutcome] = useState<Outcome>({ kind: "idle" });
  // 늦게 온 답이 새 답을 덮지 않게 한다.
  const latest = useRef(0);

  // 그 Pack 의 문서를 받는다. 찾을 글자를 적었으면 그것으로 거른 것을 받는다 (거르는 것은 서버다).
  useEffect(() => {
    let current = true;
    setDocuments({ kind: "loading" });
    // 목록을 다시 받으면 앞에 고른 문서와 개정을 비운다: 목록에 보이지 않는 문서에 청하거나 정하는 일이 없게 한다.
    latest.current++;
    setDocumentId("");
    setRevisionNo("");
    setRevisions({ kind: "idle" });
    setLinks({ kind: "idle" });
    setOutcome({ kind: "idle" });
    void (async () => {
      try {
        const { data, error, response } = await api.GET("/api/v1/documents", {
          params: { query: { packId, ...(asOf ? { asOf } : {}), ...(sought ? { q: sought } : {}), ...(offset > 0 ? { offset } : {}) } },
        });
        if (current) {
          setDocuments(
            data
              ? { kind: "loaded", documents: data.documents, total: data.total, offset: data.offset, limit: data.limit }
              : { kind: "failed", message: messageOf(error, response.status) },
          );
        }
      } catch {
        if (current) {
          setDocuments({ kind: "failed", message: CONNECTION_FAILED });
        }
      }
    })();
    return () => {
      current = false;
    };
  }, [packId, asOf, sought, offset]);

  function search(event: FormEvent) {
    event.preventDefault();
    event.stopPropagation();
    // 청하거나 정하는 동안에는 찾지 않는다: 목록을 다시 받으면 그 답이 버려진다.
    if (outcome.kind === "running") {
      return;
    }
    setOffset(0);
    setSought(q.trim());
  }

  // 문서를 고르면 그 문서의 개정을 받아 초안인 것을 고르게 한다.
  async function chooseDocument(next: string) {
    const turn = ++latest.current;
    setDocumentId(next);
    setRevisionNo("");
    setLinks({ kind: "idle" });
    setOutcome({ kind: "idle" });
    if (!next) {
      setRevisions({ kind: "idle" });
      return;
    }
    setRevisions({ kind: "loading" });
    try {
      const { data, error, response } = await api.GET("/api/v1/document", {
        params: { query: { documentId: next, ...(asOf ? { asOf } : {}) } },
      });
      if (turn !== latest.current) {
        return;
      }
      setRevisions(
        data
          ? { kind: "loaded", drafts: data.revisions.filter((revision) => revision.status === "DRAFT") }
          : { kind: "failed", message: messageOf(error, response.status) },
      );
    } catch {
      if (turn === latest.current) {
        setRevisions({ kind: "failed", message: CONNECTION_FAILED });
      }
    }
  }

  // 개정을 고르면 그 개정의 연결을 받는다.
  async function chooseRevision(next: string) {
    const turn = ++latest.current;
    setRevisionNo(next);
    setChosen({});
    setOutcome({ kind: "idle" });
    if (!next) {
      setLinks({ kind: "idle" });
      return;
    }
    setLinks({ kind: "loading" });
    try {
      const { data, error, response } = await api.GET("/api/v1/document-links", {
        params: { query: { documentId, revisionNo: next } },
      });
      if (turn !== latest.current) {
        return;
      }
      setLinks(
        data
          ? { kind: "loaded", links: data.links, revisionStatus: data.revisionStatus }
          : { kind: "failed", message: messageOf(error, response.status) },
      );
    } catch {
      if (turn === latest.current) {
        setLinks({ kind: "failed", message: CONNECTION_FAILED });
      }
    }
  }

  function describe(result: Result): string {
    return (
      `모델 (${result.modelName})에 ${result.requestCount}번 물어 ${result.acceptedCount}건을 연결의 제안으로 넣었습니다. ` +
      `넣지 않은 것: 이미 그 개정에 있는 개체 ${result.discardedExisting}건, 근거가 글에 없는 것 ${result.discardedMissingEvidence}건, ` +
      `후보에 없는 개체 ${result.discardedUnknownEntity}건, 꼴이 틀린 것 ${result.discardedMalformed}건.`
    );
  }

  async function suggest() {
    const turn = ++latest.current;
    setOutcome({ kind: "running" });
    try {
      const { data, error, response } = await api.POST("/api/v1/document-link-suggestions", { body: { documentId, revisionNo } });
      if (turn !== latest.current) {
        return;
      }
      if (data) {
        setLinks({ kind: "loaded", links: data.links, revisionStatus: data.revisionStatus });
        setChosen({});
        setOutcome({ kind: "done", message: describe(data) });
      } else {
        setOutcome({ kind: "failed", message: messageOf(error, response.status) });
      }
    } catch {
      if (turn === latest.current) {
        setOutcome({ kind: "failed", message: CONNECTION_FAILED });
      }
    }
  }

  async function decide(link: Link, decision: "CONFIRM" | "REJECT") {
    const turn = ++latest.current;
    setOutcome({ kind: "running" });
    try {
      const { data, error, response } = await api.POST("/api/v1/document-link-decisions", {
        body: {
          documentId,
          revisionNo,
          proposalNo: link.proposalNo,
          decision,
          // 서버가 개체를 정하지 못한 제안을 확인할 때는 고른 개체를 함께 보낸다.
          ...(decision === "CONFIRM" && !link.entityId ? { entityId: pickedFor(link) } : {}),
        },
      });
      if (turn !== latest.current) {
        return;
      }
      if (data) {
        // 서버가 답한 그 개정의 연결 모두로 다시 보인다.
        setLinks({ kind: "loaded", links: data.links, revisionStatus: data.revisionStatus });
        setChosen({});
        setOutcome({
          kind: "done",
          message:
            decision === "CONFIRM"
              ? `제안 ${link.proposalNo} 을(를) 확인했습니다. 이 연결은 문서 화면에서 그 개정을 확정할 때 엔진에 넘어갑니다.`
              : `제안 ${link.proposalNo} 을(를) 물리쳤습니다.`,
        });
      } else {
        setOutcome({ kind: "failed", message: messageOf(error, response.status) });
      }
    } catch {
      if (turn === latest.current) {
        setOutcome({ kind: "failed", message: CONNECTION_FAILED });
      }
    }
  }

  // 그 제안에 고른 개체. 서버가 지금 준 후보 가운데 있을 때만 고른 것으로 본다 (앞의 목록에서 고른 것을 보내지 않는다).
  const pickedFor = (link: Link): string => {
    const value = chosen[link.proposalNo];
    return value && link.candidates.includes(value) ? value : "";
  };

  const busy = outcome.kind === "running";
  const editable = canWrite && links.kind === "loaded" && links.revisionStatus === "DRAFT";

  return (
    <section aria-label="문서의 글에서 찾기" data-testid="document-link-suggestions">
      <p>
        문서의 글에서 그 문서가 가리키는 개체를 찾아 <strong>문서와 개체의 연결</strong>로 제안합니다. 초안인 개정에서만 받습니다.
        확인한 연결은 <RouterLink to="/documents">문서 화면</RouterLink>에서 그 개정을 확정할 때 엔진에 넘어갑니다.
      </p>
      <form onSubmit={search}>
        <label htmlFor="suggestion-document-q">문서 번호나 제목에서 찾기</label>{" "}
        <input id="suggestion-document-q" value={q} onChange={(e) => setQ(e.target.value)} maxLength={200} disabled={busy} />{" "}
        <button type="submit" disabled={busy}>
          문서 찾기
        </button>
      </form>
      {documents.kind === "loading" && <p role="status">문서의 목록을 불러오는 중입니다…</p>}
      {documents.kind === "failed" && <p role="alert">{documents.message}</p>}
      {documents.kind === "loaded" && documents.documents.length === 0 && documents.offset === 0 && (
        <p data-testid="suggestion-documents-none">
          {sought ? "찾는 글자에 맞는 문서가 없습니다." : "이 Pack 에는 문서가 없습니다. 문서 화면에서 문서를 올리세요."}
        </p>
      )}
      {documents.kind === "loaded" && documents.documents.length === 0 && documents.offset > 0 && (
        // 보던 자리 뒤로 문서가 줄었다 (그 사이 목록이 바뀌었다): 없다고 말하지 않고 앞으로 돌아갈 길을 준다.
        <p data-testid="suggestion-documents-past-end">
          이 자리에는 문서가 없습니다 (문서 {documents.total}건).{" "}
          <button type="button" disabled={busy} onClick={() => setOffset(Math.max(0, documents.offset - documents.limit))}>
            이전 문서
          </button>
        </p>
      )}
      {documents.kind === "loaded" && documents.documents.length > 0 && (
        <p>
          <label htmlFor="suggestion-document">문서</label>{" "}
          <select id="suggestion-document" value={documentId} onChange={(e) => void chooseDocument(e.target.value)} disabled={busy}>
            <option value="">문서를 고르세요</option>
            {documents.documents.map((document) => (
              <option key={document.documentId} value={document.documentId}>
                {document.documentNo} {document.title}
              </option>
            ))}
          </select>{" "}
          {(documents.total > documents.documents.length || documents.offset > 0) && (
            <>
              <small data-testid="suggestion-documents-range">
                문서 {documents.total}건 가운데 {documents.offset + 1}~{documents.offset + documents.documents.length}번째
              </small>{" "}
              <button
                type="button"
                disabled={busy || documents.offset === 0}
                onClick={() => setOffset(Math.max(0, documents.offset - documents.limit))}
              >
                이전 문서
              </button>{" "}
              <button
                type="button"
                disabled={busy || documents.offset + documents.documents.length >= documents.total}
                onClick={() => setOffset(documents.offset + documents.limit)}
              >
                다음 문서
              </button>
            </>
          )}{" "}
          {revisions.kind === "loaded" && revisions.drafts.length > 0 && (
            <>
              <label htmlFor="suggestion-revision">초안인 개정</label>{" "}
              <select id="suggestion-revision" value={revisionNo} onChange={(e) => void chooseRevision(e.target.value)} disabled={busy}>
                <option value="">개정을 고르세요</option>
                {revisions.drafts.map((revision) => (
                  <option key={revision.revisionNo} value={revision.revisionNo}>
                    {revision.revisionNo} ({revision.validFrom} 부터)
                  </option>
                ))}
              </select>{" "}
            </>
          )}
          {editable && (
            <button type="button" disabled={busy} onClick={() => void suggest()}>
              연결의 제안 받기
            </button>
          )}
        </p>
      )}
      {revisions.kind === "loading" && <p role="status">개정을 불러오는 중입니다…</p>}
      {revisions.kind === "failed" && <p role="alert">{revisions.message}</p>}
      {revisions.kind === "loaded" && revisions.drafts.length === 0 && (
        <p data-testid="suggestion-drafts-none">
          이 문서에는 초안인 개정이 없습니다. 연결의 제안은 초안인 개정에서만 받습니다: 문서 화면에서 새 개정을 올리세요.
        </p>
      )}

      {outcome.kind === "running" && <p role="status">모델에 묻거나 서버에 보내는 중입니다…</p>}
      {outcome.kind === "done" && (
        <p role="status" data-testid="document-suggestion-outcome">
          {outcome.message}
        </p>
      )}
      {outcome.kind === "failed" && (
        <p role="alert" data-testid="document-suggestion-outcome">
          {outcome.message}
        </p>
      )}

      {links.kind === "loading" && <p role="status">연결을 불러오는 중입니다…</p>}
      {links.kind === "failed" && <p role="alert">{links.message}</p>}
      {links.kind === "loaded" && links.links.length === 0 && (
        <p data-testid="suggestion-links-none">이 개정에는 연결이 없습니다.{editable ? " 연결의 제안을 받으세요." : ""}</p>
      )}
      {links.kind === "loaded" && links.links.length > 0 && (
        <table aria-label="문서의 연결의 제안">
          <thead>
            <tr>
              <th scope="col">차례</th>
              <th scope="col">개체</th>
              <th scope="col">찾은 길</th>
              <th scope="col">근거 위치</th>
              <th scope="col">상태</th>
              {canWrite && <th scope="col">정하기</th>}
            </tr>
          </thead>
          <tbody>
            {links.links.map((link) => (
              <tr key={link.proposalNo} data-proposal-no={link.proposalNo} data-status={link.status}>
                <td>{link.proposalNo}</td>
                <td>
                  {link.entityId ? (
                    <code>{link.entityId}</code>
                  ) : (
                    <>
                      같은 값의 개체가 여럿입니다.{" "}
                      {editable && link.status === "PROPOSED" ? (
                        <select
                          aria-label={`제안 ${link.proposalNo} 의 개체 고르기`}
                          value={pickedFor(link)}
                          onChange={(event) => setChosen({ ...chosen, [link.proposalNo]: event.target.value })}
                          disabled={busy}
                        >
                          <option value="">고르세요</option>
                          {link.candidates.map((candidate) => (
                            <option key={candidate} value={candidate}>
                              {candidate}
                            </option>
                          ))}
                        </select>
                      ) : (
                        link.candidates.join(", ")
                      )}
                    </>
                  )}
                </td>
                <td>
                  {METHOD[link.method]}
                  {link.method === "MODEL" && (
                    <small>
                      {" "}
                      (모델 {link.modelName}, 신뢰도 {link.confidence})
                    </small>
                  )}
                </td>
                <td>
                  {link.fragmentSeq !== null && link.fragmentSeq !== undefined ? `조각 ${link.fragmentSeq}: ` : ""}
                  {link.masked ? <Masked /> : link.matchedText !== null && link.matchedText !== undefined && <q>{link.matchedText}</q>}
                </td>
                <td>
                  {LINK_STATUS[link.status]}
                  {link.decidedBy ? ` (${link.decidedBy})` : ""}
                </td>
                {canWrite && (
                  <td>
                    {editable && link.status === "PROPOSED" && (
                      <>
                        <button
                          type="button"
                          disabled={busy || (!link.entityId && !pickedFor(link))}
                          onClick={() => void decide(link, "CONFIRM")}
                        >
                          확인
                        </button>{" "}
                        <button type="button" disabled={busy} onClick={() => void decide(link, "REJECT")}>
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
