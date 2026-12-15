import { useState } from "react";
import type { components } from "../api/schema";
import { Badge } from "../Badge";

// 작업 사본의 정의 (카드 B-47, D7 10절 "규칙 워크벤치", D2 AD-582). 규칙 워크벤치가 쓴다.
//
// 화면에서 고칠 수 있는 것은 셋이다: 있는 개체 유형에 속성을 더한다, 개체 유형·관계 유형·속성의 이름표를 고친다, 속성의
// 가릴 속성의 표시를 켜고 끈다. 여기에 개체 유형과 관계 유형을 더하고, 이 작업 사본에서 더한 것을 지우는 것이 더해졌다
// (카드 N-07). 화면은 적은 것을 서버에 보낼 뿐이다: 그 정의로 Pack 이 읽히는지, 형식과 유형을 바꾸지
// 못하는 것, 가릴 수 없는 속성 (표시 이름, 키의 열 따위)은 서버가 본다. 상태 (그대로, 고침, 더함)도 서버가 준 것이다.

type Ontology = components["schemas"]["RuleDraftOntology"];
type Attribute = Ontology["attributes"][number];
type Labeled = components["schemas"]["RuleDraftLabeled"];

const FORMATS: [Attribute["valueFormat"], string][] = [
  ["STRING", "글자"],
  ["INTEGER", "정수"],
  ["DECIMAL", "소수"],
  ["DATE", "날짜"],
  ["BOOLEAN", "참·거짓"],
];
const STATES: Record<string, string> = { SAME: "그대로", CHANGED: "고침", ADDED: "더함" };
type Direction = NonNullable<Labeled["impactDirection"]>;
const DIRECTIONS: [Direction, string][] = [
  ["SOURCE_TO_TARGET", "출발에서 도착으로"],
  ["TARGET_TO_SOURCE", "도착에서 출발로"],
  ["BOTH", "양쪽"],
  ["NONE", "퍼지지 않음"],
];

type Props = {
  ontology: Ontology;
  editable: boolean;
  busy: boolean;
  // intent: 새로 더하는가 (있는 이름이면 서버가 거부한다), 있는 것을 고치는가 (D2 AD-587).
  onSaveAttribute: (attribute: {
    intent: "ADD" | "UPDATE";
    name: string;
    label: string;
    entityType: string;
    valueFormat: string;
    sensitive: boolean;
  }) => Promise<boolean>;
  // 이 작업 사본에서 더한 속성을 지운다.
  onRemoveAttribute: (name: string) => Promise<boolean>;
  onSaveLabel: (kind: "ENTITY_TYPE" | "RELATION_TYPE", name: string, label: string) => Promise<boolean>;
  // 개체 유형과 관계 유형을 더하고, 이 작업 사본에서 더한 것을 지운다 (카드 N-07).
  onAddEntityType: (type: { name: string; label: string; parents: string[] }) => Promise<boolean>;
  onRemoveEntityType: (name: string) => Promise<boolean>;
  onAddRelationType: (relation: {
    name: string;
    label: string;
    sourceType: string;
    targetType: string;
    impactDirection: string;
  }) => Promise<boolean>;
  onRemoveRelationType: (name: string) => Promise<boolean>;
};

export function DraftOntology({
  ontology,
  editable,
  busy,
  onSaveAttribute,
  onRemoveAttribute,
  onSaveLabel,
  onAddEntityType,
  onRemoveEntityType,
  onAddRelationType,
  onRemoveRelationType,
}: Props) {
  const [name, setName] = useState("");
  const [label, setLabel] = useState("");
  const [entityType, setEntityType] = useState("");
  const [valueFormat, setValueFormat] = useState<Attribute["valueFormat"]>("STRING");
  const [sensitive, setSensitive] = useState(false);
  const type = entityType || (ontology.entityTypes[0]?.name ?? "");
  // 서버가 준 것: 배포하면 가림이 풀리는 속성. 검토하는 사람이 놓치지 않게 맨 위에 적는다.
  const unmasked = ontology.attributes.filter((attribute) => attribute.sensitiveChange === "OFF");

  return (
    <section aria-label="작업 사본의 정의" data-changed={ontology.changed}>
      <h3>정의</h3>
      <p>
        <small>
          화면에서 고치는 것은 넷입니다: 속성을 더한다, 이름표를 고친다, 가릴 속성의 표시를 켜고 끈다, 개체 유형과 관계 유형을
          더한다. 규칙과 함께 검토와 승인을 거쳐 한 번에 배포됩니다. 있는 속성의 형식을 바꾸거나, 적재된 것을 지우는 것은 파일로
          합니다 (이 작업 사본에서 더한 속성과 유형, 관계 유형은 배포하기 전까지 지울 수 있습니다: 배포한 뒤에는 지우지 못하고, 그
          배포는 되돌릴 수 없습니다). 더한 속성과 유형, 관계 유형은 입력 자료의 매핑이 읽지 않습니다: 속성의 값은 하나씩 등록하거나
          매핑을 파일로 고쳐 넣고, 더한 유형의 개체와 더한 관계 유형의 관계는 매핑을 파일로 더한 뒤에 들어옵니다.
        </small>
      </p>
      {unmasked.length > 0 && (
        <p role="alert" data-testid="ontology-unmasked">
          <strong>가림이 풀리는 속성이 있습니다:</strong> {unmasked.map((attribute) => `${attribute.label} (${attribute.name})`).join(", ")}.
          배포하면 그 값이 가린 값 보기 권한이 없는 요청에도 보입니다. 승인과 배포는 가린 값 보기 권한이 있는 사람이 합니다.
        </p>
      )}
      <table aria-label="작업 사본의 속성">
        <thead>
          <tr>
            <th scope="col">이름</th>
            <th scope="col">이름표</th>
            <th scope="col">개체 유형</th>
            <th scope="col">값의 형식</th>
            <th scope="col">가릴 속성</th>
            <th scope="col">상태</th>
          </tr>
        </thead>
        <tbody>
          {ontology.attributes.map((attribute) => (
            <AttributeRow
              // 서버가 준 값이 바뀌면 그 줄의 칸을 새 값으로 다시 채운다 (펼쳐 둔 칸은 그대로 둔다).
              key={`${attribute.name}|${attribute.label}|${attribute.sensitive}`}
              attribute={attribute} editable={editable} busy={busy} onSave={onSaveAttribute} onRemove={onRemoveAttribute} />
          ))}
        </tbody>
      </table>
      {editable && (
        <form
          aria-label="속성 더하기"
          onSubmit={(event) => {
            event.preventDefault();
            void onSaveAttribute({ intent: "ADD", name, label, entityType: type, valueFormat, sensitive }).then((ok) => {
              if (ok) {
                setName("");
                setLabel("");
                setSensitive(false);
              }
            });
          }}
        >
          <label>
            새 속성의 이름 <input value={name} onChange={(event) => setName(event.target.value)} required />
          </label>{" "}
          <label>
            이름표 <input value={label} onChange={(event) => setLabel(event.target.value)} required />
          </label>{" "}
          <label>
            개체 유형{" "}
            <select value={type} onChange={(event) => setEntityType(event.target.value)}>
              {ontology.entityTypes.map((one) => (
                <option key={one.name} value={one.name}>
                  {one.label} ({one.name})
                </option>
              ))}
            </select>
          </label>{" "}
          <label>
            값의 형식{" "}
            <select value={valueFormat} onChange={(event) => setValueFormat(event.target.value as Attribute["valueFormat"])}>
              {FORMATS.map(([value, text]) => (
                <option key={value} value={value}>
                  {text}
                </option>
              ))}
            </select>
          </label>{" "}
          <label>
            <input type="checkbox" checked={sensitive} onChange={(event) => setSensitive(event.target.checked)} /> 가릴 속성
          </label>{" "}
          <button type="submit" disabled={busy}>
            속성 더하기
          </button>
        </form>
      )}
      <LabelTable
        title="개체 유형의 이름표"
        what="개체 유형"
        items={ontology.entityTypes}
        editable={editable}
        busy={busy}
        onSave={(n, l) => onSaveLabel("ENTITY_TYPE", n, l)}
        onRemove={onRemoveEntityType}
      />
      {editable && <EntityTypeForm ontology={ontology} busy={busy} onAdd={onAddEntityType} />}
      <LabelTable
        title="관계 유형의 이름표"
        what="관계 유형"
        items={ontology.relationTypes}
        editable={editable}
        busy={busy}
        onSave={(n, l) => onSaveLabel("RELATION_TYPE", n, l)}
        onRemove={onRemoveRelationType}
      />
      {editable && <RelationTypeForm ontology={ontology} busy={busy} onAdd={onAddRelationType} />}
    </section>
  );
}

function AttributeRow({
  attribute,
  editable,
  busy,
  onSave,
  onRemove,
}: {
  attribute: Attribute;
  editable: boolean;
  busy: boolean;
  onSave: Props["onSaveAttribute"];
  onRemove: Props["onRemoveAttribute"];
}) {
  const [label, setLabel] = useState(attribute.label);
  const [sensitive, setSensitive] = useState(attribute.sensitive);
  const dirty = label !== attribute.label || sensitive !== attribute.sensitive;
  return (
    <tr data-name={attribute.name} data-state={attribute.state}>
      <td>
        <code>{attribute.name}</code>
      </td>
      <td>
        {editable ? (
          <input aria-label={`${attribute.name} 의 이름표`} value={label} onChange={(event) => setLabel(event.target.value)} />
        ) : (
          attribute.label
        )}
      </td>
      <td>{attribute.entityType}</td>
      <td>{FORMATS.find(([value]) => value === attribute.valueFormat)?.[1] ?? attribute.valueFormat}</td>
      <td>
        {editable ? (
          <input
            type="checkbox"
            aria-label={`${attribute.name} 을(를) 가릴 속성으로`}
            checked={sensitive}
            onChange={(event) => setSensitive(event.target.checked)}
          />
        ) : attribute.sensitive ? (
          "가림"
        ) : (
          ""
        )}{" "}
        {editable && dirty && (
          <button
            type="button"
            disabled={busy}
            onClick={() =>
              void onSave({
                intent: "UPDATE",
                name: attribute.name,
                label,
                entityType: attribute.entityType,
                valueFormat: attribute.valueFormat,
                sensitive,
              })
            }
          >
            넣기
          </button>
        )}
      </td>
      <td>
        {attribute.state !== "SAME" && <Badge tone={attribute.state === "ADDED" ? "ok" : "warn"}>{STATES[attribute.state]}</Badge>}{" "}
        {attribute.sensitiveChange === "OFF" && (
          <span data-testid="unmasked">
            <Badge tone="hot">가림 풀림</Badge>
          </span>
        )}
        {attribute.sensitiveChange === "ON" && <Badge tone="ok">가림 켬</Badge>}{" "}
        {editable && attribute.state === "ADDED" && (
          <button
            type="button"
            disabled={busy}
            aria-label={`${attribute.name} 지우기`}
            onClick={() => window.confirm(`이 작업 사본에서 더한 속성 ${attribute.name} 을(를) 지웁니다.`) && void onRemove(attribute.name)}
          >
            지우기
          </button>
        )}
      </td>
    </tr>
  );
}

function EntityTypeForm({ ontology, busy, onAdd }: { ontology: Ontology; busy: boolean; onAdd: Props["onAddEntityType"] }) {
  const [name, setName] = useState("");
  const [label, setLabel] = useState("");
  const [parent, setParent] = useState("");
  return (
    <form
      aria-label="개체 유형 더하기"
      onSubmit={(event) => {
        event.preventDefault();
        void onAdd({ name, label, parents: parent ? [parent] : [] }).then((ok) => {
          if (ok) {
            setName("");
            setLabel("");
            setParent("");
          }
        });
      }}
    >
      <label>
        새 개체 유형의 이름 <input value={name} onChange={(event) => setName(event.target.value)} required />
      </label>{" "}
      <label>
        이름표 <input value={label} onChange={(event) => setLabel(event.target.value)} required />
      </label>{" "}
      <label>
        상위 유형{" "}
        <select value={parent} onChange={(event) => setParent(event.target.value)}>
          <option value="">없음</option>
          {ontology.entityTypes.map((one) => (
            <option key={one.name} value={one.name}>
              {one.label} ({one.name})
            </option>
          ))}
        </select>
      </label>{" "}
      <button type="submit" disabled={busy}>
        개체 유형 더하기
      </button>
    </form>
  );
}

function RelationTypeForm({ ontology, busy, onAdd }: { ontology: Ontology; busy: boolean; onAdd: Props["onAddRelationType"] }) {
  const [name, setName] = useState("");
  const [label, setLabel] = useState("");
  const [source, setSource] = useState("");
  const [target, setTarget] = useState("");
  const [direction, setDirection] = useState<Direction>("SOURCE_TO_TARGET");
  const first = ontology.entityTypes[0]?.name ?? "";
  const types = ontology.entityTypes.map((one) => (
    <option key={one.name} value={one.name}>
      {one.label} ({one.name})
    </option>
  ));
  return (
    <form
      aria-label="관계 유형 더하기"
      onSubmit={(event) => {
        event.preventDefault();
        void onAdd({ name, label, sourceType: source || first, targetType: target || first, impactDirection: direction }).then((ok) => {
          if (ok) {
            setName("");
            setLabel("");
          }
        });
      }}
    >
      <label>
        새 관계 유형의 이름 <input value={name} onChange={(event) => setName(event.target.value)} required />
      </label>{" "}
      <label>
        이름표 <input value={label} onChange={(event) => setLabel(event.target.value)} required />
      </label>{" "}
      <label>
        출발 유형{" "}
        <select value={source || first} onChange={(event) => setSource(event.target.value)}>
          {types}
        </select>
      </label>{" "}
      <label>
        도착 유형{" "}
        <select value={target || first} onChange={(event) => setTarget(event.target.value)}>
          {types}
        </select>
      </label>{" "}
      <label>
        영향의 방향{" "}
        <select value={direction} onChange={(event) => setDirection(event.target.value as Direction)}>
          {DIRECTIONS.map(([value, text]) => (
            <option key={value} value={value}>
              {text}
            </option>
          ))}
        </select>
      </label>{" "}
      <button type="submit" disabled={busy}>
        관계 유형 더하기
      </button>
    </form>
  );
}

// 개체 유형이면 상위 유형을, 관계 유형이면 출발과 도착, 영향의 방향을 적는다 (서버가 준 것 그대로).
function shape(item: Labeled): string {
  if (item.sourceType != null && item.targetType != null) {
    const direction = DIRECTIONS.find(([value]) => value === item.impactDirection)?.[1] ?? item.impactDirection ?? "";
    return `${item.sourceType} → ${item.targetType} (영향: ${direction})`;
  }
  return item.parents && item.parents.length > 0 ? `상위 유형: ${item.parents.join(", ")}` : "";
}

function LabelTable({
  title,
  what,
  items,
  editable,
  busy,
  onSave,
  onRemove,
}: {
  title: string;
  what: string;
  items: Labeled[];
  editable: boolean;
  busy: boolean;
  onSave: (name: string, label: string) => Promise<boolean>;
  onRemove: (name: string) => Promise<boolean>;
}) {
  return (
    <details>
      <summary>
        {title} ({items.length})
      </summary>
      <table aria-label={title}>
        <thead>
          <tr>
            <th scope="col">이름</th>
            <th scope="col">이름표</th>
            <th scope="col">꼴</th>
            <th scope="col">상태</th>
          </tr>
        </thead>
        <tbody>
          {items.map((item) => (
            <LabelRow key={`${item.name}|${item.label}`} item={item} what={what} editable={editable} busy={busy} onSave={onSave} onRemove={onRemove} />
          ))}
        </tbody>
      </table>
    </details>
  );
}

function LabelRow({
  item,
  what,
  editable,
  busy,
  onSave,
  onRemove,
}: {
  item: Labeled;
  what: string;
  editable: boolean;
  busy: boolean;
  onSave: (name: string, label: string) => Promise<boolean>;
  onRemove: (name: string) => Promise<boolean>;
}) {
  const [label, setLabel] = useState(item.label);
  return (
    <tr data-name={item.name} data-state={item.state}>
      <td>
        <code>{item.name}</code>
      </td>
      <td>
        {editable ? (
          <>
            <input aria-label={`${item.name} 의 이름표`} value={label} onChange={(event) => setLabel(event.target.value)} />{" "}
            {label !== item.label && (
              <button type="button" disabled={busy} onClick={() => void onSave(item.name, label)}>
                넣기
              </button>
            )}
          </>
        ) : (
          item.label
        )}
      </td>
      <td>{shape(item)}</td>
      <td>
        {item.state !== "SAME" && <Badge tone={item.state === "ADDED" ? "ok" : "warn"}>{STATES[item.state]}</Badge>}{" "}
        {editable && item.state === "ADDED" && (
          <button
            type="button"
            disabled={busy}
            aria-label={`${item.name} 지우기`}
            onClick={() => window.confirm(`이 작업 사본에서 더한 ${what} ${item.name} 을(를) 지웁니다.`) && void onRemove(item.name)}
          >
            지우기
          </button>
        )}
      </td>
    </tr>
  );
}
