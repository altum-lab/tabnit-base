import type { components } from "../api/schema";
import { Badge, type Tone } from "../Badge";

// 수집 하나의 결과를 사람이 읽을 말로 적는다 (카드 D-35). 변동 감지 화면의 "지금 돌리기"와 소스 화면의 수집 이력이 함께 쓴다.
//
// 결과 (outcome)와 까닭의 코드 (reasonCode)는 서버가 준 값이다. 서버는 수집의 이력에 까닭을 코드로만 남긴다 (밖의 시스템의
// 문구를 싣지 않는다: D7 "수집의 예약과 증분"). 그래서 코드마다 무엇이 일어났고 무엇을 하면 되는지를 여기에 적어 둔다.
// 여기에 없는 코드는 코드를 그대로 보이고, 까닭을 글로 볼 수 있는 곳을 알린다. 코드는 늘 함께 보인다: 서버를 운영하는
// 사람에게 그대로 전할 수 있다.

type Run = components["schemas"]["SourceCollectionRun"];

export const OUTCOME_LABEL: Record<Run["outcome"], string> = {
  ACCEPTED: "판이 생김",
  UNCHANGED: "바뀐 것 없음",
  REJECTED: "판으로 받아들이지 않음",
  FAILED: "읽어 오지 못함",
  SKIPPED: "다른 수집이 돌고 있어 건너뜀",
};

const OUTCOME_TONE: Record<Run["outcome"], Tone> = {
  ACCEPTED: "ok",
  UNCHANGED: "neutral",
  REJECTED: "hot",
  FAILED: "hot",
  SKIPPED: "warn",
};

const SMALLER = "행이나 열을 줄인 뷰를 소스로 등록하세요.";
const ASK_OPERATOR = "서버를 운영하는 사람에게";

const REASONS: Record<string, string> = {
  COLLECTION_TIMEOUT: `제한 시간 안에 다 읽지 못했습니다. 표나 뷰가 느리거나 큽니다: 더 작은 표나 뷰를 소스로 등록하거나, ${ASK_OPERATOR} 읽어 오기의 제한 시간을 확인해 달라고 하세요.`,
  COLLECTION_UNREACHABLE: "그 시스템에 닿지 못했습니다. 주소와 포트, 방화벽을 확인하고 소스 화면에서 연결을 시험하세요.",
  COLLECTION_FAILED: "읽는 도중에 실패했습니다. 소스 화면에서 연결을 시험해 까닭을 확인하세요.",
  COLLECTION_SECRET_INVALID: `접속 정보 (비밀번호나 접속 키)가 없거나 맞지 않습니다. ${ASK_OPERATOR} 설치 설정의 접속 정보를 확인해 달라고 하세요.`,
  COLLECTION_TOO_LARGE: `한 번에 읽는 크기의 한도를 넘습니다. ${SMALLER}`,
  COLLECTION_TOO_MANY_ROWS: `한 번에 읽는 행의 한도를 넘습니다. ${SMALLER}`,
  COLLECTION_UNSUPPORTED_TABLE: "표의 열을 읽을 수 없습니다 (열이 너무 많거나, 이름이 없거나, 이름이 겹칩니다). 필요한 열만 고른 뷰를 소스로 등록하세요.",
  COLLECTION_ORDER_COLUMN_NOT_FOUND: "차례를 정하는 열이 표에 없습니다. 소스 화면에서 차례를 정하는 열을 표의 열 이름 그대로 고치세요.",
  COLLECTION_ORDER_COLUMNS_MISSING: "차례를 정하는 열이 적혀 있지 않습니다. 소스 화면에서 차례를 정하는 열을 적으세요.",
  COLLECTION_DUPLICATE_ORDER_KEY: "차례를 정하는 열의 값이 같은 행이 있습니다. 행마다 값이 다른 열을 차례를 정하는 열로 적으세요.",
  COLLECTION_INVALID_SOURCE: "소스에 적힌 내용으로는 읽을 수 없습니다. 소스 화면에서 내용을 확인하고 고치세요.",
  COLLECTION_UNSUPPORTED_SOURCE_KIND: "이 종류의 소스는 읽어 오지 못합니다. 소스 화면에서 종류를 확인하세요.",
  COLLECTION_BUSY: "다른 읽어 오기가 돌고 있었습니다. 잠시 뒤에 다시 돌리세요 (예약한 수집은 다음 때에 다시 돕니다).",
  COLLECTION_ERROR: `서버에서 처리하지 못했습니다. 다시 돌려도 같으면 ${ASK_OPERATOR} 이 코드와 수집한 때를 알리세요.`,
  PACK_NOT_FOUND: "그 Pack 이 적재되어 있지 않습니다. Pack 을 적재한 뒤 다시 돌리세요.",
  INPUT_SOURCE_NOT_FOUND: "소스에 적힌 입력 자료가 지금의 Pack 에 없습니다. 소스 화면에서 입력 자료를 고치세요.",
  SOURCE_FORMAT_MISMATCH: "입력 자료의 매핑이 이 소스의 형식을 받지 않습니다 (데이터베이스의 소스는 CSV, REST API 의 소스는 JSON 입니다). 매핑의 형식이 맞는 입력 자료로 소스를 고치세요.",
  LAST_TABLE_NOT_KEPT: "판은 들어갔지만 읽어 넣은 표를 보관하지 못했습니다. 다음 수집이 같은 행을 다시 담아 맞춥니다: 따로 할 일은 없습니다.",
};

function reasonText(outcome: Run["outcome"], code: string): string {
  const known = REASONS[code];
  if (known) {
    return known;
  }
  return outcome === "REJECTED"
    ? '읽어 온 것을 판으로 받아들이지 않았습니다. 같은 자료를 변동 감지 화면에서 "올리지 않고 돌려 보기"로 넣어 보면 까닭이 글로 나옵니다.'
    : `까닭을 이 화면이 풀어 적지 못하는 코드입니다. ${ASK_OPERATOR} 이 코드와 수집한 때를 알리세요.`;
}

// 결과의 배지와, 까닭이 있으면 그 글과 코드.
export function CollectionOutcome({ run }: { run: Pick<Run, "outcome" | "reasonCode"> }) {
  return (
    <>
      <Badge tone={OUTCOME_TONE[run.outcome]}>{OUTCOME_LABEL[run.outcome] ?? run.outcome}</Badge>
      {run.reasonCode !== null && (
        <>
          {" "}
          <span data-testid="run-reason">
            {reasonText(run.outcome, run.reasonCode)}{" "}
            <small>
              (<code>{run.reasonCode}</code>)
            </small>
          </span>
        </>
      )}
    </>
  );
}
