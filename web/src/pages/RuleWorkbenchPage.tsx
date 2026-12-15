import { announceFocus, announcePack } from "../Assistant";
import { DraftOntology } from "./DraftOntology";
import { OntologySuggestions } from "./OntologySuggestions";
import { type FormEvent, useCallback, useContext, useEffect, useRef, useState } from "react";
import {
  api,
  type PackDefinition,
  type PackRule,
  type PackRuleCondition,
  type PackSummary,
  type RuleDraftChecks,
  type RuleDraftState,
} from "../api/client";
import { CONNECTION_FAILED, messageOf } from "../api/problem";
import type { components } from "../api/schema";
import { DecisionTables } from "./DecisionTables";
import { useLastPack } from "../lastPack";
import { can } from "../roles";
import { SessionContext } from "../session";
import { formatInstant } from "../time";

// 규칙 워크벤치 (카드 B-38, D7 10절 "규칙 워크벤치", D2 AD-566). 서버의 getRuleDraft 부터 deployRuleDraft 까지를 부른다.
//
// 이 화면은 계산하지 않는다.
// - 작업 사본의 규칙, 지금 적재된 것과 견준 상태 (같음, 더함, 고침), 지운 규칙, 바꾼 것의 기록은 서버가 준 것이다.
// - 규칙이 맞는지 (유형과 속성이 있는가, 값의 형식이 맞는가)는 서버가 본다: 틀리면 서버가 준 문제를 그대로 보인다.
// - 누가 승인할 수 있는지, 배포할 수 있는지 (사전 점검)도 서버가 정한다. 화면은 단추를 상태에 맞춰 보일 뿐이다.
// - 고를 것 (유형, 속성, 관계 유형, 입력 자료)은 서버의 Pack 의 정의에서 온다.

type Problem = { file: string; item: string; message: string };
type Notice = { ok: boolean; message: string; problems?: Problem[] } | null;

const STATUS: Record<string, string> = { DRAFT: "초안", REVIEW: "검토를 기다림", APPROVED: "승인됨", SHADOW: "섀도", REJECTED: "반려됨" };
const STATE: Record<string, string> = { SAME: "배포본과 같음", ADDED: "더함", CHANGED: "고침" };
const KIND: Record<string, string> = {
  ADDED: "더함",
  CHANGED: "고침",
  REMOVED: "지움",
  ENABLED: "켬",
  DISABLED: "끔",
  TABLE_SAVED: "결정표를 넣음",
  ATTRIBUTE_SAVED: "속성을 넣음",
  LABEL_CHANGED: "이름표를 고침",
  ATTRIBUTE_REMOVED: "속성을 지움",
  TABLE_REMOVED: "결정표를 지움",
  ENTITY_TYPE_ADDED: "개체 유형을 더함",
  ENTITY_TYPE_REMOVED: "개체 유형을 지움",
  RELATION_TYPE_ADDED: "관계 유형을 더함",
  RELATION_TYPE_REMOVED: "관계 유형을 지움",
};
const SUBJECT: Record<string, string> = { CHANGE_TARGET: "변동 대상", IMPACT_TARGET: "영향 대상", LINKED_TARGET: "이어진 대상" };
const CHANGE_KINDS: [string, string][] = [
  ["ADDED", "추가"],
  ["CHANGED", "변경"],
  ["REMOVED", "삭제"],
];
const OPERATORS = [
  "EQUALS",
  "NOT_EQUALS",
  "GREATER_THAN",
  "GREATER_THAN_OR_EQUAL",
  "LESS_THAN",
  "LESS_THAN_OR_EQUAL",
  "IN",
  "HAS_VALUE",
  "HAS_NO_VALUE",
];

function emptyRule(definition: PackDefinition | null): PackRule {
  return {
    ruleNo: "",
    label: "",
    priority: 1,
    changeKinds: ["ADDED", "CHANGED", "REMOVED"],
    appliesTo: "IMPACT_TARGET",
    targetType: definition?.entityTypes[0]?.name ?? "",
    conditions: [],
    actionText: "",
    dueInDays: 14,
    dueFromSubject: null,
    dueFromProperty: null,
    enabled: true,
    assigneeRole: null,
    assigneeScopeProperty: null,
    repeatWithinDays: null,
    repeatAtLeast: null,
    inputSources: [],
    changedAttributes: [],
    changedRelationTypes: [],
  };
}

function emptyCondition(): PackRuleCondition {
  return {
    subject: "IMPACT_TARGET",
    typeIs: null,
    attributeName: null,
    operator: null,
    values: [],
    compareTo: "VALUE",
    compareSubject: null,
    compareAttributeName: null,
    linkedBy: null,
  };
}

// 쉼표로 가른 글을 목록으로. 빈 것은 뺀다.
function listOf(text: string): string[] {
  return text
    .split(",")
    .map((item) => item.trim())
    .filter((item) => item !== "");
}

// 작업 사본을 쓸 수 없다는 서버의 답: 만든 뒤에 Pack 이 다시 적재됐다, 저장된 글이 읽히지 않는다 (D2 AD-584).
const UNUSABLE = ["RULE_DRAFT_PACK_CHANGED", "RULE_DRAFT_UNREADABLE"];

export function RuleWorkbenchPage() {
  const session = useContext(SessionContext);
  const allowed = can(session, "PACK_MANAGE");
  const timeZone = session?.timeZone;
  const [packs, setPacks] = useState<PackSummary[] | null>(null);
  const [packId, setPackId] = useState("");
  const [state, setState] = useState<RuleDraftState | null>(null);
  const [definition, setDefinition] = useState<PackDefinition | null>(null);
  const [failed, setFailed] = useState<string | null>(null);
  // 작업 사본을 만든 뒤에 Pack 이 다시 적재됐을 때 서버가 준 까닭. 그때는 작업 사본을 읽지 못하고 버릴 수만 있다.
  const [stale, setStale] = useState<string | null>(null);
  const [notice, setNotice] = useState<Notice>(null);
  const [busy, setBusy] = useState(false);
  const [editing, setEditing] = useState<PackRule | null>(null);
  const [editingExisting, setEditingExisting] = useState(false);
  // AI 도우미에게 고른 Pack 과 고치려고 연 규칙을 알린다 (이 화면은 Pack 을 주소에 두지 않는다). "이 규칙"이 그것이다.
  // 새로 적고 있는 규칙은 알리지 않는다: 저장하기 전에는 서버에 없다.
  useEffect(() => {
    announcePack(packId);
  }, [packId]);
  const editingRuleNo = editing && editingExisting ? editing.ruleNo : null;
  useEffect(() => {
    announceFocus(editingRuleNo);
  }, [editingRuleNo]);
  const [checks, setChecks] = useState<RuleDraftChecks | null>(null);
  const [note, setNote] = useState("");
  const [comment, setComment] = useState("");
  const latest = useRef(0);

  useLastPack(packId, packs, setPackId);

  useEffect(() => {
    if (!allowed) {
      return;
    }
    let current = true;
    api
      .GET("/api/v1/packs")
      .then(({ data, error, response }) => {
        if (!current) {
          return;
        }
        if (data) {
          setPacks(data.packs);
        } else {
          setFailed(messageOf(error, response.status));
        }
      })
      .catch(() => current && setFailed(CONNECTION_FAILED));
    return () => {
      current = false;
    };
  }, [allowed]);

  const load = useCallback(async (id: string) => {
    const turn = ++latest.current;
    setState(null);
    setDefinition(null);
    setChecks(null);
    setEditing(null);
    setFailed(null);
    setStale(null);
    if (id === "") {
      return;
    }
    try {
      const [draft, pack] = await Promise.all([
        api.GET("/api/v1/rule-draft", { params: { query: { packId: id } } }),
        api.GET("/api/v1/pack-definition", { params: { query: { packId: id } } }),
      ]);
      if (turn !== latest.current) {
        return;
      }
      if (draft.data && pack.data) {
        setState(draft.data);
        setDefinition(pack.data);
      } else if (
        pack.data &&
        UNUSABLE.includes((draft.error as { code?: string } | undefined)?.code ?? "")
      ) {
        // 작업 사본을 만든 뒤에 Pack 이 다시 적재됐거나, 저장된 작업 사본이 읽히지 않는다: 서버가 준 까닭을 보이고 버릴 수
        // 있게 한다 (카드 B-48).
        setStale(messageOf(draft.error, draft.response.status));
      } else {
        setFailed(messageOf(draft.error ?? pack.error, (draft.data ? pack : draft).response.status));
      }
    } catch {
      if (turn === latest.current) {
        setFailed(CONNECTION_FAILED);
      }
    }
  }, []);

  useEffect(() => {
    void load(packId);
  }, [packId, load]);

  // 작업 사본을 바꾸는 호출 하나를 보내고 서버가 준 작업 사본으로 바꾼다.
  // 낡았거나 읽히지 않는 작업 사본을 버린다 (카드 B-48). 실패하면 알리고, 그 사이에 다른 Pack 을 골랐으면 다시 읽지 않는다.
  async function discardUnusable() {
    const turn = latest.current;
    const id = packId;
    setBusy(true);
    try {
      const { error, response } = await api.POST("/api/v1/rule-draft-discards", { body: { packId: id } as never });
      if (turn !== latest.current) {
        return;
      }
      if (error) {
        setFailed(messageOf(error, response.status));
        return;
      }
      await load(id);
    } catch {
      if (turn === latest.current) {
        setFailed(CONNECTION_FAILED);
      }
    } finally {
      setBusy(false);
    }
  }

  async function send(
    path:
      | "/api/v1/rule-drafts"
      | "/api/v1/rule-draft-rules"
      | "/api/v1/rule-draft-rule-removals"
      | "/api/v1/rule-draft-tables"
      | "/api/v1/rule-draft-shadows"
      | "/api/v1/rule-draft-shadow-stops"
      | "/api/v1/rule-draft-table-removals"
      | "/api/v1/rule-draft-submissions"
      | "/api/v1/rule-draft-decisions"
      | "/api/v1/rule-draft-discards"
      | "/api/v1/rule-draft-attributes"
      | "/api/v1/rule-draft-labels"
      | "/api/v1/rule-draft-attribute-removals"
      | "/api/v1/rule-draft-entity-types"
      | "/api/v1/rule-draft-entity-type-removals"
      | "/api/v1/rule-draft-relation-types"
      | "/api/v1/rule-draft-relation-type-removals",
    body: Record<string, unknown>,
    done: string,
  ): Promise<boolean> {
    setBusy(true);
    setNotice(null);
    try {
      // 본문의 모양은 주소마다 다르다: 서버가 확인한다.
      const { data, error, response } = await api.POST(path, { body: { packId, ...body } as never });
      if (data) {
        setState(data);
        setChecks(null);
        setNotice({ ok: true, message: done });
        return true;
      }
      if (UNUSABLE.includes((error as { code?: string } | undefined)?.code ?? "")) {
        // 그 사이에 작업 사본이 낡았거나 읽히지 않게 됐다: 다시 읽어 그 까닭과 버리기 단추를 보인다.
        await load(packId);
        return false;
      }
      const problems = (error as { problems?: Problem[] } | undefined)?.problems;
      setNotice({ ok: false, message: messageOf(error, response.status), problems });
      return false;
    } catch {
      setNotice({ ok: false, message: CONNECTION_FAILED });
      return false;
    } finally {
      setBusy(false);
    }
  }

  async function runChecks() {
    setBusy(true);
    setNotice(null);
    try {
      const { data, error, response } = await api.POST("/api/v1/rule-draft-checks", { body: { packId } });
      if (data) {
        setChecks(data);
      } else {
        setNotice({ ok: false, message: messageOf(error, response.status) });
      }
    } catch {
      setNotice({ ok: false, message: CONNECTION_FAILED });
    } finally {
      setBusy(false);
    }
  }

  async function deploy() {
    setBusy(true);
    setNotice(null);
    // 속성을 더한 배포는 앞의 적재로 되돌리지 못한다 (속성이 없어지는 되돌리기는 받지 않는다): 서버가 준 상태로 가른다.
    const addsAttribute = state?.draft?.ontology.attributes.some((attribute) => attribute.state === "ADDED") ?? false;
    // 유형이나 관계 유형을 더한 배포도 같다 (카드 N-07).
    const addsType =
      (state?.draft?.ontology.entityTypes.some((type) => type.state === "ADDED") ?? false) ||
      (state?.draft?.ontology.relationTypes.some((relation) => relation.state === "ADDED") ?? false);
    try {
      const { data, error, response } = await api.POST("/api/v1/rule-draft-deployments", { body: { packId } });
      if (data) {
        await load(packId);
        setNotice({
          ok: true,
          message: addsType
            ? "배포했습니다. Pack 의 새 버전으로 적재됐고, 다음 변동부터 새 규칙이 걸립니다. 유형이나 관계 유형을 더한 배포라 앞의 적재로 되돌릴 수 없습니다 (더한 것은 지우지 못합니다)."
            : addsAttribute
            ? "배포했습니다. Pack 의 새 버전으로 적재됐고, 다음 변동부터 새 규칙이 걸립니다. 속성을 더한 배포라 앞의 적재로 되돌릴 수 없습니다 (더한 속성은 지우지 못합니다)."
            : "배포했습니다. Pack 의 새 버전으로 적재됐고, 다음 변동부터 새 규칙이 걸립니다. 적재 이력에서 되돌릴 수 있습니다.",
        });
      } else {
        setNotice({ ok: false, message: messageOf(error, response.status) });
      }
    } catch {
      setNotice({ ok: false, message: CONNECTION_FAILED });
    } finally {
      setBusy(false);
    }
  }

  // 규칙을 DRL 의 모양의 글로 내려받는다 (카드 B-39). 서버가 준 파일을 그대로 저장한다. 제품은 DRL 을 실행하지 않는다.
  async function downloadDrl(source: "LOADED" | "DRAFT") {
    setNotice(null);
    try {
      const { data, error, response } = await api.GET("/api/v1/rule-drl-exports", {
        params: { query: { packId, source } },
        parseAs: "blob",
      });
      if (!data) {
        setNotice({ ok: false, message: messageOf(error, response.status) });
        return;
      }
      const found = /filename="([^"]+)"/.exec(response.headers.get("Content-Disposition") ?? "");
      const url = URL.createObjectURL(data);
      const link = document.createElement("a");
      link.href = url;
      link.download = found?.[1] ?? `${packId}.drl`;
      document.body.append(link);
      link.click();
      link.remove();
      window.setTimeout(() => URL.revokeObjectURL(url), 60_000);
    } catch {
      setNotice({ ok: false, message: CONNECTION_FAILED });
    }
  }

  async function saveRule(event: FormEvent) {
    event.preventDefault();
    if (!editing) {
      return;
    }
    if (await send("/api/v1/rule-draft-rules", { rule: editing }, `규칙 ${editing.ruleNo} 을(를) 작업 사본에 넣었습니다.`)) {
      setEditing(null);
    }
  }

  if (!allowed) {
    return (
      <section aria-label="규칙 워크벤치">
        <h2>규칙 워크벤치</h2>
        <p data-testid="workbench-forbidden">이 화면은 Pack 관리 권한이 있는 사람만 볼 수 있습니다.</p>
      </section>
    );
  }

  const draft = state?.draft ?? null;
  // 규칙의 폼과 결정표가 고를 속성은 작업 사본의 정의의 것이다 (D2 AD-582): 이 작업 사본에서 더한 속성을 같은 작업
  // 사본의 규칙이 쓸 수 있다. 그 밖의 것 (유형, 관계 유형, 매핑)은 적재된 정의 그대로다. 값은 서버가 준 것을 옮길 뿐이다.
  const drafted: PackDefinition | null =
    definition && draft
      ? {
          ...definition,
          attributes: draft.ontology.attributes.map((attribute) => ({
            name: attribute.name,
            label: attribute.label,
            entityType: attribute.entityType,
            valueFormat: attribute.valueFormat,
            mapGroupLevel: definition.attributes.find((one) => one.name === attribute.name)?.mapGroupLevel ?? null,
            sensitive: attribute.sensitive,
          })),
        }
      : definition;
  const editable = draft !== null && (draft.status === "DRAFT" || draft.status === "REJECTED");
  // 쓴 사람 (만든 사람, 고친 사람, 검토를 청한 사람)에게는 승인의 단추를 보이지 않는다. 최종 확인은 서버가 한다.
  const mine =
    draft !== null &&
    session !== null &&
    session !== undefined &&
    (session.loginId === draft.createdBy ||
      session.loginId === draft.submittedBy ||
      draft.changes.some((change) => change.changedBy === session.loginId));

  return (
    <section aria-label="규칙 워크벤치">
      <h2>규칙 워크벤치</h2>
      <p>
        <small>
          규칙을 화면에서 고쳐 배포합니다: 작업 사본을 만들어 고치고, 검토를 청하고, 쓴 사람이 아닌 Pack 관리자가 승인하면,
          사전 점검을 통과한 것을 배포합니다. 배포는 Pack 의 새 버전의 적재입니다 (적재 이력에 남고 되돌릴 수 있습니다). 온톨로지,
          매핑, 제약은 여기서 고치지 않습니다.
        </small>
      </p>
      <label>
        Pack{" "}
        <select value={packId} onChange={(e) => setPackId(e.target.value)}>
          <option value="">고르세요</option>
          {(packs ?? []).map((pack) => (
            <option key={pack.packId} value={pack.packId}>
              {pack.label} ({pack.packId})
            </option>
          ))}
        </select>
      </label>
      {failed && <p role="alert">{failed}</p>}
      {stale && (
        <p role="alert" data-testid="workbench-stale">
          {stale}{" "}
          <button
            type="button"
            disabled={busy}
            onClick={() => {
              if (window.confirm("작업 사본의 모든 변경을 버립니다. 적재된 규칙은 그대로입니다.")) {
                void discardUnusable();
              }
            }}
          >
            작업 사본 버리기
          </button>
        </p>
      )}
      {stale && <ShadowEvaluations packId={packId} timeZone={timeZone} hideWhenEmpty />}
      {notice && (
        <div role={notice.ok ? "status" : "alert"} data-testid="workbench-notice">
          <p>{notice.message}</p>
          {notice.problems && notice.problems.length > 0 && (
            <ul data-testid="workbench-problems">
              {notice.problems.map((problem, index) => (
                <li key={index}>
                  {problem.item && <strong>{problem.item}: </strong>}
                  {problem.message}
                </li>
              ))}
            </ul>
          )}
        </div>
      )}
      {state && (
        <div data-testid="workbench" data-pack-version={state.packVersion} data-status={draft?.status ?? "NONE"}>
          <p>
            지금 적재된 버전 <strong data-testid="workbench-version">{state.packVersion}</strong>.{" "}
            {draft ? (
              <>
                작업 사본: <strong data-testid="workbench-status">{STATUS[draft.status] ?? draft.status}</strong> (쓴 사람{" "}
                {draft.createdBy}, {formatInstant(draft.createdAt, timeZone)}
                {draft.decidedBy && `, 판정 ${draft.decidedBy}`}
                {draft.decisionComment && `: ${draft.decisionComment}`})
              </>
            ) : (
              <span data-testid="workbench-none">작업 사본이 없습니다.</span>
            )}
          </p>
          <p>
            {!draft && (
              <button type="button" disabled={busy} onClick={() => send("/api/v1/rule-drafts", {}, "작업 사본을 만들었습니다. 적재된 규칙은 그대로입니다.")}>
                작업 사본 만들기
              </button>
            )}
            {editable && (
              <>
                <button
                  type="button"
                  disabled={busy}
                  onClick={() => {
                    setEditing(emptyRule(definition));
                    setEditingExisting(false);
                  }}
                >
                  규칙 더하기
                </button>{" "}
                <label>
                  검토하는 사람에게 <input value={note} onChange={(e) => setNote(e.target.value)} maxLength={1000} />
                </label>{" "}
                <button type="button" disabled={busy} onClick={() => send("/api/v1/rule-draft-submissions", { note }, "검토를 청했습니다.")}>
                  검토 요청
                </button>{" "}
              </>
            )}
            {draft?.status === "REVIEW" && (
              <>
                <label>
                  판정의 글 <input value={comment} onChange={(e) => setComment(e.target.value)} maxLength={1000} />
                </label>{" "}
                {!mine && (
                  <button
                    type="button"
                    disabled={busy}
                    onClick={() => send("/api/v1/rule-draft-decisions", { decision: "APPROVE", comment, contentHash: draft.contentHash }, "승인했습니다. 사전 점검을 통과하면 배포할 수 있습니다.")}
                  >
                    승인
                  </button>
                )}{" "}
                <button
                  type="button"
                  disabled={busy}
                  onClick={() => send("/api/v1/rule-draft-decisions", { decision: "REJECT", comment, contentHash: draft.contentHash }, "반려했습니다. 쓴 사람이 다시 고칩니다.")}
                >
                  반려
                </button>{" "}
                {mine && <small data-testid="workbench-own">쓴 사람은 스스로 승인하지 못합니다. 다른 Pack 관리자가 승인합니다.</small>}
              </>
            )}
            <button type="button" onClick={() => downloadDrl("LOADED")}>
              적재된 규칙을 DRL 로 받기
            </button>{" "}
            {draft && (
              <>
                <button type="button" onClick={() => downloadDrl("DRAFT")}>
                  작업 사본을 DRL 로 받기
                </button>{" "}
                <button type="button" disabled={busy} onClick={runChecks}>
                  사전 점검
                </button>{" "}
                {draft.status === "APPROVED" && (
                  <>
                    <button type="button" disabled={busy} onClick={deploy}>
                      배포
                    </button>{" "}
                    <button
                      type="button"
                      disabled={busy}
                      onClick={() => send("/api/v1/rule-draft-shadows", {}, "섀도로 걸었습니다. 적재된 규칙이 그대로 조치를 만들고, 이 작업 사본의 규칙은 새 변동마다 평가만 해 차이를 적습니다.")}
                    >
                      섀도로 걸기
                    </button>
                  </>
                )}
                {draft.status === "SHADOW" && (
                  <>
                    <button type="button" disabled={busy} onClick={deploy}>
                      정식 전환 (배포)
                    </button>{" "}
                    <button type="button" disabled={busy} onClick={() => send("/api/v1/rule-draft-shadow-stops", {}, "섀도를 거뒀습니다. 섀도의 기록은 지웠습니다.")}>
                      섀도 거두기
                    </button>
                  </>
                )}{" "}
                <button
                  type="button"
                  disabled={busy}
                  onClick={() => window.confirm("작업 사본의 모든 변경을 버립니다. 적재된 규칙은 그대로입니다.") && send("/api/v1/rule-draft-discards", {}, "작업 사본을 버렸습니다.")}
                >
                  작업 사본 버리기
                </button>
              </>
            )}
          </p>
          {checks && (
            <section aria-label="사전 점검" data-testid="workbench-checks" data-deployable={checks.deployable}>
              <h3>사전 점검</h3>
              <p>
                {checks.deployable ? "막는 점검이 모두 통과했습니다." : "통과하지 못한 점검이 있어 배포할 수 없습니다."}
                {checks.nextVersion && ` 배포하면 버전 ${checks.nextVersion} 이(가) 됩니다.`}
              </p>
              <ul>
                {checks.checks.map((check) => (
                  <li key={check.key} data-check={check.key} data-ok={check.ok}>
                    <strong>{check.ok ? "통과" : check.blocking ? "막음" : "알림"}</strong> {check.title}: {check.detail}
                  </li>
                ))}
              </ul>
              {checks.actionDifferences.length > 0 && (
                <table aria-label="조치가 달라지는 변동">
                  <thead>
                    <tr>
                      <th>변동 이벤트</th>
                      <th>생기는 조치</th>
                      <th>없어지는 조치</th>
                    </tr>
                  </thead>
                  <tbody>
                    {checks.actionDifferences.map((difference) => (
                      <tr key={difference.changeEventId}>
                        <td>{difference.changeEventId}</td>
                        <td>{difference.added}</td>
                        <td>{difference.removed}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              )}
            </section>
          )}
          {draft && (
            <>
              <table aria-label="작업 사본의 규칙">
                <thead>
                  <tr>
                    <th>번호</th>
                    <th>규칙</th>
                    <th>대상</th>
                    <th>우선순위</th>
                    <th>기한 (일)</th>
                    <th>켜짐</th>
                    <th>상태</th>
                    <th></th>
                  </tr>
                </thead>
                <tbody>
                  {draft.rules.map(({ rule, state: ruleState }) => (
                    <tr key={rule.ruleNo} data-rule-no={rule.ruleNo} data-state={ruleState}>
                      <td>{rule.ruleNo}</td>
                      <td>
                        {rule.label}
                        <br />
                        <small>{rule.actionText}</small>
                      </td>
                      <td>
                        {SUBJECT[rule.appliesTo] ?? rule.appliesTo}: {rule.targetType}
                      </td>
                      <td>{rule.priority}</td>
                      <td>{rule.dueInDays}</td>
                      <td data-testid="rule-enabled">{rule.enabled ? "켜짐" : "꺼짐"}</td>
                      <td>{STATE[ruleState] ?? ruleState}</td>
                      <td>
                        {editable && (
                          <>
                            <button
                              type="button"
                              disabled={busy}
                              onClick={() => {
                                setEditing(rule);
                                setEditingExisting(true);
                              }}
                            >
                              고치기
                            </button>{" "}
                            <button
                              type="button"
                              disabled={busy}
                              onClick={() =>
                                send(
                                  "/api/v1/rule-draft-rules",
                                  { rule: { ...rule, enabled: !rule.enabled } },
                                  `규칙 ${rule.ruleNo} 을(를) ${rule.enabled ? "껐습니다" : "켰습니다"}.`,
                                )
                              }
                            >
                              {rule.enabled ? "끄기" : "켜기"}
                            </button>{" "}
                            <button
                              type="button"
                              disabled={busy}
                              onClick={() => send("/api/v1/rule-draft-rule-removals", { ruleNo: rule.ruleNo }, `규칙 ${rule.ruleNo} 을(를) 작업 사본에서 지웠습니다.`)}
                            >
                              지우기
                            </button>
                          </>
                        )}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
              {draft.removedRules.length > 0 && (
                <p data-testid="workbench-removed">
                  작업 사본에서 지운 규칙 {draft.removedRules.length}건:{" "}
                  {draft.removedRules.map((rule) => `${rule.ruleNo} ${rule.label}`).join(", ")}
                </p>
              )}
              {editing && definition && (
                <RuleForm
                  rule={editing}
                  existing={editingExisting}
                  definition={drafted ?? definition}
                  busy={busy}
                  onChange={setEditing}
                  onSubmit={saveRule}
                  onCancel={() => setEditing(null)}
                />
              )}
              {draft.status === "SHADOW" && <ShadowEvaluations packId={packId} timeZone={timeZone} />}
              {definition && (
                <DecisionTables
                  tables={draft.decisionTables}
                  definition={drafted ?? definition}
                  editable={editable}
                  busy={busy}
                  onSave={(table) => send("/api/v1/rule-draft-tables", { table }, `결정표 ${table.tableNo} 을(를) 행의 규칙과 함께 작업 사본에 넣었습니다.`)}
                  onRemove={(tableNo) => void send("/api/v1/rule-draft-table-removals", { tableNo }, `결정표 ${tableNo} 을(를) 행의 규칙과 함께 작업 사본에서 지웠습니다.`)}
                />
              )}
              <DraftOntology
                ontology={draft.ontology}
                editable={editable}
                busy={busy}
                onSaveAttribute={(attribute) =>
                  send("/api/v1/rule-draft-attributes", attribute, `속성 ${attribute.name} 을(를) 작업 사본의 정의에 넣었습니다.`)
                }
                onRemoveAttribute={(name) =>
                  send("/api/v1/rule-draft-attribute-removals", { name }, `속성 ${name} 을(를) 작업 사본의 정의에서 지웠습니다.`)
                }
                onSaveLabel={(kind, name, label) =>
                  send("/api/v1/rule-draft-labels", { kind, name, label }, `${name} 의 이름표를 작업 사본에서 고쳤습니다.`)
                }
                onAddEntityType={(type) =>
                  send("/api/v1/rule-draft-entity-types", type, `개체 유형 ${type.name} 을(를) 작업 사본의 정의에 더했습니다.`)
                }
                onRemoveEntityType={(name) =>
                  send("/api/v1/rule-draft-entity-type-removals", { name }, `개체 유형 ${name} 을(를) 작업 사본의 정의에서 지웠습니다.`)
                }
                onAddRelationType={(relation) =>
                  send("/api/v1/rule-draft-relation-types", relation, `관계 유형 ${relation.name} 을(를) 작업 사본의 정의에 더했습니다.`)
                }
                onRemoveRelationType={(name) =>
                  send("/api/v1/rule-draft-relation-type-removals", { name }, `관계 유형 ${name} 을(를) 작업 사본의 정의에서 지웠습니다.`)
                }
              />
              {/* 온톨로지의 초안 (기능 7-6): 모델 자리를 켠 설치에서, 고칠 수 있는 작업 사본에만 보인다. */}
              {editable && session?.documentModelEnabled && (
                <OntologySuggestions
                  packId={packId}
                  busy={busy}
                  onAddEntityType={(type) =>
                    send("/api/v1/rule-draft-entity-types", type, `개체 유형 ${type.name} 을(를) 작업 사본의 정의에 더했습니다.`)
                  }
                  onAddRelationType={(relation) =>
                    send("/api/v1/rule-draft-relation-types", relation, `관계 유형 ${relation.name} 을(를) 작업 사본의 정의에 더했습니다.`)
                  }
                  onAddAttribute={(attribute) =>
                    send("/api/v1/rule-draft-attributes", attribute, `속성 ${attribute.name} 을(를) 작업 사본의 정의에 넣었습니다.`)
                  }
                />
              )}
              <h3>바꾼 것의 기록</h3>
              {draft.changes.length === 0 ? (
                <p data-testid="workbench-no-changes">아직 바꾼 것이 없습니다.</p>
              ) : (
                <ol aria-label="바꾼 것의 기록">
                  {draft.changes.map((change) => (
                    <li key={change.position} data-change-kind={change.kind}>
                      {formatInstant(change.changedAt, timeZone)} {change.changedBy}: {change.kind.startsWith("TABLE_")
                        ? "결정표"
                        : change.kind.startsWith("ATTRIBUTE_")
                          ? "속성"
                          : change.kind === "LABEL_CHANGED" || change.kind.startsWith("ENTITY_TYPE_") || change.kind.startsWith("RELATION_TYPE_")
                            ? "유형·관계 유형"
                            : "규칙"}{" "}
                      {change.ruleNo} ({change.label}){" "}
                      {KIND[change.kind] ?? change.kind}
                    </li>
                  ))}
                </ol>
              )}
            </>
          )}
        </div>
      )}
    </section>
  );
}

type ShadowList = components["schemas"]["ShadowEvaluationList"];

// 섀도 평가 (카드 B-41, D2 AD-569): 섀도인 동안 처리한 변동마다, 적재된 규칙이 실제로 만든 조치와 작업 사본의 규칙이
// 만들었을 조치의 수와 다른 것을 서버가 준 그대로 보인다. 화면은 견주지 않는다.
function ShadowEvaluations({
  packId,
  timeZone,
  hideWhenEmpty = false,
}: {
  packId: string;
  timeZone: string | undefined;
  // 낡은 작업 사본의 자리에서 쓴다: 섀도였는지 모르므로 기록이 있을 때만 보인다.
  hideWhenEmpty?: boolean;
}) {
  const [list, setList] = useState<ShadowList | null>(null);
  const [failed, setFailed] = useState<string | null>(null);
  const [turn, setTurn] = useState(0);

  useEffect(() => {
    let current = true;
    setFailed(null);
    api
      .GET("/api/v1/rule-draft-shadow-evaluations", { params: { query: { packId } } })
      .then(({ data, error, response }) => {
        if (!current) {
          return;
        }
        if (data) {
          setList(data);
        } else {
          setFailed(messageOf(error, response.status));
        }
      })
      .catch(() => current && setFailed(CONNECTION_FAILED));
    return () => {
      current = false;
    };
  }, [packId, turn]);

  if (hideWhenEmpty && !failed && (list?.total ?? 0) === 0) {
    return null;
  }
  return (
    <section aria-label="섀도 평가" data-testid="shadow-evaluations" data-total={list?.total ?? ""}>
      <h3>섀도 평가</h3>
      <p>
        <small>
          섀도인 동안 적재된 규칙이 그대로 조치를 만듭니다. 아래는 그 변동을 이 작업 사본의 규칙으로 돌려 본 것입니다: 조치도 알림도
          만들지 않습니다. "생김"은 이 규칙으로만 생기는 조치, "없어짐"은 이 규칙으로는 생기지 않는 조치입니다.
        </small>{" "}
        <button type="button" onClick={() => setTurn((count) => count + 1)}>
          다시 읽기
        </button>
      </p>
      {failed && <p role="alert">{failed}</p>}
      {list && list.total === 0 && <p data-testid="shadow-empty">섀도를 건 뒤에 처리한 변동이 아직 없습니다.</p>}
      {list && list.total > 0 && (
        <>
          <p>
            평가한 변동 {list.total}건{list.total > list.evaluations.length && ` (가장 최근의 ${list.evaluations.length}건을 보입니다)`}.
          </p>
          <table aria-label="섀도 평가">
            <thead>
              <tr>
                <th>평가한 때</th>
                <th>변동 이벤트</th>
                <th>실제의 조치</th>
                <th>섀도의 조치</th>
                <th>다른 것</th>
              </tr>
            </thead>
            <tbody>
              {list.evaluations.map((one) => (
                <tr key={one.changeEventId} data-change-event-id={one.changeEventId} data-outcome={one.outcome}>
                  <td>{formatInstant(one.evaluatedAt, timeZone)}</td>
                  <td>{one.changeEventId}</td>
                  <td>{one.actualCount}</td>
                  <td>{one.outcome === "FAILED" ? `평가하지 못함 (${one.failureCode})` : one.shadowCount}</td>
                  <td>
                    {one.differences.length === 0
                      ? one.outcome === "FAILED"
                        ? "—"
                        : "같음"
                      : one.differences.map((difference, index) => (
                          <div key={index} data-difference={difference.kind}>
                            {difference.kind === "ADDED" ? "생김" : "없어짐"}: 규칙 {difference.ruleNo} ({difference.ruleLabel}) →{" "}
                            {difference.targetEntityId}, {difference.actionText}
                            {difference.dueDate && `, 기한 ${difference.dueDate}`}
                          </div>
                        ))}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </>
      )}
    </section>
  );
}

// 규칙 하나를 고치는 폼. 고를 것은 서버의 Pack 의 정의에서 온다. 맞는지는 서버가 본다.
function RuleForm({
  rule,
  existing,
  definition,
  busy,
  onChange,
  onSubmit,
  onCancel,
}: {
  rule: PackRule;
  existing: boolean;
  definition: PackDefinition;
  busy: boolean;
  onChange: (rule: PackRule) => void;
  onSubmit: (event: FormEvent) => void;
  onCancel: () => void;
}) {
  const set = (patch: Partial<PackRule>) => onChange({ ...rule, ...patch });
  const setCondition = (index: number, patch: Partial<PackRuleCondition>) =>
    set({ conditions: rule.conditions.map((condition, at) => (at === index ? { ...condition, ...patch } : condition)) });
  // 한국어 DSL (카드 B-39): 폼의 규칙을 서버가 글로 옮기고, 고친 글을 서버가 다시 규칙으로 읽는다. 화면은 글을 풀지 않는다.
  const [dsl, setDsl] = useState<string | null>(null);
  const [dslProblem, setDslProblem] = useState<{ message: string; lines: { line: number; message: string }[] } | null>(null);

  async function openDsl() {
    setDslProblem(null);
    try {
      const { data, error, response } = await api.POST("/api/v1/rule-dsl-texts", { body: { rule } });
      if (data) {
        setDsl(data.text);
      } else {
        setDslProblem({ message: messageOf(error, response.status), lines: [] });
      }
    } catch {
      setDslProblem({ message: CONNECTION_FAILED, lines: [] });
    }
  }

  async function applyDsl() {
    if (dsl === null) {
      return;
    }
    setDslProblem(null);
    try {
      const { data, error, response } = await api.POST("/api/v1/rule-dsl-rules", { body: { text: dsl } });
      if (data) {
        // 있는 규칙을 고치는 중이면 번호는 그대로 둔다: 번호를 바꾸는 것은 다른 규칙을 더하는 것이다.
        onChange(existing ? { ...data.rule, ruleNo: rule.ruleNo } : data.rule);
        setDsl(null);
      } else {
        const lines = (error as { lines?: { line: number; message: string }[] } | undefined)?.lines ?? [];
        setDslProblem({ message: lines.length > 0 ? "규칙의 글을 읽지 못했습니다." : messageOf(error, response.status), lines });
      }
    } catch {
      setDslProblem({ message: CONNECTION_FAILED, lines: [] });
    }
  }

  const names = (items: { name: string; label: string }[]) =>
    items.map((item) => (
      <option key={item.name} value={item.name}>
        {item.label} ({item.name})
      </option>
    ));

  return (
    <form aria-label="규칙 고치기" onSubmit={onSubmit} data-testid="rule-form">
      <h3>{existing ? `규칙 ${rule.ruleNo} 고치기` : "규칙 더하기"}</h3>
      <p>
        {dsl === null ? (
          <button type="button" onClick={openDsl}>
            한국어 DSL 로 쓰기
          </button>
        ) : (
          <>
            <button type="button" onClick={applyDsl}>
              글을 읽어 폼에 반영
            </button>{" "}
            <button
              type="button"
              onClick={() => {
                setDsl(null);
                setDslProblem(null);
              }}
            >
              글을 버리고 폼으로
            </button>
          </>
        )}
      </p>
      {dslProblem && (
        <div role="alert" data-testid="dsl-problem">
          <p>{dslProblem.message}</p>
          {dslProblem.lines.length > 0 && (
            <ul>
              {dslProblem.lines.map((line, index) => (
                <li key={index} data-line={line.line}>
                  {line.line > 0 && `${line.line}번째 줄: `}
                  {line.message}
                </li>
              ))}
            </ul>
          )}
        </div>
      )}
      {dsl !== null && (
        <p>
          <label>
            규칙의 글 (한 줄이 한 절)
            <br />
            <textarea
              value={dsl}
              rows={Math.max(8, dsl.split("\n").length + 1)}
              cols={90}
              spellCheck={false}
              style={{ fontFamily: "monospace" }}
              onChange={(e) => setDsl(e.target.value)}
            />
          </label>
          <br />
          <small>
            절: 규칙, 우선순위, 꺼짐, 변동 (추가, 변경, 삭제), 입력자료, 바뀐속성, 바뀐관계, 대상, 만약, 조치, 기한, 담당. 글자는
            큰따옴표로 감쌉니다. 글을 읽어 폼에 반영한 뒤에 저장합니다.
          </small>
        </p>
      )}
      <p>
        <label>
          규칙 번호 <input value={rule.ruleNo} disabled={existing} required onChange={(e) => set({ ruleNo: e.target.value })} />
        </label>{" "}
        <label>
          이름 <input value={rule.label} required size={40} onChange={(e) => set({ label: e.target.value })} />
        </label>{" "}
        <label>
          우선순위 <input type="number" min={1} value={rule.priority} onChange={(e) => set({ priority: Number(e.target.value) })} />
        </label>{" "}
        <label>
          <input type="checkbox" checked={rule.enabled} onChange={(e) => set({ enabled: e.target.checked })} /> 켜짐
        </label>
      </p>
      <p role="group" aria-label="걸리는 변동의 종류">
        걸리는 변동:{" "}
        {CHANGE_KINDS.map(([kind, label]) => (
          <label key={kind}>
            <input
              type="checkbox"
              checked={rule.changeKinds.includes(kind as PackRule["changeKinds"][number])}
              onChange={(e) =>
                set({
                  changeKinds: CHANGE_KINDS.map(([name]) => name).filter((name) =>
                    name === kind ? e.target.checked : rule.changeKinds.includes(name as PackRule["changeKinds"][number]),
                  ) as PackRule["changeKinds"],
                })
              }
            />{" "}
            {label}{" "}
          </label>
        ))}
        <label>
          입력 자료 (쉼표로, 비우면 모두){" "}
          <input value={rule.inputSources.join(", ")} onChange={(e) => set({ inputSources: listOf(e.target.value) })} />
        </label>
      </p>
      <p>
        <label>
          바뀐 속성 (쉼표로){" "}
          <input value={rule.changedAttributes.join(", ")} onChange={(e) => set({ changedAttributes: listOf(e.target.value) })} />
        </label>{" "}
        <label>
          바뀐 관계 유형 (쉼표로){" "}
          <input value={rule.changedRelationTypes.join(", ")} onChange={(e) => set({ changedRelationTypes: listOf(e.target.value) })} />
        </label>
      </p>
      <p>
        <label>
          조치의 대상{" "}
          <select value={rule.appliesTo} onChange={(e) => set({ appliesTo: e.target.value as PackRule["appliesTo"] })}>
            <option value="IMPACT_TARGET">영향 대상</option>
            <option value="CHANGE_TARGET">변동 대상</option>
          </select>
        </label>{" "}
        <label>
          대상의 유형{" "}
          <select value={rule.targetType} onChange={(e) => set({ targetType: e.target.value })}>
            {!definition.entityTypes.some((type) => type.name === rule.targetType) && <option value={rule.targetType}>{rule.targetType}</option>}
            {names(definition.entityTypes)}
          </select>
        </label>
      </p>
      <p role="group" aria-label="되풀이된 변동">
        <label>
          <input
            type="checkbox"
            checked={rule.repeatWithinDays !== null}
            onChange={(e) => set(e.target.checked ? { repeatWithinDays: 30, repeatAtLeast: 2 } : { repeatWithinDays: null, repeatAtLeast: null })}
          />{" "}
          되풀이된 변동에만 건다
        </label>{" "}
        {rule.repeatWithinDays !== null && (
          <>
            <label>
              창 (일){" "}
              <input type="number" min={0} max={3650} value={rule.repeatWithinDays} onChange={(e) => set({ repeatWithinDays: Number(e.target.value) })} />
            </label>{" "}
            <label>
              변동의 수 (이상){" "}
              <input type="number" min={2} max={1000} value={rule.repeatAtLeast ?? 2} onChange={(e) => set({ repeatAtLeast: Number(e.target.value) })} />
            </label>{" "}
            <small>그 변동 대상에, 판의 적용일에서 창의 길이만큼 전의 날부터 적용일까지 일어난 변동을 셉니다 (이번 변동을 넣어).</small>
          </>
        )}
      </p>
      <fieldset>
        <legend>조건 (모두 만족해야 한다)</legend>
        {rule.conditions.map((condition, index) => (
          <p key={index} data-condition={index}>
            <select aria-label={`조건 ${index + 1} 의 대상`} value={condition.subject} onChange={(e) => setCondition(index, { subject: e.target.value as PackRuleCondition["subject"] })}>
              {Object.entries(SUBJECT).map(([name, label]) => (
                <option key={name} value={name}>
                  {label}
                </option>
              ))}
            </select>{" "}
            {condition.subject === "LINKED_TARGET" && (
              <select aria-label={`조건 ${index + 1} 의 이어진 관계 유형`} value={condition.linkedBy ?? ""} onChange={(e) => setCondition(index, { linkedBy: e.target.value || null })}>
                <option value="">관계 유형</option>
                {names(definition.relationTypes)}
              </select>
            )}{" "}
            <select aria-label={`조건 ${index + 1} 의 유형`} value={condition.typeIs ?? ""} onChange={(e) => setCondition(index, { typeIs: e.target.value || null })}>
              <option value="">(유형을 보지 않음)</option>
              {names(definition.entityTypes)}
            </select>{" "}
            <select
              aria-label={`조건 ${index + 1} 의 속성`}
              value={condition.attributeName ?? ""}
              onChange={(e) => setCondition(index, { attributeName: e.target.value || null, operator: e.target.value ? (condition.operator ?? "EQUALS") : null })}
            >
              <option value="">(속성을 보지 않음)</option>
              {names(definition.attributes)}
            </select>{" "}
            {condition.attributeName && (
              <>
                <select aria-label={`조건 ${index + 1} 의 비교`} value={condition.operator ?? "EQUALS"} onChange={(e) => setCondition(index, { operator: e.target.value })}>
                  {OPERATORS.map((operator) => (
                    <option key={operator} value={operator}>
                      {operator}
                    </option>
                  ))}
                </select>{" "}
                <select aria-label={`조건 ${index + 1} 의 견줄 것`} value={condition.compareTo} onChange={(e) => setCondition(index, { compareTo: e.target.value })}>
                  <option value="VALUE">값</option>
                  <option value="EFFECTIVE_DATE">판의 적용일</option>
                  <option value="ATTRIBUTE">다른 속성</option>
                </select>{" "}
                {condition.compareTo === "VALUE" && (
                  <input aria-label={`조건 ${index + 1} 의 값`} placeholder="값 (여럿이면 쉼표로)" value={condition.values.join(", ")} onChange={(e) => setCondition(index, { values: listOf(e.target.value) })} />
                )}
                {condition.compareTo === "ATTRIBUTE" && (
                  <>
                    <select aria-label={`조건 ${index + 1} 의 견줄 대상`} value={condition.compareSubject ?? ""} onChange={(e) => setCondition(index, { compareSubject: e.target.value || null })}>
                      <option value="">대상</option>
                      <option value="CHANGE_TARGET">변동 대상</option>
                      <option value="IMPACT_TARGET">영향 대상</option>
                    </select>{" "}
                    <select aria-label={`조건 ${index + 1} 의 견줄 속성`} value={condition.compareAttributeName ?? ""} onChange={(e) => setCondition(index, { compareAttributeName: e.target.value || null })}>
                      <option value="">속성</option>
                      {names(definition.attributes)}
                    </select>
                  </>
                )}
              </>
            )}{" "}
            <button type="button" onClick={() => set({ conditions: rule.conditions.filter((_, at) => at !== index) })}>
              조건 빼기
            </button>
          </p>
        ))}
        <button type="button" onClick={() => set({ conditions: [...rule.conditions, emptyCondition()] })}>
          조건 더하기
        </button>
      </fieldset>
      <p>
        <label>
          해야 할 일 <input value={rule.actionText} required size={60} onChange={(e) => set({ actionText: e.target.value })} />
        </label>
      </p>
      <p>
        <label>
          기한 (일) <input type="number" value={rule.dueInDays} onChange={(e) => set({ dueInDays: Number(e.target.value) })} />
        </label>{" "}
        <label>
          기한을 세는 곳{" "}
          <select
            value={rule.dueFromSubject ?? ""}
            onChange={(e) => set({ dueFromSubject: (e.target.value || null) as PackRule["dueFromSubject"], dueFromProperty: e.target.value ? rule.dueFromProperty : null })}
          >
            <option value="">판의 적용일</option>
            <option value="CHANGE_TARGET">변동 대상의 날짜 속성</option>
            <option value="IMPACT_TARGET">영향 대상의 날짜 속성</option>
          </select>
        </label>{" "}
        {rule.dueFromSubject && (
          <select aria-label="기한을 세는 날짜 속성" value={rule.dueFromProperty ?? ""} onChange={(e) => set({ dueFromProperty: e.target.value || null })}>
            <option value="">속성</option>
            {names(definition.attributes.filter((attribute) => attribute.valueFormat === "DATE"))}
          </select>
        )}
      </p>
      <p>
        <label>
          담당자를 정하는 역할 <input value={rule.assigneeRole ?? ""} onChange={(e) => set({ assigneeRole: e.target.value || null })} />
        </label>{" "}
        <label>
          배정의 범위를 견줄 속성{" "}
          <select value={rule.assigneeScopeProperty ?? ""} onChange={(e) => set({ assigneeScopeProperty: e.target.value || null })}>
            <option value="">(없음)</option>
            {names(definition.attributes)}
          </select>
        </label>
      </p>
      <button type="submit" disabled={busy || dsl !== null}>
        작업 사본에 저장
      </button>{" "}
      <button type="button" onClick={onCancel}>
        취소
      </button>
    </form>
  );
}
