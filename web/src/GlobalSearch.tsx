import { useContext, useEffect, useRef, useState } from "react";
import { useNavigate } from "react-router";
import { api, type EntityList, type PackSummary } from "./api/client";
import { CONNECTION_FAILED, messageOf } from "./api/problem";
import { recallPack } from "./lastPack";
import { SessionContext } from "./session";

// 위 띠의 개체 찾기 (카드 D-38, D2 AD-558 의 (2)). 어느 화면에서든 개체를 키와 이름으로 찾아 관계 지도로 간다.
//
// 이 칸은 계산하지 않는다. 후보와 차례, 전체 수는 서버의 searchEntities 가 준 그대로다 (D7 4절 "개체 찾기").
// 찾는 것은 Pack 하나의 개체다: 마지막에 본 Pack 으로 열리고 옆의 칸에서 바꾼다. 조회 시점은 보내지 않는다 (서버가
// 오늘로 정한다): 지난 날짜로 찾으려면 관계 지도 화면의 "개체 찾기"를 쓴다.

// 후보를 몇 개까지 보일지. 더 있으면 전체 수를 함께 알린다.
const SHOWN = 8;

// 글자를 치는 동안 서버를 부르지 않고 잠깐 기다린다.
const WAIT_MS = 250;

type Found =
  | { kind: "idle" }
  | { kind: "loading" }
  | { kind: "loaded"; list: EntityList }
  | { kind: "failed"; message: string };

export function GlobalSearch() {
  const loginId = useContext(SessionContext)?.loginId;
  const navigate = useNavigate();
  const [packs, setPacks] = useState<PackSummary[] | null>(null);
  const [packId, setPackId] = useState("");
  const [text, setText] = useState("");
  const [found, setFound] = useState<Found>({ kind: "idle" });
  // 늦게 온 답이 새 답을 덮지 않게 한다.
  const latest = useRef(0);

  // Pack 의 목록은 이 칸을 쓰려 할 때 (칸에 들어올 때) 한 번 받는다. 화면이 열릴 때마다 받지 않는다: 쓰지 않는 칸이
  // 뒤에서 요청을 보내면, 비밀번호를 바꾸는 것처럼 세션의 번호가 바뀌는 순간에 걸려 로그인이 끝난 것으로 보일 수 있다.
  const asked = useRef(false);
  function loadPacks() {
    if (asked.current) {
      return;
    }
    asked.current = true;
    api
      .GET("/api/v1/packs")
      .then(({ data }) => {
        if (!data) {
          asked.current = false;
          return;
        }
        setPacks(data.packs);
        // 마지막에 본 Pack 으로 연다. 적어 둔 값은 목록에 있을 때만 쓴다. 없으면 고르게 둔다.
        const last = loginId ? recallPack(loginId) : null;
        setPackId((chosen) => chosen || (last && data.packs.some((pack) => pack.packId === last) ? last : ""));
      })
      .catch(() => {
        // 받지 못했으면 다음에 칸에 들어올 때 다시 받는다.
        asked.current = false;
      });
  }

  useEffect(() => {
    const q = text.trim();
    if (!q || !packId) {
      latest.current++;
      setFound({ kind: "idle" });
      return;
    }
    const turn = ++latest.current;
    const timer = window.setTimeout(async () => {
      setFound({ kind: "loading" });
      try {
        const { data, error, response } = await api.GET("/api/v1/entities", {
          params: { query: { packId, q, limit: SHOWN } },
        });
        if (turn !== latest.current) {
          return;
        }
        setFound(data ? { kind: "loaded", list: data } : { kind: "failed", message: messageOf(error, response.status) });
      } catch {
        if (turn === latest.current) {
          setFound({ kind: "failed", message: CONNECTION_FAILED });
        }
      }
    }, WAIT_MS);
    return () => window.clearTimeout(timer);
  }, [text, packId]);

  function pick(entityId: string) {
    latest.current++;
    setText("");
    setFound({ kind: "idle" });
    navigate(`/relations?entityId=${encodeURIComponent(entityId)}`);
  }

  return (
    <form
      role="search"
      aria-label="개체 찾기"
      className="global-search"
      onFocus={loadPacks}
      onSubmit={(event) => event.preventDefault()}
    >
      <select aria-label="찾을 곳" value={packId} onChange={(event) => setPackId(event.target.value)}>
        <option value="">Pack 고르기</option>
        {(packs ?? []).map((pack) => (
          <option key={pack.packId} value={pack.packId}>
            {pack.label} ({pack.packId})
          </option>
        ))}
      </select>
      <input
        type="search"
        aria-label="개체 찾기"
        placeholder="개체 찾기: 키, 이름"
        value={text}
        maxLength={200}
        onChange={(event) => setText(event.target.value)}
      />
      {text.trim() && !packId && <p role="status">찾을 Pack 을 왼쪽 칸에서 먼저 고르세요.</p>}
      {found.kind === "failed" && <p role="alert">{found.message}</p>}
      {found.kind === "loaded" && found.list.entities.length === 0 && (
        <p role="status" data-testid="global-search-empty">
          맞는 개체가 없습니다. 키나 이름의 일부를 다시 적어 보세요.
        </p>
      )}
      {found.kind === "loaded" && found.list.entities.length > 0 && (
        <div className="global-search-found">
          <ul role="listbox" aria-label="찾은 개체">
            {found.list.entities.map((entity) => (
              <li key={entity.entityId} role="option" aria-selected={false} data-entity-id={entity.entityId}>
                <button type="button" onClick={() => pick(entity.entityId)}>
                  {entity.displayName ?? entity.entityKey}{" "}
                  <small>
                    ({entity.entityTypeLabel} {entity.entityKey})
                  </small>
                </button>
              </li>
            ))}
          </ul>
          <p data-testid="global-search-total">
            전체 {found.list.total}건
            {found.list.total > found.list.entities.length &&
              ` 가운데 앞의 ${found.list.entities.length}건입니다. 더 보려면 검색어를 더 적거나 관계 지도의 "개체 찾기"를 쓰세요.`}
          </p>
        </div>
      )}
    </form>
  );
}
