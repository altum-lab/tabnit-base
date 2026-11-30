import { useEffect, useRef, useState } from "react";
import { api, type EditionSubmission, type Source } from "../api/client";
import { CONNECTION_FAILED, messageOf } from "../api/problem";

// 소스에서 읽어 오기 (카드 C-24, C-25, D7 "소스에서 읽어 오기", D2 AD-492, AD-493). 변동 감지 화면에서 고른 입력 자료에 등록된
// 소스 (데이터베이스의 표, REST API 의 주소)가 있으면, 파일을 올리는 대신 그 소스에서 읽어 새 판으로 넣는다. 서버의
// listSources, collectSource 를 부른다.
//
// 이 화면은 정하지 않는다: 무엇을 읽을 수 있는지, 행의 차례, 읽지 못한 까닭은 서버가 정하고 화면은 서버의 문구를 그대로 보인다.
// 읽어 온 결과는 파일을 올린 결과와 같은 모양이라, 부른 쪽이 같은 자리에 보인다.

type View = { kind: "loading" } | { kind: "loaded"; sources: Source[] } | { kind: "failed"; message: string };

export function SourceCollector({
  packId,
  inputSourceId,
  effectiveDate,
  disabled,
  onStart,
  onDone,
  onFailed,
}: {
  packId: string;
  inputSourceId: string;
  effectiveDate: string;
  // 다른 일 (파일 올리기)이 도는 동안에는 읽어 오지 않는다.
  disabled: boolean;
  onStart: () => void;
  onDone: (result: EditionSubmission) => void;
  onFailed: (message: string) => void;
}) {
  const [view, setView] = useState<View>({ kind: "loading" });
  const [collecting, setCollecting] = useState<string | null>(null);
  // 가장 나중에 고른 Pack 의 답만 쓴다.
  const latest = useRef(0);

  useEffect(() => {
    const request = ++latest.current;
    setView({ kind: "loading" });
    void (async () => {
      try {
        const { data, error, response } = await api.GET("/api/v1/sources", { params: { query: { packId } } });
        if (request !== latest.current) {
          return;
        }
        setView(data ? { kind: "loaded", sources: data.sources } : { kind: "failed", message: messageOf(error, response.status) });
      } catch {
        if (request === latest.current) {
          setView({ kind: "failed", message: CONNECTION_FAILED });
        }
      }
    })();
  }, [packId]);

  async function collect(source: Source) {
    if (collecting || disabled || !effectiveDate) {
      return;
    }
    setCollecting(source.id);
    onStart();
    try {
      const { data, error, response } = await api.POST("/api/v1/source-collections", {
        body: { sourceId: source.id, effectiveDate },
      });
      if (data) {
        onDone(data);
      } else {
        onFailed(messageOf(error, response.status));
      }
    } catch {
      onFailed(CONNECTION_FAILED);
    } finally {
      setCollecting(null);
    }
  }

  // 서버가 준 목록에서 이 입력 자료의, 쓰는 소스만 보인다. 순서는 서버가 준 그대로다.
  const sources =
    view.kind === "loaded" ? view.sources.filter((source) => source.inputSourceId === inputSourceId && source.enabled) : [];

  if (view.kind === "loading") {
    return null;
  }
  if (view.kind === "failed") {
    return <p role="alert">소스의 목록을 받지 못했습니다. {view.message}</p>;
  }
  if (sources.length === 0) {
    return null;
  }
  return (
    <div data-testid="source-collector">
      <h2>소스에서 읽어 오기</h2>
      <p>
        이 입력 자료에 등록된 소스입니다. 파일을 올리는 대신 그 표 (데이터베이스)나 주소가 답한 것 (REST API)을 읽어 위의 적용일의
        새 판으로 넣습니다. 결과는 파일을 올린 것과 같습니다.
      </p>
      <ul>
        {sources.map((source) => (
          <li key={source.id} data-source-name={source.name}>
            {source.name} <small>({source.kind === "DATABASE" ? source.table : source.url})</small>{" "}
            <button type="button" disabled={disabled || collecting !== null || !effectiveDate} onClick={() => void collect(source)}>
              읽어 오기
            </button>
            {collecting === source.id && <span role="status"> 읽어 오는 중입니다…</span>}
          </li>
        ))}
      </ul>
      {!effectiveDate && <p>읽어 오려면 위에서 적용일을 정하세요.</p>}
    </div>
  );
}
