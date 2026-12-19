import { useEffect, useState } from "react";
import { announceFocus } from "../Assistant";
import { api } from "../api/client";
import type { components } from "../api/schema";
import { CONNECTION_FAILED, messageOf } from "../api/problem";
import { Badge } from "../Badge";

// 데이터 계약 화면 (카드 I-12, D7 9절 "데이터 계약", D2 AD-578, AD-580). 제품의 API 규격의 주소를 보이고 파일을 내려 주며,
// 올린 규격과 견준 판정을 보인다. 서버의 getApiContract, compareApiContract (docs/api/openapi.yaml) 의 값을 그대로 보인다.
//
// 이 화면은 계산하지 않는다.
// - 규격을 읽거나 견주지 않는다: 판정 (통과, 경고), 바뀐 것, 영향 (화면, Pack)과 그 차례와 수는 서버가 준 것이다.
// - 문구도 서버가 준 것이다. 화면은 종류에 이름을 붙일 뿐이다.
// - 저장하지 않는다: 판정은 감사 기록에 남는다고 알린다.

type Contract = components["schemas"]["ApiContract"];
type Comparison = components["schemas"]["ApiContractComparison"];

type Overview = { kind: "loading" } | { kind: "loaded"; contract: Contract } | { kind: "failed"; message: string };
type Result = { kind: "idle" } | { kind: "running" } | { kind: "done"; comparison: Comparison } | { kind: "failed"; message: string };

export function ContractPage() {
  const [overview, setOverview] = useState<Overview>({ kind: "loading" });
  const [after, setAfter] = useState<File | null>(null);
  const [before, setBefore] = useState<File | null>(null);
  const [result, setResult] = useState<Result>({ kind: "idle" });

  useEffect(() => {
    let current = true;
    api
      .GET("/api/v1/api-contract")
      .then(({ data, error, response }) => {
        if (current) {
          setOverview(data ? { kind: "loaded", contract: data } : { kind: "failed", message: messageOf(error, response.status) });
        }
      })
      .catch(() => {
        if (current) {
          setOverview({ kind: "failed", message: CONNECTION_FAILED });
        }
      });
    return () => {
      current = false;
    };
  }, []);

  async function compare() {
    if (!after) {
      return;
    }
    setResult({ kind: "running" });
    // 앞의 견준 결과는 이제 "이 견준 결과"가 아니다.
    announceFocus(null);
    try {
      const { data, error, response } = await api.POST("/api/v1/api-contract-comparisons", {
        // 규격은 파일을 글자로 적는다 (형식: binary). 실제로 보내는 것은 아래에서 만드는 폼이다.
        body: before ? { after: after.name, before: before.name } : { after: after.name },
        bodySerializer() {
          const form = new FormData();
          form.append("after", after);
          if (before) {
            form.append("before", before);
          }
          return form;
        },
      });
      setResult(data ? { kind: "done", comparison: data } : { kind: "failed", message: messageOf(error, response.status) });
      // AI 도우미를 켠 서버는 결과의 번호를 준다: 그것이 AI 도우미의 "이 견준 결과"다 (서버가 30분 동안 기억한다).
      announceFocus(data?.comparisonId ?? null);
    } catch {
      setResult({ kind: "failed", message: CONNECTION_FAILED });
    }
  }

  return (
    <section aria-labelledby="contract-title">
      <h1 id="contract-title">데이터 계약</h1>
      <p>
        제품의 API 규격 (OpenAPI)과, 바꾸려는 규격이 부르던 쪽과 호환되는지의 판정입니다. 필드나 주소를 더한 것은 통과이고, 빼거나
        형식을 바꾸거나 요청에 필수 항목을 더한 것은 경고와 영향 목록이 나옵니다. <strong>데이터베이스에 저장하지 않습니다</strong>: 판정은 감사
        기록에 남습니다.
      </p>

      <h2>제품의 규격</h2>
      {overview.kind === "loading" && <p role="status">규격을 읽는 중입니다…</p>}
      {overview.kind === "failed" && <p role="alert">{overview.message}</p>}
      {overview.kind === "loaded" && (
        <>
          <p data-testid="contract-overview">
            버전 <strong>{overview.contract.version ?? "(적히지 않음)"}</strong>, 주소 {overview.contract.operationCount}개.{" "}
            <a href="/api/v1/api-contract-file" download>
              규격의 파일 내려받기
            </a>
          </p>
          <details>
            <summary>주소의 목록 보기</summary>
            <table aria-label="규격의 주소">
              <thead>
                <tr>
                  <th scope="col">메서드</th>
                  <th scope="col">경로</th>
                  <th scope="col">이름</th>
                  <th scope="col">하는 일</th>
                </tr>
              </thead>
              <tbody>
                {overview.contract.operations.map((operation) => (
                  <tr key={`${operation.method} ${operation.path}`}>
                    <td>{operation.method}</td>
                    <td>
                      <code>{operation.path}</code>
                    </td>
                    <td>{operation.operationId}</td>
                    <td>{operation.summary}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </details>
        </>
      )}

      <h2>규격 견주기</h2>
      <p>
        <label>
          새 규격 (뒤의 판){" "}
          <input
            type="file"
            aria-label="새 규격"
            accept=".yaml,.yml,.json"
            onChange={(event) => setAfter(event.target.files?.[0] ?? null)}
          />
        </label>
      </p>
      <p>
        <label>
          앞의 판 (비우면 제품의 규격과 견줍니다){" "}
          <input
            type="file"
            aria-label="앞의 판"
            accept=".yaml,.yml,.json"
            onChange={(event) => setBefore(event.target.files?.[0] ?? null)}
          />
        </label>
      </p>
      <p>
        <button type="button" disabled={after === null || result.kind === "running"} onClick={() => void compare()}>
          견주기
        </button>
      </p>
      {result.kind === "running" && <p role="status">견주는 중입니다…</p>}
      {result.kind === "failed" && <p role="alert">{result.message}</p>}
      {result.kind === "done" && <Compared comparison={result.comparison} />}
    </section>
  );
}

function Compared({ comparison }: { comparison: Comparison }) {
  const warning = comparison.verdict === "WARNING";
  return (
    <section aria-label="견준 결과" data-verdict={comparison.verdict}>
      <p role={warning ? "alert" : "status"} data-testid="contract-verdict">
        <Badge tone={warning ? "warn" : "ok"}>{warning ? "경고" : "통과"}</Badge>{" "}
        {comparison.comparedWith === "PRODUCT" ? "제품의 규격" : "올린 앞의 판"} (버전 {comparison.beforeVersion ?? "없음"})과 새 규격
        (버전 {comparison.afterVersion ?? "없음"})을 견줬습니다. 바뀐 것 {comparison.changeCount}, 그 가운데 부르던 쪽이 깨질 수 있는
        것 {comparison.breakingCount}.
      </p>
      {comparison.changes.length > 0 && (
        <table aria-label="바뀐 것">
          <thead>
            <tr>
              <th scope="col">판정</th>
              <th scope="col">주소</th>
              <th scope="col">필드</th>
              <th scope="col">무엇이 바뀌었나</th>
            </tr>
          </thead>
          <tbody>
            {comparison.changes.map((change) => (
              <tr
                key={`${change.method} ${change.path} ${change.field ?? ""} ${change.kind}`}
                data-kind={change.kind}
                data-breaking={change.breaking}
              >
                <td>{change.breaking ? "경고" : "통과"}</td>
                <td>
                  <code>
                    {change.method} {change.path}
                  </code>
                </td>
                <td>{change.field}</td>
                <td>{change.message}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      {warning && (
        <>
          <h3>영향: 화면</h3>
          {comparison.comparedWith !== "PRODUCT" ? (
            <p data-testid="contract-screens-skipped">올린 두 규격을 견줬습니다: 제품의 화면이 부르는 주소가 아니라 화면은 꼽지 않습니다.</p>
          ) : comparison.screens.length === 0 ? (
            <p data-testid="contract-screens-none">깨질 수 있는 주소를 부르는 화면이 없습니다.</p>
          ) : (
            <ul aria-label="영향을 받는 화면">
              {comparison.screens.map((screen) => (
                <li key={screen.label} data-screen={screen.path ?? ""}>
                  <strong>{screen.label}</strong>:{" "}
                  {screen.operations.map((operation) => `${operation.method} ${operation.path}`).join(", ")}
                </li>
              ))}
            </ul>
          )}
          <p>
            <small>화면은 그 주소를 부르는지로 꼽습니다. 그 화면이 빠진 필드를 실제로 읽는지까지는 보지 않습니다.</small>
          </p>
          <h3>영향: Pack</h3>
          {comparison.packs.length === 0 ? (
            <p data-testid="contract-packs-none">빠지거나 형식이 바뀐 필드를 열로 읽는 적재된 Pack 의 매핑이 없습니다.</p>
          ) : (
            <table aria-label="영향을 받는 Pack">
              <thead>
                <tr>
                  <th scope="col">Pack</th>
                  <th scope="col">입력 자료</th>
                  <th scope="col">주소와 필드</th>
                  <th scope="col">읽는 속성과 관계</th>
                  <th scope="col">어떻게 꼽았나</th>
                </tr>
              </thead>
              <tbody>
                {comparison.packs.map((pack) => (
                  <tr key={`${pack.packId} ${pack.inputSourceId} ${pack.method} ${pack.path} ${pack.field ?? ""}`} data-pack-id={pack.packId}>
                    <td>{pack.packId}</td>
                    <td>{pack.inputSourceLabel}</td>
                    <td>
                      {pack.operationId ?? `${pack.method} ${pack.path}`} {pack.field}
                    </td>
                    <td>{[...pack.attributes, ...pack.relationTypes].join(", ")}</td>
                    <td>
                      {pack.declared
                        ? "이 입력 자료가 이 주소에서 온다고 Pack 이 적었습니다."
                        : "열의 이름이 필드의 이름과 같습니다 (이름이 우연히 같은 것일 수 있습니다)."}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </>
      )}
    </section>
  );
}
