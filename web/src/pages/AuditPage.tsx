import { type FormEvent, useContext, useEffect, useRef, useState } from "react";
import { api, type AuditChainCheck, type AuditRecordList } from "../api/client";
import { CONNECTION_FAILED, messageOf } from "../api/problem";
import { SessionContext } from "../session";
import { formatInstant } from "../time";
import { ExportButtons } from "./ExportButtons";
import { Pager } from "./Pager";
import { can } from "../roles";
import { Badge } from "../Badge";

// 감사 기록 화면 (카드 E-22, D7 9절 "감사 기록 보기", D2 AD-409, AD-414). 감사 보기 권한이 있는 사람 (시스템 운영자)만 본다.
// 서버의 listAuditRecords (docs/api/openapi.yaml) 의 값을 그대로 보여 준다.
//
// 이 화면은 계산하지 않는다.
// - 줄을 거르거나 다시 정렬하거나 세지 않는다. 줄과 순서(가장 최근 것부터), 전체 수는 서버가 준 것이다.
// - 요청 하나의 두 줄(시작, 결과)을 묶지 않는다. 저장된 줄 그대로 보인다.
// - 날짜를 시각으로 바꾸지 않는다. 날짜를 그대로 보내고, 어느 시간대의 하루인지는 서버가 정한다.
//
// 메뉴를 감추는 것은 편의일 뿐이다: 권한은 서버가 확인한다.

type Outcome = "STARTED" | "SUCCESS" | "DENIED" | "FAILED";

const OUTCOMES: { value: Outcome; label: string }[] = [
  { value: "STARTED", label: "시작" },
  { value: "SUCCESS", label: "성공" },
  { value: "DENIED", label: "거부" },
  { value: "FAILED", label: "실패" },
];

type Filter = { actor: string; action: string; outcome: "" | Outcome; from: string; to: string };

const NO_FILTER: Filter = { actor: "", action: "", outcome: "", from: "", to: "" };

type View =
  | { kind: "loading" }
  | { kind: "loaded"; list: AuditRecordList }
  | { kind: "failed"; message: string };

type ChainView =
  | { kind: "idle" }
  | { kind: "checking" }
  | { kind: "checked"; check: AuditChainCheck }
  | { kind: "failed"; message: string };

// 어긋난 까닭의 문구. 서버가 준 값(brokenReason)을 우리말로 옮길 뿐이다.
const BREAK_REASONS: Record<NonNullable<AuditChainCheck["brokenReason"]>, string> = {
  PREVIOUS_MISMATCH: "이 줄이 적어 둔 앞 줄의 해시가 실제 앞 줄과 다릅니다: 앞의 줄이 지워졌거나 줄이 끼어들었습니다.",
  CONTENT_MISMATCH: "이 줄의 내용으로 다시 계산한 해시가 적어 둔 해시와 다릅니다: 이 줄의 내용이나 해시가 고쳐졌습니다.",
  KEY_MISSING:
    "이 줄은 열쇠로 서명한 줄인데 이 설치에 감사 기록의 열쇠가 없어 맞는지 볼 수 없습니다: 서버를 다루는 사람에게 설치 폴더의 .env 에 감사 기록의 열쇠가 있는지 물어보세요.",
  UNSIGNED_AFTER_SIGNED: "열쇠로 서명한 줄 뒤에 서명하지 않은 줄이 있습니다: 열쇠 없이 이어 붙인 줄입니다.",
};

// 감사 기록의 해시 체인 검증 (카드 E-27, D7 9절 "감사 기록의 검증", D2 AD-445).
// 서버의 verifyAuditChain 의 답을 그대로 보인다. 화면은 해시를 계산하거나 줄을 견주지 않는다.
function AuditChainPanel() {
  const [view, setView] = useState<ChainView>({ kind: "idle" });
  const latest = useRef(0);

  async function verify() {
    const turn = ++latest.current;
    setView({ kind: "checking" });
    try {
      const { data, error, response } = await api.GET("/api/v1/audit-chain-check");
      if (turn !== latest.current) {
        return;
      }
      if (!data) {
        setView({ kind: "failed", message: messageOf(error, response.status) });
        return;
      }
      setView({ kind: "checked", check: data });
    } catch {
      if (turn === latest.current) {
        setView({ kind: "failed", message: CONNECTION_FAILED });
      }
    }
  }

  return (
    <section aria-labelledby="audit-chain-title">
      <h2 id="audit-chain-title">기록이 고쳐지지 않았는지 검증</h2>
      <p>
        감사 기록의 줄마다 앞 줄과 이어진 해시가 있습니다. 검증하면 처음부터 모든 줄을 다시 계산해, 고쳐지거나 가운데가
        지워진 줄이 있는지 찾습니다. 검증한 것도 기록에 남습니다.{" "}
        <button type="button" onClick={() => void verify()} disabled={view.kind === "checking"}>
          감사 기록 검증
        </button>
      </p>
      {view.kind === "checking" && <p role="status">감사 기록을 검증하는 중입니다…</p>}
      {view.kind === "failed" && <p role="alert">{view.message}</p>}
      {view.kind === "checked" && view.check.intact && (
        <div role="status" data-testid="audit-chain-result">
          <p>
            모든 줄이 이어져 있습니다. 확인한 줄 {view.check.checkedCount}건
            {view.check.lastId !== null && <> (마지막은 {view.check.lastId}번 줄)</>}.
          </p>
          <p data-testid="audit-chain-signing">
            {view.check.signing
              ? `이 설치는 새 줄을 열쇠로 서명합니다. 확인한 줄 가운데 서명한 줄 ${view.check.signedCount}건${
                  view.check.firstSignedId !== null ? ` (서명한 첫 줄은 ${view.check.firstSignedId}번 줄)` : ""
                }. 서명한 첫 줄의 번호도 따로 적어 두세요: 다음에 검증할 때 이 번호가 뒤로 밀려 있으면 그 앞의 줄들이 바뀐 것입니다.`
              : "이 설치에는 감사 기록의 열쇠가 없어 새 줄을 서명하지 않습니다: 데이터베이스에 직접 손을 대 줄과 해시를 처음부터 다시 계산해 넣은 것은 이 검증으로 알 수 없습니다."}
          </p>
          {view.check.lastHash !== null && (
            <p>
              <small>
                마지막 줄의 해시: <code data-testid="audit-chain-last-hash">{view.check.lastHash}</code>
                <br />
                맨 끝의 줄들이 지워진 것은 이 검증만으로는 알 수 없습니다. 이 번호와 해시를 따로 적어 두었다가, 다음에
                검증할 때 그 번호의 줄이 그대로 있는지 견줘 보세요.
              </small>
            </p>
          )}
        </div>
      )}
      {view.kind === "checked" && !view.check.intact && (
        <div role="alert" data-testid="audit-chain-result">
          <p>
            <strong>{view.check.brokenId}번 줄에서 어긋났습니다.</strong>{" "}
            {view.check.brokenReason ? BREAK_REASONS[view.check.brokenReason] : ""}
          </p>
          <p>
            그 앞까지 확인한 줄 {view.check.checkedCount}건은 이어져 있습니다. 그 뒤의 줄은 보지 않았습니다. 데이터베이스에
            직접 손을 댄 사람이 있는지 확인하고, 백업한 것이 있으면 그 줄을 견줘 보세요.
          </p>
        </div>
      )}
    </section>
  );
}

export function AuditPage() {
  const session = useContext(SessionContext);
  // 감사 기록은 "감사 보기" 권한이 있는 사람이 본다 (D2 AD-414, AD-486).
  const admin = can(session, "AUDIT_READ");
  // 칸에 적고 있는 조건과, 마지막으로 찾은 조건. 쪽을 넘길 때는 찾은 조건으로 넘긴다.
  const [draft, setDraft] = useState<Filter>(NO_FILTER);
  const searched = useRef<Filter>(NO_FILTER);
  // 찾았을 때의 맨 위 줄의 id. 쪽을 넘길 때 이 값을 보내 목록을 붙든다 (D2 AD-424): 쪽을 받는 일 자체가 감사 기록을
  // 더하므로, 붙들지 않으면 넘길 때마다 목록이 밀려 앞 쪽의 줄이 다시 나온다. 찾으면 놓고 새로 붙든다.
  const pinned = useRef<number | null>(null);
  const [view, setView] = useState<View>({ kind: "loading" });
  // 늦게 온 답이 새 답을 덮지 않게 한다.
  const latest = useRef(0);

  // pin: 찾기(새로 붙든다)인가, 쪽 넘기기(붙든 것을 보낸다)인가.
  async function load(filter: Filter, offset: number, pin: "new" | "keep" = "new") {
    const turn = ++latest.current;
    searched.current = filter;
    if (pin === "new") {
      pinned.current = null;
    }
    setView({ kind: "loading" });
    try {
      const query = {
        ...(filter.actor ? { actor: filter.actor } : {}),
        ...(filter.action ? { action: filter.action } : {}),
        ...(filter.outcome ? { outcome: filter.outcome } : {}),
        ...(filter.from ? { from: filter.from } : {}),
        ...(filter.to ? { to: filter.to } : {}),
        ...(pinned.current !== null ? { maxId: pinned.current } : {}),
        offset,
      };
      const { data, error, response } = await api.GET("/api/v1/audit-records", { params: { query } });
      if (turn !== latest.current) {
        return;
      }
      if (data && pin === "new") {
        pinned.current = data.records[0]?.id ?? null;
      }
      setView(data ? { kind: "loaded", list: data } : { kind: "failed", message: messageOf(error, response.status) });
    } catch {
      if (turn === latest.current) {
        setView({ kind: "failed", message: CONNECTION_FAILED });
      }
    }
  }

  useEffect(() => {
    if (admin) {
      void load(NO_FILTER, 0);
    }
    // 처음 열릴 때 한 번 받는다.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [admin]);

  function search(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    // 서버는 글자 그대로 같은 줄만 찾는다. 붙여 넣다 딸려 온 앞뒤 빈칸은 떼고 찾고, 칸에도 뗀 값을 보인다.
    const trimmed = { ...draft, actor: draft.actor.trim(), action: draft.action.trim() };
    setDraft(trimmed);
    void load(trimmed, 0);
  }

  if (!admin) {
    return (
      <section aria-labelledby="audit-title">
        <h1 id="audit-title">감사 기록</h1>
        <p role="alert">감사 기록은 시스템 운영자의 역할이 있는 사용자만 볼 수 있습니다. 필요하면 시스템 운영자에게 요청하세요.</p>
      </section>
    );
  }

  return (
    <section aria-labelledby="audit-title">
      <h1 id="audit-title">감사 기록</h1>
      <p>
        누가 언제 무엇을 조회하거나 바꿨는지의 기록입니다. 가장 최근 것부터 보입니다. 요청 하나는 보통 두 줄입니다 (하기
        전의 "시작"과 끝난 뒤의 결과). 이 화면을 보는 것도 기록에 남습니다.
      </p>

      <form onSubmit={search}>
        <p>
          <label htmlFor="audit-actor">누가</label>{" "}
          <input
            id="audit-actor"
            name="actor"
            value={draft.actor}
            maxLength={200}
            onChange={(e) => setDraft({ ...draft, actor: e.target.value })}
            size={16}
          />{" "}
          <label htmlFor="audit-action">무엇을</label>{" "}
          <input
            id="audit-action"
            name="action"
            value={draft.action}
            maxLength={100}
            onChange={(e) => setDraft({ ...draft, action: e.target.value })}
            size={20}
          />{" "}
          <label htmlFor="audit-outcome">결과</label>{" "}
          <select
            id="audit-outcome"
            value={draft.outcome}
            onChange={(e) => setDraft({ ...draft, outcome: e.target.value as Filter["outcome"] })}
          >
            <option value="">모두</option>
            {OUTCOMES.map((outcome) => (
              <option key={outcome.value} value={outcome.value}>
                {outcome.label}
              </option>
            ))}
          </select>
        </p>
        <p>
          <label htmlFor="audit-from">시작 날짜</label>{" "}
          <input
            id="audit-from"
            name="from"
            type="date"
            min="0001-01-01"
            max="9999-12-31"
            value={draft.from}
            onChange={(e) => setDraft({ ...draft, from: e.target.value })}
          />{" "}
          <label htmlFor="audit-to">끝 날짜</label>{" "}
          <input
            id="audit-to"
            name="to"
            type="date"
            min="0001-01-01"
            max="9999-12-31"
            value={draft.to}
            onChange={(e) => setDraft({ ...draft, to: e.target.value })}
          />{" "}
          <button type="submit" disabled={view.kind === "loading"}>
            찾기
          </button>
        </p>
        <p>
          <small data-testid="audit-filter-hint">
            누가는 아이디, 무엇을은 기능의 이름(listPacks 따위)이 글자 그대로 같은 줄을 찾습니다. 끝 날짜의 하루도
            들어갑니다. 비운 조건은 거르지 않습니다. 역할이 모자라 막힌 시도는 그 기능의 이름이 아니라 accessDenied 로
            남습니다: 무엇을에 accessDenied 를 적어 찾고, 어느 주소였는지는 줄의 대상에서 봅니다.
          </small>
        </p>
      </form>

      <AuditChainPanel />

      {view.kind === "loading" && <p role="status">감사 기록을 불러오는 중입니다…</p>}
      {view.kind === "failed" && <p role="alert">{view.message}</p>}
      {view.kind === "loaded" && (
        <>
          {view.list.total === 0 ? (
            <p role="status">맞는 감사 기록이 없습니다. 조건을 바꿔 다시 찾아보세요.</p>
          ) : (
            <>
              <Pager
                total={view.list.total}
                offset={view.list.offset}
                limit={view.list.limit}
                shown={view.list.records.length}
                onMove={(offset) => void load(searched.current, offset, "keep")}
              />
              {/* 지금 찾은 조건과, 찾은 때의 맨 위 줄의 번호까지로 받는다 (쪽을 넘길 때 쓰는 것과 같은 번호다): 위의 전체 건수와
                  파일의 줄의 수가 같다. 그 뒤에 남은 줄 (이 내보내기의 줄도)은 담기지 않는다 (카드 E-34). */}
              <ExportButtons
                label="감사 기록 내보내기"
                request={(format) =>
                  api.GET("/api/v1/audit-record-exports", {
                    params: {
                      query: {
                        ...(view.list.actor ? { actor: view.list.actor } : {}),
                        ...(view.list.action ? { action: view.list.action } : {}),
                        ...(view.list.outcome ? { outcome: view.list.outcome } : {}),
                        ...(view.list.from ? { from: view.list.from } : {}),
                        ...(view.list.to ? { to: view.list.to } : {}),
                        ...(pinned.current !== null ? { maxId: pinned.current } : {}),
                        format,
                      },
                    },
                    parseAs: "blob",
                  })
                }
              />
              {view.list.maxId !== null && (
                <p data-testid="audit-pinned">
                  <small>찾은 때까지의 기록입니다. 그 뒤에 남은 것을 보려면 찾기를 다시 누르세요.</small>
                </p>
              )}
              {view.list.records.length === 0 ? (
                <p role="status">이 자리에는 줄이 없습니다. 이전으로 돌아가세요.</p>
              ) : (
                <table aria-label="감사 기록" className="audit-records">
                  <thead>
                    <tr>
                      <th scope="col">번호</th>
                      <th scope="col">언제</th>
                      <th scope="col">누가</th>
                      <th scope="col">무엇을</th>
                      <th scope="col">대상</th>
                      <th scope="col">조회 시점</th>
                      <th scope="col">결과</th>
                      <th scope="col">내용</th>
                    </tr>
                  </thead>
                  <tbody>
                    {view.list.records.map((record) => (
                      <tr key={record.id} data-record-id={record.id}>
                        <td>{record.id}</td>
                        <td>
                          <time dateTime={record.occurredAt}>{formatInstant(record.occurredAt, session?.timeZone)}</time>
                        </td>
                        <td>{record.actor ?? <small>(모름)</small>}</td>
                        <td>
                          <code>{record.action}</code>
                        </td>
                        <td>{record.target ?? ""}</td>
                        <td>{record.asOf ?? ""}</td>
                        <td>
                          <Badge value={record.outcome}>{OUTCOMES.find((outcome) => outcome.value === record.outcome)?.label ?? record.outcome}</Badge>
                          {record.httpStatus !== null && <small> ({record.httpStatus})</small>}
                          {record.startedId !== null && <small> 시작의 줄 {record.startedId}</small>}
                        </td>
                        <td>{record.detail ?? ""}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              )}
            </>
          )}
        </>
      )}
    </section>
  );
}
