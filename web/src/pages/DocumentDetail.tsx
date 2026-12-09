import { useCallback, useEffect, useRef, useState } from "react";
import { api } from "../api/client";
import type { components } from "../api/schema";
import { CONNECTION_FAILED, messageOf } from "../api/problem";
import { Badge } from "../Badge";
import { Masked } from "./Masked";
import { Pager } from "./Pager";

// 문서 하나의 상세 (카드 M-08. 문서 통합의 기능 6-4 ~ 6-6). 서버의 getDocument, listDocumentLinks, decideDocumentLink,
// confirmDocumentRevision, withdrawDocumentRevision, listDocumentFragments 의 값을 그대로 보인다.
//
// 이 화면은 계산하지 않는다.
// - 낡았는가와 그 근거, 연결의 차례, 개정의 차례는 서버가 준 것이다.
// - 연결을 확인하거나 물리치는 것, 개정을 확정하거나 거두는 것은 서버에 시키고 서버가 답한 것으로 다시 보인다.
// - 가린 글 (masked) 자리에는 가렸다고 보인다. 가릴지는 서버가 정한다.

type Detail = components["schemas"]["DocumentDetail"];
type Revision = components["schemas"]["DocumentRevision"];
type LinkList = components["schemas"]["DocumentLinkList"];
type Link = components["schemas"]["DocumentLink"];
type FragmentList = components["schemas"]["DocumentFragmentList"];

type Loading<T> = { kind: "loading" } | { kind: "loaded"; value: T } | { kind: "failed"; message: string };
type Acting = { kind: "idle" } | { kind: "running" } | { kind: "done"; message: string } | { kind: "failed"; message: string };

const REVISION_STATUS: Record<Revision["status"], string> = { DRAFT: "초안", CONFIRMED: "확정", WITHDRAWN: "거둠" };

const EXTRACTION: Record<Revision["extraction"], string> = {
  DONE: "글자를 뽑았습니다",
  EMPTY: "글자가 없습니다 (그림만 든 원문일 수 있습니다)",
  UNSUPPORTED: "글자를 뽑지 않는 종류의 파일입니다",
  FAILED: "읽지 못했습니다",
};

const LINK_STATUS: Record<Link["status"], string> = { PROPOSED: "확인을 기다림", CONFIRMED: "확정", REJECTED: "물리침" };

const METHOD: Record<Link["method"], string> = {
  IDENTIFIER: "식별자의 일치",
  NAME: "이름의 일치",
  MODEL: "모델의 제안",
  MANUAL: "사람이 더함",
};

const REASON_KIND = { ATTRIBUTE: "속성", RELATION: "관계" } as const;
const REASON_CHANGE = { STARTED: "그 날부터 유효", ENDED: "그 날로 끝남" } as const;

const FRAGMENT_PAGE = 20;

type Props = {
  documentId: string;
  // 목록이 답한 조회 시점. 상세도 같은 날로 본다.
  asOf: string;
  canWrite: boolean;
  // 모델에게 연결을 제안받는 단추를 보이는가: 서버의 모델 자리가 켜져 있고 판 올리기 권한이 있을 때다 (서버가 답한 값).
  canSuggest: boolean;
  // 개정을 확정하거나 거둬 목록이 달라졌을 때.
  onChanged: () => void;
  onClose: () => void;
};

export function DocumentDetail({ documentId, asOf, canWrite, canSuggest, onChanged, onClose }: Props) {
  const [detail, setDetail] = useState<Loading<Detail>>({ kind: "loading" });
  const [revisionNo, setRevisionNo] = useState<string | null>(null);
  const [acting, setActing] = useState<Acting>({ kind: "idle" });
  const latest = useRef(0);

  const load = useCallback(async () => {
    const turn = ++latest.current;
    try {
      const { data, error, response } = await api.GET("/api/v1/document", {
        params: { query: { documentId, ...(asOf ? { asOf } : {}) } },
      });
      if (turn !== latest.current) {
        return;
      }
      setDetail(data ? { kind: "loaded", value: data } : { kind: "failed", message: messageOf(error, response.status) });
    } catch {
      if (turn === latest.current) {
        setDetail({ kind: "failed", message: CONNECTION_FAILED });
      }
    }
  }, [documentId, asOf]);

  useEffect(() => {
    void load();
    return () => {
      latest.current++;
    };
  }, [load]);

  async function confirm(revision: Revision) {
    setActing({ kind: "running" });
    try {
      const { data, error, response } = await api.POST("/api/v1/document-revision-confirmations", {
        body: { documentId, revisionNo: revision.revisionNo },
      });
      if (data) {
        setActing({
          kind: "done",
          message:
            (data.editionCreated
              ? `개정 ${revision.revisionNo} 을(를) 확정했습니다. 판 ${data.editionId} 이(가) 생겼고 변동은 ${data.changeCount}건입니다.`
              : `개정 ${revision.revisionNo} 을(를) 확정했습니다. 앞 개정과 달라진 것이 없어 판은 생기지 않았습니다.`) +
            (data.noticeCount > 0 ? ` 판 올리기가 건너뛴 행이 ${data.noticeCount}건 있습니다: 그 판의 알림을 확인하세요.` : ""),
        });
        await load();
        onChanged();
      } else {
        setActing({ kind: "failed", message: messageOf(error, response.status) });
      }
    } catch {
      setActing({ kind: "failed", message: CONNECTION_FAILED });
    }
  }

  // 원문을 받는다. 서버가 거부하면 (가린 값 보기 권한이 없다, 보관한 원문이 없다) 그 까닭을 보인다.
  async function download(revision: Revision) {
    setActing({ kind: "running" });
    try {
      const { data, error, response } = await api.GET("/api/v1/document-file", {
        params: { query: { documentId, revisionNo: revision.revisionNo } },
        parseAs: "blob",
      });
      if (!data) {
        setActing({ kind: "failed", message: messageOf(error, response.status) });
        return;
      }
      const url = URL.createObjectURL(data);
      const link = document.createElement("a");
      link.href = url;
      link.download = revision.fileName;
      document.body.append(link);
      link.click();
      link.remove();
      // 주소는 조금 뒤에 지운다 (누르자마자 지우면 브라우저에 따라 저장되지 않는다).
      window.setTimeout(() => URL.revokeObjectURL(url), 60_000);
      setActing({ kind: "idle" });
    } catch {
      setActing({ kind: "failed", message: CONNECTION_FAILED });
    }
  }

  async function withdraw(revision: Revision) {
    setActing({ kind: "running" });
    try {
      const { data, error, response } = await api.POST("/api/v1/document-revision-withdrawals", {
        body: { documentId, revisionNo: revision.revisionNo },
      });
      if (data) {
        setActing({ kind: "done", message: `개정 ${revision.revisionNo} 을(를) 거뒀습니다. 원문은 남아 있습니다.` });
        await load();
        onChanged();
      } else {
        setActing({ kind: "failed", message: messageOf(error, response.status) });
      }
    } catch {
      setActing({ kind: "failed", message: CONNECTION_FAILED });
    }
  }

  return (
    <section aria-label="문서의 상세" data-document-id={documentId}>
      <h2>
        문서의 상세{" "}
        <button type="button" onClick={onClose}>
          닫기
        </button>
      </h2>
      {detail.kind === "loading" && <p role="status">문서를 읽는 중입니다…</p>}
      {detail.kind === "failed" && <p role="alert">{detail.message}</p>}
      {detail.kind === "loaded" && (
        <>
          <p data-testid="detail-head">
            <strong>
              {detail.value.document.documentNo} {detail.value.document.title}
            </strong>{" "}
            <small>
              ({detail.value.document.documentType}) 조회 시점 {detail.value.asOf}
            </small>
          </p>
          <p data-testid="detail-stale" role="status">
            {detail.value.stale ? (
              <>
                <Badge tone="warn">낡음</Badge> 이 문서가 가리키는 개체가 개정의 유효 시작일 뒤에 바뀌었습니다. 근거{" "}
                {detail.value.staleReasonTotal}건.
              </>
            ) : detail.value.document.effectiveRevision ? (
              <>
                <Badge tone="ok">그대로</Badge> 이 날까지, 가리키는 개체가 개정 뒤에 바뀐 것이 없습니다.
              </>
            ) : (
              "이 날 유효한 개정이 없습니다 (확정한 개정이 없거나 아직 유효하지 않습니다)."
            )}
          </p>
          {detail.value.staleReasons.length > 0 && (
            <>
              <table aria-label="낡았다는 근거">
                <thead>
                  <tr>
                    <th scope="col">바뀐 날</th>
                    <th scope="col">개체</th>
                    <th scope="col">무엇이</th>
                    <th scope="col">어떻게</th>
                  </tr>
                </thead>
                <tbody>
                  {detail.value.staleReasons.map((reason) => (
                    <tr key={`${reason.changedOn} ${reason.entityId} ${reason.kind} ${reason.name} ${reason.change}`}>
                      <td>{reason.changedOn}</td>
                      <td>
                        <code>{reason.entityId}</code>
                      </td>
                      <td>
                        {REASON_KIND[reason.kind]} {reason.name}
                      </td>
                      <td>{REASON_CHANGE[reason.change]}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
              {detail.value.staleReasonTotal > detail.value.staleReasons.length && (
                <p>
                  <small>
                    근거 {detail.value.staleReasonTotal}건 가운데 앞의 {detail.value.staleReasons.length}건을 보였습니다.
                  </small>
                </p>
              )}
            </>
          )}

          <h3>가리키는 개체</h3>
          {detail.value.links.length === 0 ? (
            <p data-testid="detail-links-none">이 날 유효한 개정이 가리키는 개체가 없습니다.</p>
          ) : (
            <table aria-label="가리키는 개체">
              <thead>
                <tr>
                  <th scope="col">개체</th>
                  <th scope="col">찾은 길</th>
                  <th scope="col">근거 위치</th>
                </tr>
              </thead>
              <tbody>
                {detail.value.links.map((link) => (
                  <tr key={link.entityId} data-entity-id={link.entityId}>
                    <td>
                      {link.entityType} {link.entityKey}{" "}
                      <small>
                        <code>{link.entityId}</code>
                      </small>
                    </td>
                    <td>{link.method ? METHOD[link.method] : ""}</td>
                    <td>
                      {link.fragmentSeq !== null && link.fragmentSeq !== undefined ? `조각 ${link.fragmentSeq}: ` : ""}
                      {link.masked ? <Masked /> : link.matchedText}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}

          <h3>개정</h3>
          {acting.kind === "running" && <p role="status">처리하는 중입니다…</p>}
          {acting.kind === "failed" && <p role="alert">{acting.message}</p>}
          {acting.kind === "done" && (
            <p role="status" data-testid="detail-outcome">
              {acting.message}
            </p>
          )}
          <table aria-label="개정">
            <thead>
              <tr>
                <th scope="col">개정 번호</th>
                <th scope="col">제목</th>
                <th scope="col">유효 시작일</th>
                <th scope="col">상태</th>
                <th scope="col">원문</th>
                <th scope="col">넘긴 판</th>
                <th scope="col">할 일</th>
              </tr>
            </thead>
            <tbody>
              {detail.value.revisions.map((revision) => (
                <tr key={revision.revisionNo} data-revision-no={revision.revisionNo} data-status={revision.status}>
                  <td>{revision.revisionNo}</td>
                  <td>{revision.title}</td>
                  <td>{revision.validFrom}</td>
                  <td>{REVISION_STATUS[revision.status]}</td>
                  <td>
                    <button type="button" disabled={acting.kind === "running"} onClick={() => void download(revision)}>
                      {revision.fileName} 내려받기
                    </button>
                    {revision.originalMissing === true && (
                      // 서버가 본 것이다: 보관한 원문 파일이 없다. 내려받으면 서버가 그 까닭을 알린다.
                      <strong data-testid="original-missing"> 원문 없음</strong>
                    )}
                    <br />
                    <small>
                      {EXTRACTION[revision.extraction]}, 조각 {revision.fragmentCount}개
                    </small>
                  </td>
                  <td>{revision.editionId ?? ""}</td>
                  <td>
                    <button type="button" onClick={() => setRevisionNo(revision.revisionNo)}>
                      개정 {revision.revisionNo} 의 연결과 글
                    </button>
                    {canWrite && revision.status === "DRAFT" && (
                      <>
                        {" "}
                        <button type="button" disabled={acting.kind === "running"} onClick={() => void confirm(revision)}>
                          개정 {revision.revisionNo} 확정
                        </button>{" "}
                        <button type="button" disabled={acting.kind === "running"} onClick={() => void withdraw(revision)}>
                          개정 {revision.revisionNo} 거두기
                        </button>
                      </>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
          <p>
            <small>
              확정하면 그 개정의 확정된 연결이 판으로 넘어가고, 그 뒤로는 고치지 못합니다 (고치려면 새 개정을 올립니다). 확인을
              기다리는 연결이 남아 있으면 확정되지 않습니다.
            </small>
          </p>

          {revisionNo && (
            // 그 개정의 상태가 바뀌면 (확정, 거둠) 연결의 칸을 다시 읽는다: 초안이 아닌 개정에 고치는 단추가 남지 않는다.
            <RevisionLinks
              key={`${revisionNo} ${detail.value.revisions.find((revision) => revision.revisionNo === revisionNo)?.status ?? ""}`}
              documentId={documentId}
              revisionNo={revisionNo}
              canWrite={canWrite}
              canSuggest={canSuggest}
            />
          )}
        </>
      )}
    </section>
  );
}

// 개정 하나의 연결 (제안, 확정, 물리침)과 조각의 글. 초안일 때만 고친다: 서버가 답한 개정의 상태로 단추를 보인다.
function RevisionLinks({
  documentId,
  revisionNo,
  canWrite,
  canSuggest,
}: {
  documentId: string;
  revisionNo: string;
  canWrite: boolean;
  canSuggest: boolean;
}) {
  const [links, setLinks] = useState<Loading<LinkList>>({ kind: "loading" });
  const [fragments, setFragments] = useState<Loading<FragmentList>>({ kind: "loading" });
  const [acting, setActing] = useState<Acting>({ kind: "idle" });
  const [chosen, setChosen] = useState<Record<number, string>>({});
  const [manual, setManual] = useState("");

  // 늦게 온 쪽이 새 쪽을 덮지 않게 한다.
  const latestFragments = useRef(0);
  const [moving, setMoving] = useState(false);

  const loadFragments = useCallback(
    async (offset: number) => {
      const turn = ++latestFragments.current;
      setMoving(true);
      try {
        const { data, error, response } = await api.GET("/api/v1/document-fragments", {
          params: { query: { documentId, revisionNo, offset, limit: FRAGMENT_PAGE } },
        });
        if (turn === latestFragments.current) {
          setFragments(data ? { kind: "loaded", value: data } : { kind: "failed", message: messageOf(error, response.status) });
        }
      } catch {
        if (turn === latestFragments.current) {
          setFragments({ kind: "failed", message: CONNECTION_FAILED });
        }
      } finally {
        if (turn === latestFragments.current) {
          setMoving(false);
        }
      }
    },
    [documentId, revisionNo],
  );

  useEffect(() => {
    let current = true;
    void (async () => {
      try {
        const { data, error, response } = await api.GET("/api/v1/document-links", { params: { query: { documentId, revisionNo } } });
        if (current) {
          setLinks(data ? { kind: "loaded", value: data } : { kind: "failed", message: messageOf(error, response.status) });
        }
      } catch {
        if (current) {
          setLinks({ kind: "failed", message: CONNECTION_FAILED });
        }
      }
    })();
    void loadFragments(0);
    return () => {
      current = false;
      latestFragments.current++;
    };
  }, [documentId, revisionNo, loadFragments]);

  async function send(body: { proposalNo?: number; decision: "CONFIRM" | "REJECT"; entityId?: string }, done: string) {
    setActing({ kind: "running" });
    try {
      const { data, error, response } = await api.POST("/api/v1/document-link-decisions", {
        body: { documentId, revisionNo, ...body },
      });
      if (data) {
        // 서버가 답한 그 개정의 연결 모두로 다시 보인다.
        setLinks({ kind: "loaded", value: data });
        setActing({ kind: "done", message: done });
        setManual("");
      } else {
        setActing({ kind: "failed", message: messageOf(error, response.status) });
      }
    } catch {
      setActing({ kind: "failed", message: CONNECTION_FAILED });
    }
  }

  // 모델에게 이 개정의 연결을 제안받는다. 받은 것은 제안으로만 들어온다: 아래의 표에서 확인하거나 물리친다. 수는 서버가
  // 센 것을 그대로 보인다.
  async function suggest() {
    setActing({ kind: "running" });
    try {
      const { data, error, response } = await api.POST("/api/v1/document-link-suggestions", { body: { documentId, revisionNo } });
      if (data) {
        setLinks({ kind: "loaded", value: data });
        const discarded: string[] = [];
        if (data.discardedExisting > 0) discarded.push(`이미 있는 개체 ${data.discardedExisting}`);
        if (data.discardedUnknownEntity > 0) discarded.push(`후보에 없는 개체 ${data.discardedUnknownEntity}`);
        if (data.discardedMissingEvidence > 0) discarded.push(`글에 없는 근거 ${data.discardedMissingEvidence}`);
        if (data.discardedMalformed > 0) discarded.push(`꼴이 틀린 답 ${data.discardedMalformed}`);
        setActing({
          kind: "done",
          message:
            `모델 ${data.modelName} 에게 ${data.requestCount}번 물어 제안 ${data.acceptedCount}개를 받았습니다.` +
            (discarded.length > 0 ? ` 받지 않은 것: ${discarded.join(", ")}.` : "") +
            (data.acceptedCount > 0 ? " 아래에서 확인하거나 물리치세요: 확인하기 전에는 확정되지 않습니다." : ""),
        });
      } else {
        setActing({ kind: "failed", message: messageOf(error, response.status) });
      }
    } catch {
      setActing({ kind: "failed", message: CONNECTION_FAILED });
    }
  }

  const editable = canWrite && links.kind === "loaded" && links.value.revisionStatus === "DRAFT";
  return (
    <section aria-label={`개정 ${revisionNo} 의 연결`} data-revision-no={revisionNo}>
      <h3>개정 {revisionNo} 의 연결</h3>
      {links.kind === "loading" && <p role="status">연결을 읽는 중입니다…</p>}
      {links.kind === "failed" && <p role="alert">{links.message}</p>}
      {acting.kind === "failed" && <p role="alert">{acting.message}</p>}
      {acting.kind === "done" && (
        <p role="status" data-testid="links-outcome">
          {acting.message}
        </p>
      )}
      {editable && canSuggest && (
        <p>
          <button type="button" disabled={acting.kind === "running"} onClick={() => void suggest()} data-testid="links-suggest">
            모델에게 연결 제안 받기
          </button>{" "}
          <small>
            이 개정의 글과 가리킬 수 있는 개체의 키와 이름을 서버에 설정된 AI 모델에 보냅니다. 모델의 답은 제안으로만 들어옵니다.
          </small>
        </p>
      )}
      {acting.kind === "running" && <p role="status">처리하는 중입니다…</p>}
      {links.kind === "loaded" && (
        <>
          {links.value.links.length === 0 ? (
            <p data-testid="links-none">
              글에서 찾은 개체가 없습니다.{editable ? " 가리키는 개체가 있으면 아래에서 손으로 더하세요." : ""}
            </p>
          ) : (
            <table aria-label="연결">
              <thead>
                <tr>
                  <th scope="col">차례</th>
                  <th scope="col">개체</th>
                  <th scope="col">찾은 길</th>
                  <th scope="col">근거 위치</th>
                  <th scope="col">상태</th>
                  <th scope="col">할 일</th>
                </tr>
              </thead>
              <tbody>
                {links.value.links.map((link) => (
                  <tr key={link.proposalNo} data-proposal-no={link.proposalNo} data-status={link.status}>
                    <td>{link.proposalNo}</td>
                    <td>
                      {link.entityId ? (
                        <code>{link.entityId}</code>
                      ) : (
                        <>
                          같은 값의 개체가 여럿입니다.{" "}
                          {editable ? (
                            <select
                              aria-label={`제안 ${link.proposalNo} 의 개체 고르기`}
                              value={chosen[link.proposalNo] ?? ""}
                              onChange={(event) => setChosen({ ...chosen, [link.proposalNo]: event.target.value })}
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
                      {link.matchedAttribute ? ` (${link.matchedAttribute})` : ""}
                      {link.method === "MODEL" && (
                        <small data-testid="link-model">
                          {" "}
                          (모델 {link.modelName}, 신뢰도 {link.confidence})
                        </small>
                      )}
                    </td>
                    <td>
                      {link.fragmentSeq !== null && link.fragmentSeq !== undefined ? `조각 ${link.fragmentSeq}: ` : ""}
                      {link.masked ? <Masked /> : link.matchedText}
                    </td>
                    <td>
                      {LINK_STATUS[link.status]}
                      {link.decidedBy ? ` (${link.decidedBy})` : ""}
                    </td>
                    <td>
                      {editable && link.status !== "CONFIRMED" && (
                        <button
                          type="button"
                          disabled={acting.kind === "running" || (link.candidates.length > 0 && !chosen[link.proposalNo])}
                          onClick={() =>
                            void send(
                              {
                                proposalNo: link.proposalNo,
                                decision: "CONFIRM",
                                ...(link.candidates.length > 0 ? { entityId: chosen[link.proposalNo] } : {}),
                              },
                              `제안 ${link.proposalNo} 을(를) 확인했습니다.`,
                            )
                          }
                        >
                          제안 {link.proposalNo} 확인
                        </button>
                      )}
                      {editable && link.status !== "REJECTED" && (
                        <>
                          {" "}
                          <button
                            type="button"
                            disabled={acting.kind === "running"}
                            onClick={() =>
                              void send({ proposalNo: link.proposalNo, decision: "REJECT" }, `제안 ${link.proposalNo} 을(를) 물리쳤습니다.`)
                            }
                          >
                            제안 {link.proposalNo} 물리침
                          </button>
                        </>
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
          {editable && (
            <form
              onSubmit={(event) => {
                event.preventDefault();
                void send({ decision: "CONFIRM", entityId: manual.trim() }, "연결을 더했습니다.");
              }}
            >
              <p>
                <label htmlFor="manual-entity">손으로 더할 개체의 식별자</label>{" "}
                <input id="manual-entity" value={manual} onChange={(event) => setManual(event.target.value)} />{" "}
                <button type="submit" disabled={manual.trim() === "" || acting.kind === "running"}>
                  연결 더하기
                </button>
              </p>
            </form>
          )}
          {!editable && links.value.revisionStatus !== "DRAFT" && (
            <p>
              <small>이 개정은 초안이 아니어서 연결을 고치지 못합니다.</small>
            </p>
          )}
        </>
      )}

      <h3>개정 {revisionNo} 의 글</h3>
      {fragments.kind === "loading" && <p role="status">글을 읽는 중입니다…</p>}
      {fragments.kind === "failed" && <p role="alert">{fragments.message}</p>}
      {fragments.kind === "loaded" &&
        (fragments.value.fragments.length === 0 ? (
          <p data-testid="fragments-none">
            {fragments.value.total === 0 ? "원문에서 뽑은 글자가 없습니다." : "이 자리에는 조각이 없습니다."}
          </p>
        ) : (
          <>
            <ol aria-label="조각" start={fragments.value.offset + 1}>
              {fragments.value.fragments.map((fragment) => (
                <li key={fragment.seq} data-seq={fragment.seq}>
                  <small>
                    {fragment.pageNo !== null && fragment.pageNo !== undefined ? `${fragment.pageNo}쪽 ` : ""}
                    {fragment.locator}
                  </small>{" "}
                  {fragment.masked ? <Masked /> : fragment.text}
                </li>
              ))}
            </ol>
            <Pager
              total={fragments.value.total}
              offset={fragments.value.offset}
              limit={fragments.value.limit}
              shown={fragments.value.fragments.length}
              onMove={(next) => void loadFragments(next)}
              disabled={moving}
            />
          </>
        ))}
    </section>
  );
}
