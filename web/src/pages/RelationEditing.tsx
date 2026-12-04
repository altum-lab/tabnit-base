import { type FormEvent, useCallback, useContext, useEffect, useRef, useState } from "react";
import { api, type BlockedRelationList, type PackDefinition, type RelationsAsOf } from "../api/client";
import { CONNECTION_FAILED, messageOf } from "../api/problem";
import { can } from "../roles";
import { SessionContext } from "../session";
import { EntityName } from "./EntityName";

// 관계의 등록과 끝내기 (D-36. D7 4절 "관계 등록", "관계 끝내기", D2 AD-535, AD-537, AD-538).
// 서버의 registerRelation, endRelation, listRelationEnds, releaseRelation (docs/api/openapi.yaml) 을 부른다.
//
// 이 화면은 계산하지 않는다. 무엇을 끝낼 수 있는지, 무엇이 겹치는지, 무엇이 막혀 있는지는 서버가 정한다:
// 화면은 받아 적은 것을 보내고, 서버가 답한 것 (끝낸 관계, 막힌 대상, 받지 않은 까닭)을 그대로 보인다.
// 적용일은 위의 조회 시점이다 (서버가 답한 날짜): 그 날로 등록하고 그 날로 끝낸다.
// 등록과 끝내기와 맡기기는 판을 올리는 권한이 있는 사람에게만 보인다. 막힌 대상은 누구에게나 보인다.

type Blocked =
  | { kind: "loading" }
  | { kind: "loaded"; list: BlockedRelationList }
  | { kind: "failed"; message: string };

type Outcome = { kind: "idle" } | { kind: "running" } | { kind: "failed"; message: string };

type Relation = RelationsAsOf["relations"][number];

export function RelationEditing({
  relations,
  notice,
  onChanged,
}: {
  relations: RelationsAsOf;
  // 방금 한 일의 결과. 화면이 조회를 다시 받는 동안 이 부분이 다시 그려지므로 부르는 쪽이 들고 있다가 준다.
  notice: string | null;
  // 등록했거나 끝냈거나 맡겼다. 부르는 쪽이 그 문구를 들고 지금의 조회를 다시 받는다.
  onChanged: (message: string) => void;
}) {
  const session = useContext(SessionContext);
  const mayEdit = can(session, "EDITION_WRITE");
  const entityId = relations.entityId;
  const asOf = relations.asOf;
  const [blocked, setBlocked] = useState<Blocked>({ kind: "loading" });
  const [definition, setDefinition] = useState<PackDefinition | null>(null);
  const [outcome, setOutcome] = useState<Outcome>({ kind: "idle" });
  const [relationType, setRelationType] = useState("");
  const [direction, setDirection] = useState<"OUT" | "IN">("OUT");
  const [otherType, setOtherType] = useState("");
  const [otherKey, setOtherKey] = useState("");
  const [replace, setReplace] = useState(false);
  const latest = useRef(0);

  const load = useCallback(async () => {
    // 가장 나중에 보낸 요청의 답만 쓴다.
    const turn = ++latest.current;
    try {
      const { data, error, response } = await api.GET("/api/v1/relation-ends", { params: { query: { entityId, asOf } } });
      if (turn !== latest.current) {
        return;
      }
      setBlocked(data ? { kind: "loaded", list: data } : { kind: "failed", message: messageOf(error, response.status) });
    } catch {
      if (turn === latest.current) {
        setBlocked({ kind: "failed", message: CONNECTION_FAILED });
      }
    }
  }, [entityId, asOf]);

  useEffect(() => {
    void load();
  }, [load]);

  useEffect(() => {
    // 다른 개체의 결과가 이 개체의 것처럼 보이지 않게 지운다.
    setOutcome({ kind: "idle" });
  }, [entityId]);

  const packId = blocked.kind === "loaded" ? blocked.list.packId : null;
  useEffect(() => {
    // 관계 유형과 개체 유형의 목록은 그 Pack 의 정의에서 온다. 등록하는 사람에게만 필요하다.
    if (packId === null || !mayEdit) {
      return;
    }
    let cancelled = false;
    void (async () => {
      try {
        const { data } = await api.GET("/api/v1/pack-definition", { params: { query: { packId } } });
        if (!cancelled) {
          setDefinition(data ?? null);
        }
      } catch {
        if (!cancelled) {
          setDefinition(null);
        }
      }
    })();
    return () => {
      cancelled = true;
    };
  }, [packId, mayEdit]);

  function finish(message: string) {
    setOutcome({ kind: "idle" });
    void load();
    onChanged(message);
  }

  async function end(relation: Relation) {
    if (packId === null) {
      return;
    }
    setOutcome({ kind: "running" });
    try {
      const { data, error, response } = await api.POST("/api/v1/relation-ends", {
        body: {
          packId,
          relationType: relation.relationType,
          from: { entityType: relation.source.entityType, key: relation.source.entityKey },
          to: { entityType: relation.target.entityType, key: relation.target.entityKey },
          effectiveDate: asOf,
        },
      });
      if (data) {
        finish(
          `관계를 ${data.asOf} 로 끝냈습니다 (끝낸 관계 ${data.endedRelations.length}개). 이 관계는 이제 파일의 판이 다시 넣지 못합니다: 파일이 적은 대로 다시 넣으려면 아래에서 파일에 맡기세요.`,
        );
      } else {
        setOutcome({ kind: "failed", message: messageOf(error, response.status) });
      }
    } catch {
      setOutcome({ kind: "failed", message: CONNECTION_FAILED });
    }
  }

  async function release(one: BlockedRelationList["blocked"][number]) {
    if (packId === null) {
      return;
    }
    setOutcome({ kind: "running" });
    try {
      const { data, error, response } = await api.POST("/api/v1/relation-releases", {
        body: {
          packId,
          relationType: one.relationType,
          from: { entityType: one.from.entityType, key: one.from.entityKey },
          to: { entityType: one.to.entityType, key: one.to.entityKey },
        },
      });
      if (data) {
        finish("파일에 맡겼습니다. 다음 파일의 판부터 파일이 그 관계를 적은 대로 넣습니다.");
      } else {
        setOutcome({ kind: "failed", message: messageOf(error, response.status) });
      }
    } catch {
      setOutcome({ kind: "failed", message: CONNECTION_FAILED });
    }
  }

  async function register(event: FormEvent) {
    event.preventDefault();
    if (blocked.kind !== "loaded") {
      return;
    }
    const self = { entityType: blocked.list.entity.entityType, key: blocked.list.entity.entityKey };
    const other = { entityType: otherType, key: otherKey };
    setOutcome({ kind: "running" });
    try {
      const { data, error, response } = await api.POST("/api/v1/relations", {
        body: {
          packId: blocked.list.packId,
          relationType,
          from: direction === "OUT" ? self : other,
          to: direction === "OUT" ? other : self,
          ...(replace ? { replaceExisting: true } : {}),
          effectiveDate: asOf,
        },
      });
      if (data) {
        const ended = data.relation.endedRelations.length;
        setOtherKey("");
        setReplace(false);
        finish(
          `관계를 ${data.asOf} 부터 등록했습니다.` + (ended > 0 ? ` 겹치는 관계 ${ended}개를 그 날로 끝냈습니다.` : ""),
        );
      } else {
        setOutcome({ kind: "failed", message: messageOf(error, response.status) });
      }
    } catch {
      setOutcome({ kind: "failed", message: CONNECTION_FAILED });
    }
  }

  const busy = outcome.kind === "running";
  // 끝낼 수 있는 것은 종료일이 없는 관계다. 그 밖의 까닭 (그 날 시작했다 따위)은 서버가 알린다.
  const endable = relations.relations.filter((relation) => relation.validTo === null);

  return (
    <section aria-labelledby="relation-editing-title" data-testid="relation-editing">
      <h2 id="relation-editing-title">관계의 등록과 끝내기</h2>
      <p>
        조회 시점 <time>{asOf}</time> 의 날로 등록하고 끝냅니다. 관계는 지우지 않습니다: 끝낸 관계에는 종료일이 들어가고 그
        날부터 유효하지 않습니다. 등록과 끝내기는 변동이 되어 영향과 조치로 이어집니다.
      </p>

      {outcome.kind === "running" && <p role="status">처리하는 중입니다…</p>}
      {outcome.kind === "failed" && <p role="alert">{outcome.message}</p>}
      {outcome.kind === "idle" && notice !== null && (
        <p role="status" data-testid="relation-editing-result">
          {notice}
        </p>
      )}

      {mayEdit && endable.length > 0 && (
        <table>
          <caption>끝낼 수 있는 관계</caption>
          <thead>
            <tr>
              <th scope="col">관계 유형</th>
              <th scope="col">출발 개체</th>
              <th scope="col">도착 개체</th>
              <th scope="col">시작일</th>
              <th scope="col">끝내기</th>
            </tr>
          </thead>
          <tbody>
            {endable.map((relation) => (
              <tr key={relation.id}>
                <td>{relation.relationType}</td>
                <td>
                  <EntityName entity={relation.source} />
                </td>
                <td>
                  <EntityName entity={relation.target} />
                </td>
                <td>{relation.validFrom}</td>
                <td>
                  <button type="button" disabled={busy || packId === null} onClick={() => void end(relation)}>
                    끝내기
                  </button>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}

      {mayEdit && blocked.kind === "loaded" && (
        <form onSubmit={(event) => void register(event)}>
          <h3>관계 등록</h3>
          <p>
            <label>
              관계 유형{" "}
              <select value={relationType} onChange={(event) => setRelationType(event.target.value)} required disabled={busy}>
                <option value="">고르세요</option>
                {(definition?.relationTypes ?? []).map((type) => (
                  <option key={type.name} value={type.name}>
                    {type.label} ({type.sourceType} → {type.targetType})
                  </option>
                ))}
              </select>
            </label>{" "}
            <label>
              방향{" "}
              <select value={direction} onChange={(event) => setDirection(event.target.value as "OUT" | "IN")} disabled={busy}>
                <option value="OUT">이 개체에서 나간다</option>
                <option value="IN">이 개체로 들어온다</option>
              </select>
            </label>
          </p>
          <p>
            <label>
              반대쪽 개체의 유형{" "}
              <select value={otherType} onChange={(event) => setOtherType(event.target.value)} required disabled={busy}>
                <option value="">고르세요</option>
                {(definition?.entityTypes ?? []).map((type) => (
                  <option key={type.name} value={type.name}>
                    {type.label}
                  </option>
                ))}
              </select>
            </label>{" "}
            <label>
              반대쪽 개체의 키{" "}
              <input value={otherKey} onChange={(event) => setOtherKey(event.target.value)} required disabled={busy} />
            </label>
          </p>
          <p>
            <label>
              <input type="checkbox" checked={replace} onChange={(event) => setReplace(event.target.checked)} disabled={busy} />{" "}
              앞의 관계를 바꾼다
            </label>{" "}
            <small>
              고르면 도착이 달라도 같은 출발의 같은 유형의 관계를 그 날로 끝냅니다. 고르지 않아도 같은 관계 (출발, 도착,
              유형이 같다)는 끝내고 새로 넣습니다.
            </small>
          </p>
          <button type="submit" disabled={busy}>
            관계 등록
          </button>
        </form>
      )}

      <h3>등록이 끝내 막아 둔 관계</h3>
      <p>
        등록이나 끝내기가 끝낸 관계는 파일의 판이 다시 넣지 못합니다 (판마다 알립니다). 파일에 맡기면 다음 파일의 판부터
        파일이 적은 대로 들어갑니다.
      </p>
      {blocked.kind === "loading" && <p>불러오는 중입니다…</p>}
      {blocked.kind === "failed" && <p role="alert">{blocked.message}</p>}
      {blocked.kind === "loaded" && blocked.list.blocked.length === 0 && (
        <p data-testid="blocked-empty">막아 둔 관계가 없습니다.</p>
      )}
      {blocked.kind === "loaded" && blocked.list.blocked.length > 0 && (
        <table>
          <caption>등록이 끝내 막아 둔 관계</caption>
          <thead>
            <tr>
              <th scope="col">관계 유형</th>
              <th scope="col">출발 개체</th>
              <th scope="col">도착 개체</th>
              <th scope="col">끝낸 날</th>
              <th scope="col">끝낸 등록</th>
              {mayEdit && <th scope="col">파일에 맡기기</th>}
            </tr>
          </thead>
          <tbody>
            {blocked.list.blocked.map((one) => (
              <tr key={one.relationId}>
                <td>{one.relationType}</td>
                <td>
                  <EntityName entity={one.from} />
                </td>
                <td>
                  <EntityName entity={one.to} />
                </td>
                <td>{one.endedOn}</td>
                <td>
                  {one.endedByInputSourceLabel}, {one.endedByEditionNo}판
                </td>
                {mayEdit && (
                  <td>
                    <button type="button" disabled={busy} onClick={() => void release(one)}>
                      파일에 맡기기
                    </button>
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
