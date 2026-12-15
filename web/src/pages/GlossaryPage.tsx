import { announcePack } from "../Assistant";
import { useContext, useEffect, useRef, useState } from "react";
import { api, type PackDefinition, type PackSummary } from "../api/client";
import { CONNECTION_FAILED, messageOf } from "../api/problem";
import { SessionContext } from "../session";
import { formatInstant } from "../time";
import { Badge } from "../Badge";
import { useLastPack } from "../lastPack";

// 용어 사전 화면 (카드 D-24, 최소판. D2 AD-479, AD-491). 적재된 Pack 의 개체 유형, 속성, 관계 유형의 이름과 이름표와 뜻을
// 한 표에 모아 보고 글자로 찾는다. 서버의 listPacks 와 getPackDefinition (docs/api/openapi.yaml) 의 값을 쓴다.
//
// 이 화면은 계산하지 않고 고치지 않는다.
// - 줄의 차례는 서버가 준 것이다: 개체 유형, 속성, 관계 유형을 그 차례로 잇는다. 다시 정렬하지 않는다.
// - 찾기는 줄을 거르기만 한다. 수는 화면이 보이는 줄의 수다: 용어의 수는 서버가 준 세 목록의 길이를 더한 것이고,
//   찾았을 때의 수는 남은 줄의 수다. 서버에는 "용어"라는 값이 없어 서버가 주는 수가 없다 (AD-491).
// - 뜻은 사람이 쓴 설명글이 아니다. Pack 의 형식에 그런 항목이 없다 (D6). 정의에 적힌 것 (상위 유형, 표시 이름의 속성,
//   어느 유형의 속성인지와 값의 형식, 관계의 양 끝의 유형과 영향 방향)을 문장으로 옮긴 것이다 (AD-491).
// - 고치는 단추가 없다. 고치려면 Pack 의 파일을 고쳐 다시 적재한다.

type Packs =
  | { kind: "loading" }
  | { kind: "loaded"; packs: PackSummary[] }
  | { kind: "failed"; message: string };

type View =
  | { kind: "idle" }
  | { kind: "loading" }
  | { kind: "loaded"; definition: PackDefinition }
  | { kind: "failed"; message: string };

type Kind = "ENTITY_TYPE" | "ATTRIBUTE" | "RELATION_TYPE";

type Term = { kind: Kind; name: string; label: string; meaning: string };

const KINDS: Record<Kind, string> = { ENTITY_TYPE: "개체 유형", ATTRIBUTE: "속성", RELATION_TYPE: "관계 유형" };

const FORMATS: Record<string, string> = { STRING: "글자", INTEGER: "정수", DECIMAL: "소수", DATE: "날짜", BOOLEAN: "참·거짓" };

const DIRECTIONS: Record<string, string> = {
  SOURCE_TO_TARGET: "영향은 출발에서 도착으로 퍼집니다.",
  TARGET_TO_SOURCE: "영향은 도착에서 출발로 퍼집니다.",
  BOTH: "영향은 양쪽으로 퍼집니다.",
  NONE: "영향은 이 관계로 퍼지지 않습니다.",
};

// 정의를 용어의 줄로 옮긴다. 차례는 서버가 준 그대로다.
function termsOf(definition: PackDefinition): Term[] {
  // 뜻에는 이름표를 적는다. 정의에 없는 이름이면 이름 그대로 적는다.
  const typeLabels = new Map(definition.entityTypes.map((type) => [type.name, type.label]));
  const attributeLabels = new Map(definition.attributes.map((attribute) => [attribute.name, attribute.label]));
  const typeLabel = (name: string) => typeLabels.get(name) ?? name;

  const terms: Term[] = [];
  for (const type of definition.entityTypes) {
    const parts = [
      type.parents.length > 0 ? `'${type.parents.map(typeLabel).join("', '")}'의 하위 유형입니다.` : "개체 유형입니다.",
    ];
    if (type.displayNameAttribute !== null) {
      parts.push(`표시 이름은 속성 '${attributeLabels.get(type.displayNameAttribute) ?? type.displayNameAttribute}'입니다.`);
    } else if (type.parents.length > 0) {
      // 상위 유형에 있는지는 답이 알려 주지 않는다: 받는다고 단정하지 않는다 (Pack 정의 화면과 같은 말이다).
      parts.push("표시 이름의 속성은 이 유형에 적지 않았습니다. 상위 유형에 있으면 그것을 씁니다.");
    }
    terms.push({ kind: "ENTITY_TYPE", name: type.name, label: type.label, meaning: parts.join(" ") });
  }
  for (const attribute of definition.attributes) {
    terms.push({
      kind: "ATTRIBUTE",
      name: attribute.name,
      label: attribute.label,
      meaning: `개체 유형 '${typeLabel(attribute.entityType)}'의 속성입니다. 값의 형식은 ${
        FORMATS[attribute.valueFormat] ?? attribute.valueFormat
      }입니다.`,
    });
  }
  for (const relation of definition.relationTypes) {
    terms.push({
      kind: "RELATION_TYPE",
      name: relation.name,
      label: relation.label,
      meaning: `출발 '${typeLabel(relation.sourceType)}', 도착 '${typeLabel(relation.targetType)}'인 관계입니다. ${
        DIRECTIONS[relation.impactDirection] ?? relation.impactDirection
      }`,
    });
  }
  return terms;
}

export function GlossaryPage() {
  const [packs, setPacks] = useState<Packs>({ kind: "loading" });
  const [packId, setPackId] = useState("");
  // AI 도우미에게 고른 Pack 을 알린다 (이 화면은 Pack 을 주소에 두지 않는다).
  useEffect(() => {
    announcePack(packId);
  }, [packId]);
  const [view, setView] = useState<View>({ kind: "idle" });
  const [query, setQuery] = useState("");
  // 늦게 온 답이 새 답을 덮지 않게 한다.
  const latest = useRef(0);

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
      // 화면을 떠난 뒤에 온 정의의 답을 버린다.
      latest.current++;
    };
  }, []);

  // 마지막에 본 Pack 으로 연다 (카드 D-33).
  useLastPack(packId, packs.kind === "loaded" ? packs.packs : null, (last) => void choose(last));

  async function choose(next: string) {
    const turn = ++latest.current;
    setPackId(next);
    if (!next) {
      setView({ kind: "idle" });
      return;
    }
    setView({ kind: "loading" });
    try {
      const { data, error, response } = await api.GET("/api/v1/pack-definition", { params: { query: { packId: next } } });
      if (turn !== latest.current) {
        return;
      }
      setView(data ? { kind: "loaded", definition: data } : { kind: "failed", message: messageOf(error, response.status) });
    } catch {
      if (turn === latest.current) {
        setView({ kind: "failed", message: CONNECTION_FAILED });
      }
    }
  }

  return (
    <section aria-labelledby="glossary-title">
      <h1 id="glossary-title">용어 사전</h1>
      <p>
        적재된 Pack 이 정한 용어를 한 표에 모아 봅니다: 개체 유형, 속성, 관계 유형의 이름표와 이름과 뜻. 여기서는 고칠 수
        없습니다. 고치려면 Pack 의 파일을 고쳐 다시 적재합니다.
      </p>

      {packs.kind === "loading" && <p role="status">Pack 의 목록을 불러오는 중입니다…</p>}
      {packs.kind === "failed" && <p role="alert">{packs.message}</p>}
      {packs.kind === "loaded" && packs.packs.length === 0 && (
        <p>적재된 Pack 이 없습니다. 규칙 관리자가 Pack 을 적재한 뒤에 볼 수 있습니다.</p>
      )}
      {packs.kind === "loaded" && packs.packs.length > 0 && (
        <p>
          <label htmlFor="glossary-pack">Pack</label>{" "}
          <select id="glossary-pack" value={packId} onChange={(e) => void choose(e.target.value)}>
            <option value="">Pack 을 고르세요</option>
            {packs.packs.map((candidate) => (
              <option key={candidate.packId} value={candidate.packId}>
                {candidate.label} ({candidate.packId})
              </option>
            ))}
          </select>{" "}
          <label htmlFor="glossary-query">찾을 글자</label>{" "}
          <input
            id="glossary-query"
            type="search"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            placeholder="종류, 이름표, 이름, 뜻에서 찾습니다"
          />
        </p>
      )}

      {view.kind === "idle" && packs.kind === "loaded" && packs.packs.length > 0 && (
        <p>Pack 을 고르면 그 Pack 의 용어가 나옵니다.</p>
      )}
      {view.kind === "loading" && <p role="status">용어를 불러오는 중입니다…</p>}
      {view.kind === "failed" && <p role="alert">{view.message}</p>}
      {view.kind === "loaded" && <Glossary definition={view.definition} query={query} />}
    </section>
  );
}

function Glossary({ definition, query }: { definition: PackDefinition; query: string }) {
  const session = useContext(SessionContext);
  const terms = termsOf(definition);
  // 앞뒤의 빈칸은 떼고, 대문자와 소문자를 가리지 않는다. 화면에 보이는 네 칸의 글에서 찾는다.
  // 글자를 담는 모양도 하나로 맞춘다 (NFC): 풀어 적은 한글을 붙여 넣어도 같은 글자로 찾는다.
  const plain = (text: string) => text.normalize("NFC").toLowerCase();
  const wanted = plain(query.trim());
  const shown =
    wanted === ""
      ? terms
      : terms.filter((term) => plain([KINDS[term.kind], term.label, term.name, term.meaning].join("\n")).includes(wanted));

  return (
    <div data-testid="glossary" data-pack-id={definition.packId}>
      {/* 정의에는 조회 시점이 없다. 언제 적재한 것인지가 그 자리다: 다시 적재한 뒤의 것인지 알 수 있다. */}
      <p>
        적재한 때{" "}
        <time data-testid="glossary-loaded-at" dateTime={definition.loadedAt}>
          {formatInstant(definition.loadedAt, session?.timeZone)}
        </time>{" "}
        <small>이때 적재한 정의의 용어입니다. Pack 을 다시 적재하면 바뀝니다.</small>
      </p>
      <p>
        <strong>{definition.label}</strong> <code>{definition.packId}</code> · 버전 {definition.packVersion} · 용어{" "}
        <span data-testid="glossary-total">{terms.length}</span>개
        {wanted !== "" && (
          <>
            {" "}
            가운데 <span data-testid="glossary-shown">{shown.length}</span>개가 보입니다
          </>
        )}
      </p>
      <p>
        <small>
          뜻은 Pack 의 정의에 적힌 것 (상위 유형, 표시 이름의 속성, 값의 형식, 관계의 양 끝과 영향 방향)을 문장으로 옮긴
          것입니다. 사람이 쓴 설명글은 Pack 에 적는 자리가 없습니다.
        </small>
      </p>

      {terms.length === 0 && <p>이 Pack 에는 용어가 없습니다.</p>}
      {terms.length > 0 && shown.length === 0 && (
        <p>찾는 글자가 든 용어가 없습니다. 글자를 줄이거나 지우면 다시 보입니다.</p>
      )}
      {shown.length > 0 && (
        <table aria-label="용어">
          <thead>
            <tr>
              <th scope="col">종류</th>
              <th scope="col">이름표</th>
              <th scope="col">이름</th>
              <th scope="col">뜻</th>
            </tr>
          </thead>
          <tbody>
            {shown.map((term) => (
              <tr key={`${term.kind} ${term.name}`} data-kind={term.kind} data-name={term.name}>
                <td>
                  <Badge>{KINDS[term.kind]}</Badge>
                </td>
                <td>{term.label}</td>
                <td>
                  <code>{term.name}</code>
                </td>
                <td>{term.meaning}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </div>
  );
}
