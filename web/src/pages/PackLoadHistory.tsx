import { useCallback, useContext, useEffect, useState } from "react";
import { api, type PackLoadChangeList, type PackLoadHistory as History } from "../api/client";
import { CONNECTION_FAILED, messageOf } from "../api/problem";
import { Pager } from "./Pager";
import { can } from "../roles";
import { SessionContext } from "../session";
import { formatInstant } from "../time";
import { Badge } from "../Badge";

// Pack 의 적재 이력 (카드 B-30, D2 AD-458). 저장된 정의가 바뀐 적재마다 한 줄이고, 펼치면 무엇이 무엇에서 무엇으로
// 바뀌었는지가 보인다. 서버의 listPackLoads, listPackLoadChanges 의 값을 그 순서 그대로 보여 준다.
//
// 이 화면은 계산하지 않는다: 무엇이 바뀌었는지, 몇 줄인지, 어떤 순서인지는 서버가 정한다. 화면은 종류와 값의 이름에
// 사람이 읽는 말을 붙일 뿐이다 (모르는 이름은 서버가 준 그대로 보인다).

const KIND_LABEL: Record<string, string> = {
  PACK: "Pack 자신",
  ENTITY_TYPE: "개체 유형",
  RELATION_TYPE: "관계 유형",
  ATTRIBUTE: "속성",
  LOCALIZED_LABEL: "언어별 이름표",
  CONSTRAINTS: "제약",
  MAPPING: "입력 자료와 매핑",
  RULE: "규칙",
  ASSIGNMENT: "담당자 배정 표",
};

const CHANGE_LABEL: Record<string, string> = { ADDED: "더함", REMOVED: "뺌", CHANGED: "바꿈" };

// 값의 이름에 붙이는 말. 여기에 없는 이름은 서버가 준 이름만 보인다.
const FIELD_LABEL: Record<string, string> = {
  label: "이름표",
  defaultMaxDepth: "영향 범위의 최대 깊이의 기본값",
  parents: "상위 유형",
  displayNameAttribute: "표시 이름 속성",
  sourceType: "출발 유형",
  targetType: "도착 유형",
  impactDirection: "영향 방향",
  entityType: "개체 유형",
  valueFormat: "값의 형식",
  text: "제약의 글",
  priority: "우선순위",
  changeKinds: "걸리는 변동의 종류",
  actionText: "할 일",
  dueInDays: "기한의 일수",
  enabled: "켜짐",
  assigneeRole: "담당 역할",
  assigneeScopeAttribute: "담당자를 가르는 속성",
  assignee: "담당자",
};

type Loads = { kind: "loading" } | { kind: "loaded"; history: History } | { kind: "failed"; message: string };

// 앞의 적재로 되돌리기 (카드 B-36, D7 "앞의 버전으로 되돌리기", D2 AD-540). 서버의 rollbackPack 을 부른다.
// 되돌릴 수 있는지와 무엇이 바뀌는지는 서버가 정한다: 화면은 서버가 보관했다고 알린 적재에 단추를 보이고, 받지 않은
// 까닭을 그대로 보인다. 승인을 요구하는 설치이면 서버가 그렇게 답하고, 화면은 되돌리기를 요청한다 (requestPackLoad).
type Rollback =
  | { kind: "idle" }
  | { kind: "confirming"; seq: number }
  | { kind: "running"; seq: number }
  | { kind: "done"; message: string }
  | { kind: "failed"; message: string };

const OUTCOME_LABEL: Record<string, string> = { LOADED: "처음 적재", UPDATED: "고쳐 적재", ROLLED_BACK: "되돌리기" };

export function PackLoadHistory({
  packId,
  loadedAt,
  notice = null,
  onNoticeCleared,
  onRolledBack,
}: {
  packId: string;
  loadedAt: string;
  // 방금 되돌린 결과의 문구. 되돌리면 부르는 쪽이 정의를 다시 받고 이 부분이 다시 그려지므로, 부르는 쪽이 들고 있다가 준다.
  notice?: string | null;
  // 다음 일 (다른 되돌리기, 내려받기)을 시작해 그 문구를 지울 때 부른다.
  onNoticeCleared?: () => void;
  // 되돌려 정의가 바뀌었다. 부르는 쪽이 그 문구를 들고 정의를 다시 받는다.
  onRolledBack?: (message: string) => void;
}) {
  const session = useContext(SessionContext);
  const mayManage = can(session, "PACK_MANAGE");
  const [rollback, setRollback] = useState<Rollback>({ kind: "idle" });
  // 정의 파일을 받지 못한 까닭. 되돌리기의 상태와 섞지 않는다.
  const [downloadFailed, setDownloadFailed] = useState<string | null>(null);

  // 그 적재의 보관한 정의 파일을 묶음으로 내려받는다 (카드 B-37, D2 AD-542). 서버가 준 파일을 그대로 저장한다.
  async function download(seq: number) {
    setDownloadFailed(null);
    onNoticeCleared?.();
    try {
      const { data, error, response } = await api.GET("/api/v1/pack-load-archives", {
        params: { query: { packId, seq } },
        parseAs: "blob",
      });
      if (!data) {
        setDownloadFailed(messageOf(error, response.status));
        return;
      }
      const found = /filename="([^"]+)"/.exec(response.headers.get("Content-Disposition") ?? "");
      const url = URL.createObjectURL(data);
      const link = document.createElement("a");
      link.href = url;
      link.download = found?.[1] ?? `${packId}-load${seq}.zip`;
      document.body.append(link);
      link.click();
      link.remove();
      // 주소는 조금 뒤에 지운다: 누르자마자 지우면 브라우저에 따라 내려받기를 시작하기 전에 주소가 사라진다.
      window.setTimeout(() => URL.revokeObjectURL(url), 60_000);
    } catch {
      setDownloadFailed(CONNECTION_FAILED);
    }
  }

  async function rollBack(seq: number, version: string) {
    setRollback({ kind: "running", seq });
    try {
      const { data, error, response } = await api.POST("/api/v1/pack-rollbacks", { body: { packId, seq } });
      if (data) {
        const message = `${seq}번째 적재 (버전 ${version})로 되돌렸습니다. 그 뒤의 계산부터 이 정의가 쓰입니다.`;
        if (onRolledBack) {
          setRollback({ kind: "idle" });
          onRolledBack(message);
        } else {
          setRollback({ kind: "done", message });
        }
        void load();
        return;
      }
      if ((error as { code?: string } | undefined)?.code !== "PACK_LOAD_APPROVAL_REQUIRED") {
        setRollback({ kind: "failed", message: messageOf(error, response.status) });
        return;
      }
      // 승인을 요구하는 설치다: 되돌리기를 요청한다.
      const asked = await api.POST("/api/v1/pack-load-requests", { body: { packId, rollbackToSeq: seq } });
      setRollback(
        asked.data
          ? {
              kind: "done",
              message: `${seq}번째 적재 (버전 ${version})로 되돌리기를 요청했습니다. Pack 관리 권한이 있는 다른 사람이 승인하면 되돌려집니다.`,
            }
          : { kind: "failed", message: messageOf(asked.error, asked.response.status) },
      );
    } catch {
      setRollback({ kind: "failed", message: CONNECTION_FAILED });
    }
  }

  const [offset, setOffset] = useState(0);
  const [view, setView] = useState<Loads>({ kind: "loading" });
  const [opened, setOpened] = useState<number[]>([]);

  const load = useCallback(
    async () => {
      setView({ kind: "loading" });
      try {
        const { data, error, response } = await api.GET("/api/v1/pack-loads", {
          params: { query: { packId, ...(offset > 0 ? { offset } : {}) } },
        });
        setView(data ? { kind: "loaded", history: data } : { kind: "failed", message: messageOf(error, response.status) });
      } catch {
        setView({ kind: "failed", message: CONNECTION_FAILED });
      }
    },
    // 다시 적재되면 (적재한 때가 바뀌면) 이력을 다시 받는다.
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [packId, offset, loadedAt],
  );

  useEffect(() => {
    void load();
  }, [load]);

  return (
    <section aria-labelledby="pack-loads-title">
      <h2 id="pack-loads-title">적재 이력</h2>
      <p>
        <small>
          저장된 정의가 바뀐 적재마다 한 줄입니다. 같은 내용을 같은 버전으로 다시 적재한 것과 거부된 적재는 여기에 없습니다
          (감사 기록에 있습니다).
        </small>
      </p>
      {view.kind === "loading" && <p role="status">적재 이력을 불러오는 중입니다…</p>}
      {view.kind === "failed" && (
        <p role="alert">
          {view.message}{" "}
          <button type="button" onClick={() => void load()}>
            다시 불러오기
          </button>
        </p>
      )}
      {view.kind === "loaded" && view.history.total === 0 && (
        <p data-testid="pack-loads-empty">
          남은 적재 이력이 없습니다. 이 기능보다 먼저 적재된 Pack 입니다: 다음에 고쳐 적재할 때부터 남습니다.
        </p>
      )}
      {(rollback.kind === "done" || (rollback.kind === "idle" && notice !== null)) && (
        <p role="status" data-testid="rollback-result">
          {rollback.kind === "done" ? rollback.message : notice}
        </p>
      )}
      {downloadFailed !== null && (
        <p role="alert" data-testid="archive-download-failed">
          {downloadFailed}
        </p>
      )}
      {rollback.kind === "failed" && (
        <p role="alert" data-testid="rollback-failed">
          {rollback.message}
        </p>
      )}
      {view.kind === "loaded" && view.history.total > 0 && (
        <>
          {/* 한 쪽에 다 들어오면 쪽을 넘기는 단추를 보이지 않는다: 이 화면에는 고치는 단추가 없다. */}
          {(view.history.offset > 0 || view.history.total > view.history.loads.length) && (
            <Pager
              total={view.history.total}
              offset={view.history.offset}
              limit={view.history.limit}
              shown={view.history.loads.length}
              onMove={(next) => {
                setOpened([]);
                setOffset(next);
              }}
            />
          )}
          <table aria-labelledby="pack-loads-title">
            <thead>
              <tr>
                <th scope="col">차례</th>
                <th scope="col">적재한 때</th>
                <th scope="col">누가</th>
                <th scope="col">승인</th>
                <th scope="col">무엇을</th>
                <th scope="col">버전</th>
                <th scope="col">바뀐 것</th>
                {mayManage && <th scope="col">정의 파일과 되돌리기</th>}
              </tr>
            </thead>
            <tbody>
              {view.history.loads.map((entry, index) => {
                const isOpen = opened.includes(entry.seq);
                // 가장 뒤의 적재가 지금 적재된 것이다 (첫 쪽의 첫 줄).
                const current = view.history.offset === 0 && index === 0;
                return [
                  <tr key={entry.seq} data-load-seq={entry.seq}>
                    <td>{entry.seq}</td>
                    <td>
                      <time dateTime={entry.loadedAt}>{formatInstant(entry.loadedAt, session?.timeZone)}</time>
                    </td>
                    <td data-testid="load-by">{entry.loadedBy ?? "명령으로 적재 (누구인지 남지 않음)"}</td>
                    <td data-testid="load-approved-by">{entry.approvedBy ?? "승인 없이 적재"}</td>
                    <td data-testid="load-outcome">
                      <Badge value={entry.outcome}>{OUTCOME_LABEL[entry.outcome] ?? entry.outcome}</Badge>
                      {entry.rolledBackToSeq !== null && <small> ({entry.rolledBackToSeq}번째 적재로)</small>}
                    </td>
                    <td data-testid="load-version">
                      {entry.previousVersion === null ? entry.packVersion : `${entry.previousVersion} → ${entry.packVersion}`}
                      <br />
                      <small>형식 {entry.formatVersion}</small>
                    </td>
                    <td>
                      {entry.changeCount === 0 ? (
                        <span data-testid="load-no-changes">
                          {entry.outcome === "LOADED"
                            ? "정의 전체를 처음 넣었습니다"
                            : entry.outcome === "ROLLED_BACK"
                              ? "버전만 되돌렸습니다"
                              : "버전만 올렸습니다"}
                        </span>
                      ) : (
                        <button
                          type="button"
                          aria-expanded={isOpen}
                          onClick={() =>
                            setOpened((current) =>
                              isOpen ? current.filter((seq) => seq !== entry.seq) : [...current, entry.seq],
                            )
                          }
                        >
                          {isOpen ? `바뀐 것 ${entry.changeCount}줄 닫기` : `바뀐 것 ${entry.changeCount}줄 보기`}
                        </button>
                      )}
                    </td>
                    {mayManage && (
                      <td data-testid="load-rollback">
                        {entry.archived && (
                          <>
                            <button type="button" onClick={() => void download(entry.seq)}>
                              정의 파일 받기
                            </button>{" "}
                          </>
                        )}
                        {current ? (
                          <small>지금 적재된 것</small>
                        ) : !entry.archived ? (
                          <small>보관한 것이 없어 되돌릴 수 없습니다 (보관을 시작하기 전의 적재이거나, 적재할 때 보관하지 못했습니다)</small>
                        ) : rollback.kind === "confirming" && rollback.seq === entry.seq ? (
                          <>
                            <span>
                              버전 {entry.packVersion} 의 정의로 되돌립니다. 그 뒤의 계산부터 쓰입니다.
                            </span>{" "}
                            <button type="button" onClick={() => void rollBack(entry.seq, entry.packVersion)}>
                              되돌린다
                            </button>{" "}
                            <button type="button" onClick={() => setRollback({ kind: "idle" })}>
                              그만둔다
                            </button>
                          </>
                        ) : (
                          <button
                            type="button"
                            disabled={rollback.kind === "running"}
                            onClick={() => {
                              onNoticeCleared?.();
                              setRollback({ kind: "confirming", seq: entry.seq });
                            }}
                          >
                            이 적재로 되돌리기
                          </button>
                        )}
                      </td>
                    )}
                  </tr>,
                  isOpen && (
                    <tr key={`${entry.seq}#changes`}>
                      <td colSpan={mayManage ? 8 : 7} data-changes-of={entry.seq}>
                        <Changes packId={packId} seq={entry.seq} />
                      </td>
                    </tr>
                  ),
                ];
              })}
            </tbody>
          </table>
        </>
      )}
    </section>
  );
}

function Changes({ packId, seq }: { packId: string; seq: number }) {
  const [offset, setOffset] = useState(0);
  const [view, setView] = useState<
    { kind: "loading" } | { kind: "loaded"; list: PackLoadChangeList } | { kind: "failed"; message: string }
  >({ kind: "loading" });

  const load = useCallback(async () => {
    setView({ kind: "loading" });
    try {
      const { data, error, response } = await api.GET("/api/v1/pack-load-changes", {
        params: { query: { packId, seq, ...(offset > 0 ? { offset } : {}) } },
      });
      setView(data ? { kind: "loaded", list: data } : { kind: "failed", message: messageOf(error, response.status) });
    } catch {
      setView({ kind: "failed", message: CONNECTION_FAILED });
    }
  }, [packId, seq, offset]);

  useEffect(() => {
    void load();
  }, [load]);

  if (view.kind === "loading") {
    return <p role="status">바뀐 것을 불러오는 중입니다…</p>;
  }
  if (view.kind === "failed") {
    return (
      <p role="alert">
        {view.message}{" "}
        <button type="button" onClick={() => void load()}>
          다시 불러오기
        </button>
      </p>
    );
  }
  const list = view.list;
  return (
    <>
      {(list.offset > 0 || list.total > list.changes.length) && (
        <Pager total={list.total} offset={list.offset} limit={list.limit} shown={list.changes.length} onMove={setOffset} />
      )}
      <table aria-label={`${seq}번째 적재에서 바뀐 것`}>
        <thead>
          <tr>
            <th scope="col">종류</th>
            <th scope="col">항목</th>
            <th scope="col">바뀜</th>
            <th scope="col">값</th>
            <th scope="col">앞</th>
            <th scope="col">뒤</th>
          </tr>
        </thead>
        <tbody>
          {list.changes.map((change) => (
            <tr key={change.position} data-change-position={change.position}>
              <td>{KIND_LABEL[change.kind] ?? change.kind}</td>
              <td>
                <code>{change.name}</code>
              </td>
              <td data-testid="change-kind">
                <Badge value={change.change}>{CHANGE_LABEL[change.change] ?? change.change}</Badge>
              </td>
              <td data-testid="change-field">
                {change.field === null ? (
                  "항목 전체"
                ) : (
                  <>
                    {FIELD_LABEL[change.field] && <>{FIELD_LABEL[change.field]} </>}
                    <code>{change.field}</code>
                  </>
                )}
              </td>
              {/* 값은 서버가 준 글자 그대로다. 긴 값(제약의 글)은 줄을 지켜 보인다. */}
              <td data-testid="change-before" style={{ whiteSpace: "pre-wrap", wordBreak: "break-word" }}>
                {change.before ?? "(없음)"}
              </td>
              <td data-testid="change-after" style={{ whiteSpace: "pre-wrap", wordBreak: "break-word" }}>
                {change.after ?? "(없음)"}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </>
  );
}
