import { Masked } from "./Masked";
import { useEffect, useState } from "react";
import { Link } from "react-router";
import { api, type AttributeValuesAsOf, type EntityRef, type RelationsAsOf } from "../api/client";
import { CONNECTION_FAILED, messageOf } from "../api/problem";
import { EntityName } from "./EntityName";

// 관계 지도의 살펴보기 (카드 D-40, D2 AD-558 의 (4)): 지도에서 고른 개체 하나를 옆에서 본다.
//
// 이 칸은 계산하지 않는다. 속성 값은 getAttributeValuesAsOf, 관계의 수와 앞의 몇 개는 getRelationsAsOf 가 준 그대로다
// (지도의 간선을 세지 않는다: 지도는 깊이와 한도로 잘린 것이라 그 개체의 관계 전부가 아니다). 조회 시점은 지도가 답한
// 날짜를 받는다: 지도, 살펴보기, 아래의 관계 목록이 같은 날짜를 본다.

// 관계를 몇 개까지 보일지. 전체 수는 서버가 센 것을 함께 보인다.
const SHOWN = 5;

type Loaded<T> = { kind: "loading" } | { kind: "loaded"; answer: T } | { kind: "failed"; message: string };

type Props = {
  entity: EntityRef;
  asOf: string;
  // 지도의 가운데 개체인가. 가운데 개체에는 "가운데로"가 없다.
  isCenter: boolean;
  onCenter: (entityId: string) => void;
  // 경로 찾기의 출발과 도착에 넣는다. 없으면 그 단추를 보이지 않는다.
  onPathFrom?: (entityId: string) => void;
  onPathTo?: (entityId: string) => void;
};

export function MapInspector({ entity, asOf, isCenter, onCenter, onPathFrom, onPathTo }: Props) {
  const [values, setValues] = useState<Loaded<AttributeValuesAsOf>>({ kind: "loading" });
  const [relations, setRelations] = useState<Loaded<RelationsAsOf>>({ kind: "loading" });
  const entityId = entity.entityId;

  useEffect(() => {
    // 개체나 날짜가 바뀐 뒤에 늦게 온 답은 버린다.
    let current = true;
    setValues({ kind: "loading" });
    setRelations({ kind: "loading" });
    void (async () => {
      try {
        const { data, error, response } = await api.GET("/api/v1/attribute-values", { params: { query: { entityId, asOf } } });
        if (current) {
          setValues(data ? { kind: "loaded", answer: data } : { kind: "failed", message: messageOf(error, response.status) });
        }
      } catch {
        if (current) {
          setValues({ kind: "failed", message: CONNECTION_FAILED });
        }
      }
    })();
    void (async () => {
      try {
        const { data, error, response } = await api.GET("/api/v1/relations", {
          params: { query: { entityId, asOf, limit: SHOWN } },
        });
        if (current) {
          setRelations(data ? { kind: "loaded", answer: data } : { kind: "failed", message: messageOf(error, response.status) });
        }
      } catch {
        if (current) {
          setRelations({ kind: "failed", message: CONNECTION_FAILED });
        }
      }
    })();
    return () => {
      current = false;
    };
  }, [entityId, asOf]);

  return (
    <aside aria-label="살펴보기" className="map-inspector" data-entity-id={entityId} data-as-of={asOf}>
      <h3>살펴보기</h3>
      <p>
        <EntityName entity={entity} /> {isCenter && <small>가운데 개체</small>}
      </p>
      <p>
        {!isCenter && (
          <>
            <button type="button" onClick={() => onCenter(entityId)}>
              가운데로
            </button>{" "}
          </>
        )}
        <Link to={`/impact?${new URLSearchParams({ impactEntityId: entityId, impactAsOf: asOf })}`}>영향 범위 보기</Link>{" "}
        {onPathFrom && (
          <button type="button" onClick={() => onPathFrom(entityId)}>
            경로의 출발로
          </button>
        )}{" "}
        {onPathTo && (
          <button type="button" onClick={() => onPathTo(entityId)}>
            경로의 도착으로
          </button>
        )}
      </p>

      {values.kind === "loading" && <p>속성 값을 불러오는 중입니다…</p>}
      {values.kind === "failed" && <p role="alert">{values.message}</p>}
      {values.kind === "loaded" &&
        (values.answer.values.length === 0 ? (
          <p data-testid="inspector-values-empty">조회 시점 {values.answer.asOf} 에 유효한 속성 값이 없습니다.</p>
        ) : (
          <table>
            <caption>속성 값</caption>
            <thead>
              <tr>
                <th scope="col">속성</th>
                <th scope="col">값</th>
                <th scope="col">시작일</th>
              </tr>
            </thead>
            <tbody>
              {values.answer.values.map((value) => (
                <tr key={`${value.attributeName}|${value.validFrom}`} data-value-attribute={value.attributeName}>
                  <td>{value.attributeLabel}</td>
                  {/* 보이는 글자는 서버가 준 것이다: 참·거짓은 예, 아니오로 온다. */}
                  <td>{value.masked ? <Masked /> : value.valueDisplay}</td>
                  <td>{value.validFrom}</td>
                </tr>
              ))}
            </tbody>
          </table>
        ))}

      {relations.kind === "loading" && <p>관계를 불러오는 중입니다…</p>}
      {relations.kind === "failed" && <p role="alert">{relations.message}</p>}
      {relations.kind === "loaded" && (
        <>
          <p>
            조회 시점 {relations.answer.asOf} 에 유효한 관계 <strong data-testid="inspector-relation-total">{relations.answer.total}</strong>
            건
            {relations.answer.total > relations.answer.relations.length &&
              ` 가운데 앞의 ${relations.answer.relations.length}건입니다. 모두 보려면 가운데로 옮기세요.`}
          </p>
          <ul aria-label="관계">
            {relations.answer.relations.map((relation) => {
              // 이 개체가 관계의 출발인가. 화살표는 관계에 적힌 방향이다.
              const outgoing = relation.source.entityId === entityId;
              const other = outgoing ? relation.target : relation.source;
              return (
                <li key={relation.id} data-relation-id={relation.id}>
                  {outgoing ? "—" : "←"} <strong>{relation.relationType}</strong> {outgoing ? "→" : "—"}{" "}
                  {other.displayName ?? other.entityKey}{" "}
                  <small>
                    ({other.entityTypeLabel} {other.entityKey})
                  </small>
                </li>
              );
            })}
          </ul>
        </>
      )}
    </aside>
  );
}
