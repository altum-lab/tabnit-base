import { useCallback, useContext, useEffect, useRef, useState } from "react";
import { api, type PackSummary } from "../api/client";
import type { components } from "../api/schema";
import { CONNECTION_FAILED, messageOf } from "../api/problem";
import { SessionContext } from "../session";
import { can } from "../roles";
import { Badge } from "../Badge";
import { useLastPack } from "../lastPack";
import { Pager } from "./Pager";
import { DocumentDetail } from "./DocumentDetail";

// 문서 화면 (카드 M-08. 문서 통합의 기능 6-6, D7 10-1절, D2 AD-591 ~ AD-605). 문서 통합은 30 기능 밖의 여섯째 묶음이고
// 기본은 꺼짐이다: 꺼져 있으면 이 화면은 메뉴에 없고, 주소로 열면 꺼져 있다고 알린다 (서버를 부르지 않는다).
// 서버의 listDocuments, searchDocuments, uploadDocument (docs/api/openapi.yaml) 의 값을 그대로 보인다.
//
// 이 화면은 계산하지 않는다.
// - 문서의 차례, 연결의 수, 낡았는가, 조회 시점에 유효한 개정은 서버가 준 것이다. 다시 세거나 정렬하지 않는다.
// - 조회 시점을 비우면 서버가 정하고, 화면은 서버가 답한 날짜를 보인다. 화면은 오늘을 정하지 않는다.
// - 찾은 글의 앞뒤와 맞은 자리는 서버가 준 것이다. 화면은 그 자리를 굵게 보일 뿐이다.

type DocumentList = components["schemas"]["DocumentList"];
type SearchResult = components["schemas"]["DocumentSearchResult"];
type SearchHit = components["schemas"]["DocumentSearchHit"];

type Packs = { kind: "loading" } | { kind: "loaded"; packs: PackSummary[] } | { kind: "failed"; message: string };
type Listing = { kind: "idle" } | { kind: "loading" } | { kind: "loaded"; list: DocumentList } | { kind: "failed"; message: string };
type Searching = { kind: "idle" } | { kind: "loading" } | { kind: "loaded"; result: SearchResult } | { kind: "failed"; message: string };
type Uploading = { kind: "idle" } | { kind: "running" } | { kind: "done"; documentId: string } | { kind: "failed"; message: string };

const PAGE = 20;

export function DocumentsPage() {
  const session = useContext(SessionContext);
  if (!session?.documentsEnabled) {
    return (
      <section aria-labelledby="documents-title">
        <h1 id="documents-title">문서</h1>
        <p data-testid="documents-disabled">
          이 서버는 문서 통합을 쓰도록 설정되어 있지 않습니다. 쓰려면 서버를 운영하는 사람이 설치 설정에서 켜야 합니다.
        </p>
      </section>
    );
  }
  return <Documents />;
}

function Documents() {
  const session = useContext(SessionContext);
  const canWrite = can(session, "EDITION_WRITE");
  const modelEnabled = session?.documentModelEnabled === true;
  const [packs, setPacks] = useState<Packs>({ kind: "loading" });
  const [packId, setPackId] = useState("");
  const [asOf, setAsOf] = useState("");
  const [query, setQuery] = useState("");
  const [staleOnly, setStaleOnly] = useState(false);
  const [offset, setOffset] = useState(0);
  const [listing, setListing] = useState<Listing>({ kind: "idle" });
  const [text, setText] = useState("");
  const [searching, setSearching] = useState<Searching>({ kind: "idle" });
  // 찾는 방식: 글자로 (기본), 뜻으로 (서버의 모델 자리가 켜져 있을 때만 고를 수 있다).
  const [mode, setMode] = useState<"text" | "semantic">("text");
  const [embedding, setEmbedding] = useState<
    { kind: "idle" } | { kind: "running" } | { kind: "done"; message: string } | { kind: "failed"; message: string }
  >({ kind: "idle" });
  const [selected, setSelected] = useState<string | null>(null);
  // "보기"로 적용한 조건. 쪽을 넘기거나 다시 읽을 때는 칸에 적다 만 값이 아니라 이것을 보낸다.
  const applied = useRef({ asOf: "", query: "", staleOnly: false });
  // 목록이 마지막으로 답한 조회 시점. 글에서 찾기와 상세도 이 날로 본다 (목록을 다시 읽는 동안에도 그대로 둔다).
  const [answered, setAnswered] = useState("");
  // 늦게 온 답이 새 답을 덮지 않게 한다.
  const latest = useRef(0);
  const latestSearch = useRef(0);

  useEffect(() => {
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
    };
  }, []);

  const load = useCallback(async (pack: string, date: string, q: string, stale: boolean, from: number) => {
    const turn = ++latest.current;
    if (!pack) {
      setListing({ kind: "idle" });
      return;
    }
    setListing({ kind: "loading" });
    try {
      const { data, error, response } = await api.GET("/api/v1/documents", {
        params: {
          query: {
            packId: pack,
            ...(date ? { asOf: date } : {}),
            ...(q.trim() ? { q: q.trim() } : {}),
            ...(stale ? { stale: "true" as const } : {}),
            offset: from,
            limit: PAGE,
          },
        },
      });
      if (turn !== latest.current) {
        return;
      }
      setListing(data ? { kind: "loaded", list: data } : { kind: "failed", message: messageOf(error, response.status) });
      if (data) {
        setAnswered(data.asOf);
      }
    } catch {
      if (turn === latest.current) {
        setListing({ kind: "failed", message: CONNECTION_FAILED });
      }
    }
  }, []);

  // 칸에 적은 조건을 적용해 첫 쪽부터 읽는다. 앞의 조건으로 찾은 글은 치운다 (조회 시점이 달라졌을 수 있다).
  function apply(pack: string) {
    applied.current = { asOf, query, staleOnly };
    setOffset(0);
    setSearching({ kind: "idle" });
    latestSearch.current++;
    void load(pack, asOf, query, staleOnly, 0);
  }

  function choose(next: string) {
    setPackId(next);
    setSelected(null);
    setAnswered("");
    apply(next);
  }

  // 마지막에 본 Pack 으로 연다 (카드 D-33).
  useLastPack(packId, packs.kind === "loaded" ? packs.packs : null, (last) => choose(last));

  // 적용한 조건 그대로 그 자리를 다시 읽는다.
  function refresh(from = offset) {
    setOffset(from);
    void load(packId, applied.current.asOf, applied.current.query, applied.current.staleOnly, from);
  }

  // 조각의 벡터를 만든다 (embedDocuments). 한 번에 서버의 한도까지 만든다: 남은 수는 서버가 센 것을 그대로 보인다.
  async function embed() {
    setEmbedding({ kind: "running" });
    try {
      const { data, error, response } = await api.POST("/api/v1/document-embeddings", { body: { packId } });
      setEmbedding(
        data
          ? {
              kind: "done",
              message:
                `모델 ${data.modelName} (으)로 조각 ${data.embeddedCount}개의 벡터를 만들었습니다. ` +
                (data.remainingCount > 0
                  ? `아직 ${data.remainingCount}개가 남았습니다: 한 번 더 누르세요.`
                  : "남은 조각이 없습니다."),
            }
          : { kind: "failed", message: messageOf(error, response.status) },
      );
    } catch {
      setEmbedding({ kind: "failed", message: CONNECTION_FAILED });
    }
  }

  // way 와 wanted 를 주지 않으면 칸에서 고른 방식과 칸에 적은 글로 찾는다. 쪽을 옮길 때는 그 결과를 찾은 방식과 글을 준다
  // (그 사이 칸을 고쳐도 같은 결과의 다음 쪽이다).
  async function search(from: number, way: "text" | "semantic" = mode, wanted: string = text) {
    const turn = ++latestSearch.current;
    setSearching({ kind: "loading" });
    try {
      const { data, error, response } = await api.GET("/api/v1/document-search", {
        // 목록이 답한 조회 시점으로 찾는다: 목록과 찾은 글이 같은 날의 것이다.
        params: {
          query: {
            packId,
            q: wanted,
            ...(answered ? { asOf: answered } : {}),
            ...(way === "semantic" ? { mode: way } : {}),
            offset: from,
            limit: PAGE,
          },
        },
      });
      if (turn !== latestSearch.current) {
        return;
      }
      setSearching(data ? { kind: "loaded", result: data } : { kind: "failed", message: messageOf(error, response.status) });
    } catch {
      if (turn === latestSearch.current) {
        setSearching({ kind: "failed", message: CONNECTION_FAILED });
      }
    }
  }

  return (
    <section aria-labelledby="documents-title">
      <h1 id="documents-title">문서</h1>
      <p>
        절차서나 지침 같은 문서의 개정을 원문과 함께 올리고, 그 글이 가리키는 개체를 이어 둡니다. 개정을 확정하면 그 연결이 판이
        되어 변동과 영향 범위와 조치로 이어집니다. 문서가 가리키는 개체가 개정 뒤에 바뀌면 그 문서는 <strong>낡은 문서</strong>로
        표시됩니다.
      </p>
      {packs.kind === "loading" && <p role="status">Pack 의 목록을 읽는 중입니다…</p>}
      {packs.kind === "failed" && <p role="alert">{packs.message}</p>}
      {packs.kind === "loaded" && (
        <form
          onSubmit={(event) => {
            event.preventDefault();
            apply(packId);
          }}
        >
          <p>
            <label htmlFor="documents-pack">Pack</label>{" "}
            <select id="documents-pack" value={packId} onChange={(event) => choose(event.target.value)}>
              <option value="">고르세요</option>
              {packs.packs.map((pack) => (
                <option key={pack.packId} value={pack.packId}>
                  {pack.label} ({pack.packId})
                </option>
              ))}
            </select>{" "}
            <label htmlFor="documents-as-of">조회 시점</label>{" "}
            <input
              id="documents-as-of"
              type="date"
              // 서버가 받는 날짜의 범위다 (D7 2절).
              min="0001-01-01"
              max="9999-12-31"
              value={asOf}
              onChange={(event) => setAsOf(event.target.value)}
            />{" "}
            <label htmlFor="documents-query">번호와 제목에서 찾기</label>{" "}
            <input id="documents-query" type="search" maxLength={200} value={query} onChange={(event) => setQuery(event.target.value)} />{" "}
            <label>
              <input type="checkbox" checked={staleOnly} onChange={(event) => setStaleOnly(event.target.checked)} /> 낡은 문서만
            </label>{" "}
            <button type="submit" disabled={!packId || listing.kind === "loading"}>
              보기
            </button>
          </p>
          <p>
            <small>조회 시점을 비우면 서버가 오늘로 답합니다. 그 날 유효한 개정과 연결, 낡았는가가 그 날의 것입니다.</small>
          </p>
        </form>
      )}

      {listing.kind === "loading" && <p role="status">문서를 읽는 중입니다…</p>}
      {listing.kind === "failed" && <p role="alert">{listing.message}</p>}
      {listing.kind === "loaded" && (
        <>
          <h2>문서의 목록</h2>
          <p data-testid="documents-as-of-answer">
            조회 시점 <strong>{listing.list.asOf}</strong> 로 본 것입니다.
          </p>
          {listing.list.documents.length === 0 ? (
            <p data-testid="documents-none">
              {listing.list.total === 0 ? "맞는 문서가 없습니다." : "이 자리에는 문서가 없습니다."}
            </p>
          ) : (
            <table aria-label="문서">
              <thead>
                <tr>
                  <th scope="col">문서 번호</th>
                  <th scope="col">제목</th>
                  <th scope="col">유형</th>
                  <th scope="col">유효한 개정</th>
                  <th scope="col">연결</th>
                  <th scope="col">상태</th>
                  <th scope="col">보기</th>
                </tr>
              </thead>
              <tbody>
                {listing.list.documents.map((document) => (
                  <tr key={document.documentId} data-document-id={document.documentId} data-stale={document.stale}>
                    <td>{document.documentNo}</td>
                    <td>{document.title}</td>
                    <td>{document.documentType}</td>
                    <td data-testid="document-effective">
                      {document.effectiveRevision
                        ? `${document.effectiveRevision.revisionNo} (${document.effectiveRevision.validFrom} 부터)`
                        : "없음 (확정한 개정이 없거나 아직 유효하지 않습니다)"}
                    </td>
                    <td data-testid="document-link-count">{document.linkCount}</td>
                    <td data-testid="document-stale">
                      {document.stale ? <Badge tone="warn">낡음</Badge> : document.effectiveRevision ? <Badge tone="ok">그대로</Badge> : ""}
                    </td>
                    <td>
                      <button type="button" onClick={() => setSelected(document.documentId)}>
                        {document.documentNo} 열기
                      </button>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
          <Pager
            total={listing.list.total}
            offset={listing.list.offset}
            limit={listing.list.limit}
            shown={listing.list.documents.length}
            onMove={(next) => refresh(next)}
          />

          <h2>글에서 찾기</h2>
          <form
            onSubmit={(event) => {
              event.preventDefault();
              void search(0);
            }}
          >
            <p>
              <label htmlFor="documents-text">찾을 글자</label>{" "}
              <input id="documents-text" type="search" maxLength={200} value={text} onChange={(event) => setText(event.target.value)} />{" "}
              {modelEnabled && (
                <>
                  <label htmlFor="documents-mode">찾는 방식</label>{" "}
                  <select id="documents-mode" value={mode} onChange={(event) => setMode(event.target.value === "semantic" ? "semantic" : "text")}>
                    <option value="text">글자로</option>
                    <option value="semantic">뜻으로</option>
                  </select>{" "}
                </>
              )}
              <button type="submit" disabled={text.trim() === "" || searching.kind === "loading"}>
                글에서 찾기
              </button>
            </p>
            <p>
              <small>
                {mode === "semantic"
                  ? "조회 시점에 유효한 개정의 글 가운데 뜻이 가까운 조각을 가까운 차례로 보입니다. 찾을 글이 서버에 설정된 AI 모델로 나갑니다. 벡터를 만들어 둔 조각에서만 찾습니다."
                  : "조회 시점에 유효한 개정의 글에서 글자 그대로 찾습니다 (띄어쓰기가 다르면 찾지 못합니다). 순서는 문서 번호와 그 안의 차례입니다."}
              </small>
            </p>
          </form>
          {modelEnabled && canWrite && (
            <p>
              <button type="button" disabled={embedding.kind === "running"} onClick={() => void embed()} data-testid="documents-embed">
                벡터 만들기
              </button>{" "}
              <small>
                뜻으로 찾으려면 조각의 벡터가 있어야 합니다. 이 Pack 의 확정한 개정의 글이 서버에 설정된 AI 모델로 나갑니다.
              </small>
            </p>
          )}
          {embedding.kind === "running" && <p role="status">벡터를 만드는 중입니다…</p>}
          {embedding.kind === "failed" && <p role="alert">{embedding.message}</p>}
          {embedding.kind === "done" && (
            <p role="status" data-testid="documents-embed-outcome">
              {embedding.message}
            </p>
          )}
          {searching.kind === "loading" && <p role="status">찾는 중입니다…</p>}
          {searching.kind === "failed" && <p role="alert">{searching.message}</p>}
          {searching.kind === "loaded" && (
            <section aria-label="찾은 글">
              <p data-testid="search-as-of">
                조회 시점 <strong>{searching.result.asOf}</strong> 에 유효한 개정의 글에서 찾은 것입니다.
                {searching.result.mode === "semantic" && ` 모델 ${searching.result.modelName} 의 벡터로 견줘, 뜻이 가까운 차례입니다.`}
              </p>
              {searching.result.mode === "semantic" && (searching.result.notEmbeddedCount ?? 0) > 0 && (
                <p data-testid="search-not-embedded">
                  벡터가 없어 견주지 못한 조각이 {searching.result.notEmbeddedCount}개 있습니다. 벡터를 만들면 함께 찾습니다.
                </p>
              )}
              {searching.result.hits.length === 0 ? (
                <p data-testid="search-none">
                  {searching.result.total > 0
                    ? "이 자리에는 찾은 것이 없습니다."
                    : searching.result.mode === "semantic"
                      ? "견줄 조각이 없습니다 (이 조회 시점에 유효한 개정의 조각에 벡터가 없습니다)."
                      : `'${searching.result.q}' 이(가) 든 글이 없습니다.`}
                </p>
              ) : (
                <ul aria-label="맞은 조각">
                  {searching.result.hits.map((hit) => (
                    <li key={`${hit.documentId} ${hit.revisionNo} ${hit.fragmentSeq}`} data-document-id={hit.documentId}>
                      <button type="button" onClick={() => setSelected(hit.documentId)}>
                        {hit.documentNo} {hit.title}
                      </button>{" "}
                      <small>
                        개정 {hit.revisionNo}, {hit.pageNo !== null && hit.pageNo !== undefined ? `${hit.pageNo}쪽 ` : ""}
                        {hit.locator}
                      </small>
                      {hit.score !== null && hit.score !== undefined && <small data-testid="search-score"> 가까움 {hit.score}</small>}
                      <br />
                      <Snippet hit={hit} />
                    </li>
                  ))}
                </ul>
              )}
              <Pager
                total={searching.result.total}
                offset={searching.result.offset}
                limit={searching.result.limit}
                shown={searching.result.hits.length}
                onMove={(next) => void search(next, searching.result.mode, searching.result.q)}
              />
            </section>
          )}
        </>
      )}

      {packId && canWrite && (
        <Upload
          key={packId}
          packId={packId}
          onUploaded={(documentId) => {
            refresh();
            setSelected(documentId);
          }}
        />
      )}
      {packId && !canWrite && (
        <p data-testid="documents-read-only">
          문서를 올리고 연결을 확인하고 개정을 확정하려면 판 올리기 권한이 있어야 합니다. 목록과 글은 그대로 봅니다.
        </p>
      )}

      {selected && (
        <DocumentDetail
          key={selected}
          documentId={selected}
          asOf={answered}
          canWrite={canWrite}
          canSuggest={canWrite && session?.documentModelEnabled === true}
          onChanged={() => refresh()}
          onClose={() => setSelected(null)}
        />
      )}
    </section>
  );
}

// 맞은 곳의 앞뒤 글. 맞은 자리는 서버가 준 것이다 (그 조각의 글에서의 자리): 앞뒤 글 안의 자리로 옮겨 굵게 보인다.
function Snippet({ hit }: { hit: SearchHit }) {
  const start = hit.matchStart - hit.snippetStart;
  const end = hit.matchEnd - hit.snippetStart;
  return (
    <span data-testid="search-snippet">
      {hit.snippetStart > 0 ? "…" : ""}
      {hit.snippet.slice(0, start)}
      {end > start && <mark>{hit.snippet.slice(start, end)}</mark>}
      {hit.snippet.slice(end)}
    </span>
  );
}

// 문서의 개정을 원문과 함께 올린다 (uploadDocument). 올리면 초안이다: 연결을 확인한 뒤 확정한다.
function Upload({ packId, onUploaded }: { packId: string; onUploaded: (documentId: string) => void }) {
  const [documentType, setDocumentType] = useState("");
  const [documentNo, setDocumentNo] = useState("");
  const [title, setTitle] = useState("");
  const [revisionNo, setRevisionNo] = useState("");
  const [validFrom, setValidFrom] = useState("");
  const [file, setFile] = useState<File | null>(null);
  const [state, setState] = useState<Uploading>({ kind: "idle" });
  const fileInput = useRef<HTMLInputElement>(null);

  async function upload() {
    if (!file) {
      return;
    }
    setState({ kind: "running" });
    try {
      const { data, error, response } = await api.POST("/api/v1/documents", {
        // 규격은 파일을 글자로 적는다 (형식: binary). 실제로 보내는 것은 아래에서 만드는 폼이다.
        body: { packId, documentType, documentNo, title, revisionNo, validFrom, file: file.name },
        bodySerializer() {
          const form = new FormData();
          // 앞뒤 빈칸은 떼고 보낸다 (서버는 빈칸이 붙은 값을 받지 않는다).
          form.append("packId", packId);
          form.append("documentType", documentType.trim());
          form.append("documentNo", documentNo.trim());
          form.append("title", title.trim());
          form.append("revisionNo", revisionNo.trim());
          form.append("validFrom", validFrom);
          form.append("file", file);
          return form;
        },
      });
      if (data) {
        setState({ kind: "done", documentId: data.document.documentId });
        // 올린 값은 비운다: 한 번 더 누르면 같은 개정이 겹친다고 거부된다. 유형과 번호는 다음 개정을 올릴 때 다시 쓴다.
        setRevisionNo("");
        setValidFrom("");
        setFile(null);
        if (fileInput.current) {
          fileInput.current.value = "";
        }
        onUploaded(data.document.documentId);
      } else {
        setState({ kind: "failed", message: messageOf(error, response.status) });
      }
    } catch {
      setState({ kind: "failed", message: CONNECTION_FAILED });
    }
  }

  const ready = documentType.trim() && documentNo.trim() && title.trim() && revisionNo.trim() && validFrom && file;
  return (
    <section aria-label="문서 올리기">
      <h2>문서 올리기</h2>
      <p>
        <small>
          받는 원문은 글자 파일 (txt, md), PDF, 워드 (docx), 한글 (hwp, hwpx)입니다. 올리면 초안으로 들어가고, 글에서 찾은 개체가
          연결로 제안됩니다. 문서 유형은 Pack 이 문서로 쓴다고 적은 개체 유형입니다.
        </small>
      </p>
      <form
        onSubmit={(event) => {
          event.preventDefault();
          void upload();
        }}
      >
        <p>
          <label htmlFor="upload-type">문서 유형</label>{" "}
          <input id="upload-type" value={documentType} onChange={(event) => setDocumentType(event.target.value)} required />{" "}
          <label htmlFor="upload-no">문서 번호</label>{" "}
          <input id="upload-no" maxLength={100} value={documentNo} onChange={(event) => setDocumentNo(event.target.value)} required />{" "}
          <label htmlFor="upload-title">제목</label>{" "}
          <input id="upload-title" value={title} onChange={(event) => setTitle(event.target.value)} required />
        </p>
        <p>
          <label htmlFor="upload-revision">개정 번호</label>{" "}
          <input id="upload-revision" value={revisionNo} onChange={(event) => setRevisionNo(event.target.value)} required />{" "}
          <label htmlFor="upload-valid-from">유효 시작일</label>{" "}
          <input
            id="upload-valid-from"
            type="date"
            min="0001-01-01"
            max="9999-12-31"
            value={validFrom}
            onChange={(event) => setValidFrom(event.target.value)}
            required
          />{" "}
          <label htmlFor="upload-file">원문</label>{" "}
          <input
            id="upload-file"
            ref={fileInput}
            type="file"
            accept=".txt,.md,.pdf,.docx,.hwp,.hwpx"
            onChange={(event) => setFile(event.target.files?.[0] ?? null)}
          />{" "}
          <button type="submit" disabled={!ready || state.kind === "running"}>
            문서 올리기
          </button>
        </p>
      </form>
      {state.kind === "running" && <p role="status">올리는 중입니다…</p>}
      {state.kind === "failed" && <p role="alert">{state.message}</p>}
      {state.kind === "done" && (
        <p role="status" data-testid="upload-done">
          올렸습니다. 아래에서 연결을 확인한 뒤 개정을 확정하세요.
        </p>
      )}
    </section>
  );
}
