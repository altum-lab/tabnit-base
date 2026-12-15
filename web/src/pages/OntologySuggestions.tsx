import { useState } from "react";
import { api } from "../api/client";
import { CONNECTION_FAILED, messageOf } from "../api/problem";
import type { components } from "../api/schema";

// 온톨로지의 초안 (기능 7-6, 카드 N-07, D7 10절 "규칙 워크벤치"). 규칙 워크벤치의 정의의 칸이 쓴다.
//
// 업무 자료의 글을 주면 서버가 AI 에게 물어 개체 유형, 관계 유형, 속성의 초안을 돌려준다. **초안은 작업 사본에 들어가지
// 않는다**: 사람이 줄마다 이름표를 고치고 "넣기"를 누른 것만, 손으로 더하는 것과 같은 주소로 들어간다. 받을 수 있는 줄과
// 거른 줄, 그 까닭은 서버가 준 것 그대로다: 화면은 고르지도 세지도 않는다. 준 글과 초안은 브라우저에 저장하지 않는다.
// 모델 자리가 꺼져 있는 설치에서는 이 칸이 없다 (부르는 쪽이 가린다).

type Suggestion = components["schemas"]["RuleDraftOntologySuggestion"];
type EntityType = Suggestion["entityTypes"][number];
type RelationType = Suggestion["relationTypes"][number];
type Attribute = Suggestion["attributes"][number];

const KINDS: Record<string, string> = { ENTITY_TYPE: "개체 유형", RELATION_TYPE: "관계 유형", ATTRIBUTE: "속성" };

type Props = {
  packId: string;
  busy: boolean;
  onAddEntityType: (type: { name: string; label: string; parents: string[] }) => Promise<boolean>;
  onAddRelationType: (relation: {
    name: string;
    label: string;
    sourceType: string;
    targetType: string;
    impactDirection: string;
  }) => Promise<boolean>;
  onAddAttribute: (attribute: {
    intent: "ADD" | "UPDATE";
    name: string;
    label: string;
    entityType: string;
    valueFormat: string;
    sensitive: boolean;
  }) => Promise<boolean>;
};

export function OntologySuggestions({ packId, busy, onAddEntityType, onAddRelationType, onAddAttribute }: Props) {
  const [text, setText] = useState("");
  const [asking, setAsking] = useState(false);
  const [failure, setFailure] = useState<string | null>(null);
  const [suggestion, setSuggestion] = useState<Suggestion | null>(null);
  // 넣은 줄: 다시 넣지 않게 줄에서 단추를 거둔다.
  const [added, setAdded] = useState<string[]>([]);
  // 청한 차례: 다시 청하면 줄을 새로 그려, 앞의 답의 이름표나 고치다 둔 이름표가 새 답의 줄에 남지 않게 한다.
  const [round, setRound] = useState(0);

  async function ask() {
    setAsking(true);
    setFailure(null);
    try {
      const { data, error, response } = await api.POST("/api/v1/rule-draft-ontology-suggestions", { body: { packId, text } });
      if (data) {
        setSuggestion(data);
        setAdded([]);
        setRound((before) => before + 1);
      } else {
        setFailure(messageOf(error, response.status));
      }
    } catch {
      setFailure(CONNECTION_FAILED);
    } finally {
      setAsking(false);
    }
  }

  const done = (name: string) => (ok: boolean) => {
    if (ok) {
      setAdded((before) => [...before, name]);
    }
  };
  const empty =
    suggestion !== null &&
    suggestion.entityTypes.length === 0 &&
    suggestion.relationTypes.length === 0 &&
    suggestion.attributes.length === 0;

  return (
    <details data-testid="ontology-suggestions">
      <summary>AI 에게 초안 청하기</summary>
      <p>
        <small>
          업무 자료의 글 (규정의 글, 표의 열 이름과 앞의 몇 줄)을 붙여 넣으면 AI 가 개체 유형, 관계 유형, 속성의 초안을
          제안합니다. 초안은 작업 사본에 들어가지 않습니다: 줄마다 이름표를 고치고 넣기를 누른 것만 들어가고, 규칙과 함께 검토와
          승인을 거칩니다. 붙여 넣은 글은 설치 설정에 적은 모델로 가고, 제품에 보관하지 않습니다. 고객의 자료를 넣기 전에 그
          모델이 어디에 있는지 확인하세요.
        </small>
      </p>
      <form
        aria-label="초안 청하기"
        onSubmit={(event) => {
          event.preventDefault();
          void ask();
        }}
      >
        <label>
          업무 자료의 글
          <br />
          <textarea value={text} onChange={(event) => setText(event.target.value)} rows={6} cols={80} maxLength={20000} required />
        </label>
        <br />
        <button type="submit" disabled={asking || busy}>
          {asking ? "모델에게 묻는 중" : "초안 청하기"}
        </button>
      </form>
      {failure && <p role="alert">{failure}</p>}
      {empty && <p data-testid="suggestions-empty">받을 수 있는 초안이 없습니다.</p>}
      {suggestion && suggestion.entityTypes.length > 0 && (
        <table aria-label="제안된 개체 유형">
          <thead>
            <tr>
              <th scope="col">이름</th>
              <th scope="col">이름표</th>
              <th scope="col">상위 유형</th>
              <th scope="col">넣기</th>
            </tr>
          </thead>
          <tbody>
            {suggestion.entityTypes.map((type) => (
              <EntityTypeRow key={`${round}:${type.name}`} type={type} busy={busy} added={added.includes(type.name)}
                onAdd={(label) => onAddEntityType({ name: type.name, label, parents: type.parents }).then(done(type.name))} />
            ))}
          </tbody>
        </table>
      )}
      {suggestion && suggestion.relationTypes.length > 0 && (
        <table aria-label="제안된 관계 유형">
          <thead>
            <tr>
              <th scope="col">이름</th>
              <th scope="col">이름표</th>
              <th scope="col">출발과 도착</th>
              <th scope="col">영향의 방향</th>
              <th scope="col">넣기</th>
            </tr>
          </thead>
          <tbody>
            {suggestion.relationTypes.map((relation) => (
              <RelationTypeRow key={`${round}:${relation.name}`} relation={relation} busy={busy} added={added.includes(relation.name)}
                onAdd={(label) =>
                  onAddRelationType({
                    name: relation.name,
                    label,
                    sourceType: relation.sourceType,
                    targetType: relation.targetType,
                    impactDirection: relation.impactDirection,
                  }).then(done(relation.name))
                } />
            ))}
          </tbody>
        </table>
      )}
      {suggestion && suggestion.attributes.length > 0 && (
        <table aria-label="제안된 속성">
          <thead>
            <tr>
              <th scope="col">이름</th>
              <th scope="col">이름표</th>
              <th scope="col">개체 유형</th>
              <th scope="col">값의 형식</th>
              <th scope="col">넣기</th>
            </tr>
          </thead>
          <tbody>
            {suggestion.attributes.map((attribute) => (
              <AttributeRow key={`${round}:${attribute.name}`} attribute={attribute} busy={busy} added={added.includes(attribute.name)}
                onAdd={(label) =>
                  onAddAttribute({
                    intent: "ADD",
                    name: attribute.name,
                    label,
                    entityType: attribute.entityType,
                    valueFormat: attribute.valueFormat,
                    sensitive: false,
                  }).then(done(attribute.name))
                } />
            ))}
          </tbody>
        </table>
      )}
      {suggestion && suggestion.skipped.length > 0 && (
        <>
          <p>거른 줄 (받을 수 없어 초안에서 뺐습니다):</p>
          <ul aria-label="거른 줄">
            {suggestion.skipped.map((one, index) => (
              <li key={index}>
                {KINDS[one.kind] ?? one.kind} {one.name === "" ? "(이름 없음)" : <code>{one.name}</code>}: {one.reason}
              </li>
            ))}
          </ul>
        </>
      )}
    </details>
  );
}

function Adding({ name, label, busy, added, onAdd }: { name: string; label: string; busy: boolean; added: boolean; onAdd: (label: string) => void }) {
  return added ? (
    <span data-testid="suggestion-added">넣음</span>
  ) : (
    <button type="button" disabled={busy || label.trim() === ""} aria-label={`${name} 넣기`} onClick={() => onAdd(label)}>
      넣기
    </button>
  );
}

function EntityTypeRow({ type, busy, added, onAdd }: { type: EntityType; busy: boolean; added: boolean; onAdd: (label: string) => void }) {
  const [label, setLabel] = useState(type.label);
  return (
    <tr data-name={type.name}>
      <td>
        <code>{type.name}</code>
      </td>
      <td>
        <input aria-label={`제안된 ${type.name} 의 이름표`} value={label} onChange={(event) => setLabel(event.target.value)} disabled={added} />
      </td>
      <td>{type.parents.join(", ")}</td>
      <td>
        <Adding name={type.name} label={label} busy={busy} added={added} onAdd={onAdd} />
      </td>
    </tr>
  );
}

function RelationTypeRow({ relation, busy, added, onAdd }: { relation: RelationType; busy: boolean; added: boolean; onAdd: (label: string) => void }) {
  const [label, setLabel] = useState(relation.label);
  return (
    <tr data-name={relation.name}>
      <td>
        <code>{relation.name}</code>
      </td>
      <td>
        <input aria-label={`제안된 ${relation.name} 의 이름표`} value={label} onChange={(event) => setLabel(event.target.value)} disabled={added} />
      </td>
      <td>
        {relation.sourceType} → {relation.targetType}
      </td>
      <td>{relation.impactDirection}</td>
      <td>
        <Adding name={relation.name} label={label} busy={busy} added={added} onAdd={onAdd} />
      </td>
    </tr>
  );
}

function AttributeRow({ attribute, busy, added, onAdd }: { attribute: Attribute; busy: boolean; added: boolean; onAdd: (label: string) => void }) {
  const [label, setLabel] = useState(attribute.label);
  return (
    <tr data-name={attribute.name}>
      <td>
        <code>{attribute.name}</code>
      </td>
      <td>
        <input aria-label={`제안된 ${attribute.name} 의 이름표`} value={label} onChange={(event) => setLabel(event.target.value)} disabled={added} />
      </td>
      <td>{attribute.entityType}</td>
      <td>{attribute.valueFormat}</td>
      <td>
        <Adding name={attribute.name} label={label} busy={busy} added={added} onAdd={onAdd} />
      </td>
    </tr>
  );
}
