import { useEffect, useRef, useState } from "react";
import { api, type EditionSubmission, type Source } from "../api/client";
import { CONNECTION_FAILED, messageOf } from "../api/problem";
import type { components } from "../api/schema";
import { CollectionOutcome } from "./CollectionOutcome";
import { WEEKDAYS, scheduleText } from "./scheduleText";

type CollectionRun = components["schemas"]["SourceCollectionRun"];

// 소스에서 읽어 오기 (카드 C-24, C-25, D7 "소스에서 읽어 오기", D2 AD-492, AD-493). 변동 감지 화면에서 고른 입력 자료에 등록된
// 소스 (데이터베이스의 표, REST API 의 주소)가 있으면, 파일을 올리는 대신 그 소스에서 읽어 새 판으로 넣는다. 서버의
// listSources, collectSource 를 부른다. 그 소스를 정한 간격마다 서버가 스스로 수집하도록 예약한다 (카드 C-26, D2 AD-499.
// 서버의 scheduleSource): 예약은 사람의 요청 없이 판을 넣게 하는 것이라 판 올리기 권한의 일이다.
//
// 이 화면은 정하지 않는다: 무엇을 읽을 수 있는지, 행의 차례, 읽지 못한 까닭은 서버가 정하고 화면은 서버의 문구를 그대로 보인다.
// 읽어 온 결과는 파일을 올린 결과와 같은 모양이라, 부른 쪽이 같은 자리에 보인다.

type ScheduleKind = NonNullable<Source["scheduleKind"]>;

// 수가 아니면 서버가 틀렸다고 알리게 범위 밖의 값으로 보낸다.
function numberOr(text: string | undefined, otherwise: number): number {
  return text !== undefined && /^\d{1,2}$/.test(text.trim()) ? Number(text.trim()) : otherwise;
}

type View = { kind: "loading" } | { kind: "loaded"; sources: Source[] } | { kind: "failed"; message: string };

export function SourceCollector({
  packId,
  inputSourceId,
  effectiveDate,
  disabled,
  onStart,
  onDone,
  onFailed,
  onRan,
}: {
  packId: string;
  inputSourceId: string;
  effectiveDate: string;
  // 다른 일 (파일 올리기)이 도는 동안에는 읽어 오지 않는다.
  disabled: boolean;
  onStart: () => void;
  onDone: (result: EditionSubmission) => void;
  onFailed: (message: string) => void;
  // 지금 돌린 수집이 끝났다 (카드 D-35). 판이 생겼을 수 있으니 부르는 쪽이 목록을 다시 받는다.
  onRan: () => void;
}) {
  const [view, setView] = useState<View>({ kind: "loading" });
  const [collecting, setCollecting] = useState<string | null>(null);
  // 소스마다 적고 있는 예약의 간격 (분). 없으면 서버가 준 값을 보인다.
  const [typed, setTyped] = useState<Record<string, string>>({});
  // 소스마다 고르고 있는 예약의 방식과 그 때 (카드 C-36, D2 AD-561). 없으면 서버가 준 값을 보인다.
  const [kinds, setKinds] = useState<Record<string, ScheduleKind>>({});
  const [times, setTimes] = useState<Record<string, string>>({});
  const [weekdays, setWeekdays] = useState<Record<string, string>>({});
  const [minuteOf, setMinuteOf] = useState<Record<string, string>>({});
  const [scheduling, setScheduling] = useState<string | null>(null);
  const [scheduled, setScheduled] = useState<{ sourceId: string; ok: boolean; message: string } | null>(null);
  // 지금 돌리고 있는 소스와, 마지막으로 돌린 결과 (서버가 준 수집의 기록이나, 돌리지 못한 까닭의 문구).
  const [running, setRunning] = useState<string | null>(null);
  const [ran, setRan] = useState<{ sourceId: string; run?: CollectionRun; message?: string } | null>(null);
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

  // 예약을 기다리지 않고 지금 한 번 돌린다 (서버의 runSourceCollection). 적용일은 받지 않는다: 수집이 돈 날이다.
  // 읽어 오지 못했거나 받아들여지지 않은 것도 수집의 결과로 온다 (200): 결과의 칸에 그대로 보인다.
  async function runNow(source: Source) {
    if (running || collecting || disabled) {
      return;
    }
    setRunning(source.id);
    setRan(null);
    try {
      const { data, error, response } = await api.POST("/api/v1/source-collection-runs", { body: { sourceId: source.id } });
      if (data) {
        setRan({ sourceId: source.id, run: data });
        onRan();
      } else {
        setRan({ sourceId: source.id, message: messageOf(error, response.status) });
      }
    } catch {
      setRan({ sourceId: source.id, message: CONNECTION_FAILED });
    } finally {
      setRunning(null);
    }
  }

  async function schedule(source: Source) {
    if (scheduling) {
      return;
    }
    const kind = kindOf(source);
    const text = (typed[source.id] ?? (source.scheduleMinutes === null ? "" : String(source.scheduleMinutes))).trim();
    // 간격: 비우면 예약을 지운다. 수가 아닌 것은 서버가 틀렸다고 알리게 0 으로 보낸다.
    const scheduleMinutes = text === "" ? null : /^\d{1,9}$/.test(text) ? Number(text) : 0;
    // 달력의 때: 적은 그대로 보낸다. 틀린 값 (빈 시각, 범위 밖의 분)은 서버가 알린다.
    const [hourText, minuteText] = timeOf(source).split(":");
    const body =
      kind === "INTERVAL"
        ? { sourceId: source.id, version: source.version, scheduleMinutes }
        : kind === "HOURLY"
          ? { sourceId: source.id, version: source.version, scheduleKind: kind, scheduleMinute: numberOr(minuteTextOf(source), -1) }
          : {
              sourceId: source.id,
              version: source.version,
              scheduleKind: kind,
              scheduleHour: numberOr(hourText, -1),
              scheduleMinute: numberOr(minuteText, -1),
              ...(kind === "WEEKLY" ? { scheduleWeekday: Number(weekdayOf(source)) } : {}),
            };
    setScheduling(source.id);
    setScheduled(null);
    try {
      const { data, error, response } = await api.POST("/api/v1/source-schedules", {
        // 본 소스의 버전을 함께 보낸다: 본 뒤에 소스가 달라졌으면 서버가 거부한다 (D2 AD-503).
        body,
      });
      if (data) {
        // 서버가 준 소스로 바꿔 둔다.
        setView((before) =>
          before.kind === "loaded" ? { kind: "loaded", sources: before.sources.map((one) => (one.id === data.id ? data : one)) } : before,
        );
        for (const clear of [setTyped, setTimes, setWeekdays, setMinuteOf]) {
          clear((before) => {
            const { [source.id]: _saved, ...rest } = before;
            return rest;
          });
        }
        setKinds((before) => {
          const { [source.id]: _saved, ...rest } = before;
          return rest;
        });
        setScheduled({
          sourceId: source.id,
          ok: true,
          message:
            data.scheduleKind === null
              ? "예약을 지웠습니다."
              : data.scheduleKind === "INTERVAL"
                ? `${data.scheduleMinutes}분마다 수집하도록 예약했습니다. 바뀐 행만 들어오고, 적용일은 수집이 돈 날입니다.`
                : `${scheduleText(data)}에 수집하도록 예약했습니다. 지금부터 오는 첫 때에 돕니다. 바뀐 행만 들어오고, 적용일은 수집이 돈 날입니다.`,
        });
      } else {
        setScheduled({ sourceId: source.id, ok: false, message: messageOf(error, response.status) });
      }
    } catch {
      setScheduled({ sourceId: source.id, ok: false, message: CONNECTION_FAILED });
    } finally {
      setScheduling(null);
    }
  }

  // 고르고 있는 값이 없으면 서버가 준 예약의 것을 보인다.
  function kindOf(source: Source): ScheduleKind {
    return kinds[source.id] ?? source.scheduleKind ?? "INTERVAL";
  }
  function timeOf(source: Source): string {
    return (
      times[source.id] ??
      (source.scheduleHour === null
        ? ""
        : `${String(source.scheduleHour).padStart(2, "0")}:${String(source.scheduleMinute ?? 0).padStart(2, "0")}`)
    );
  }
  function weekdayOf(source: Source): string {
    return weekdays[source.id] ?? String(source.scheduleWeekday ?? 1);
  }
  function minuteTextOf(source: Source): string {
    return minuteOf[source.id] ?? (source.scheduleKind === "HOURLY" ? String(source.scheduleMinute ?? 0) : "0");
  }
  function edited(source: Source): boolean {
    return (
      typed[source.id] !== undefined ||
      kinds[source.id] !== undefined ||
      times[source.id] !== undefined ||
      weekdays[source.id] !== undefined ||
      minuteOf[source.id] !== undefined
    );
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
            {collecting === source.id && <span role="status"> 읽어 오는 중입니다…</span>}{" "}
            <button type="button" disabled={disabled || collecting !== null || running !== null} onClick={() => void runNow(source)}>
              지금 돌리기
            </button>
            {running === source.id && <span role="status"> 수집을 돌리는 중입니다…</span>}
            {ran?.sourceId === source.id && ran.message !== undefined && (
              <span role="alert" data-testid="collector-run-result">
                {" "}
                {ran.message}
              </span>
            )}
            {ran?.sourceId === source.id && ran.run !== undefined && (
              <span role="status" data-testid="collector-run-result">
                {" "}
                <CollectionOutcome run={ran.run} />
                {ran.run.rowCount !== null && (
                  <>
                    {" "}
                    읽은 행 {ran.run.rowCount}
                    {ran.run.incrementCount !== null && `, 넣은 행 ${ran.run.incrementCount}`}
                    {ran.run.changeCount !== null && `, 생긴 변동 ${ran.run.changeCount}`}
                    {ran.run.deferredCount !== null && ran.run.deferredCount > 0 && `, 다음 날로 미룬 행 ${ran.run.deferredCount}`}
                  </>
                )}
              </span>
            )}
            <br />
            <span data-testid="collector-schedule" data-minutes={source.scheduleMinutes ?? ""} data-kind={source.scheduleKind ?? ""}>
              예약: {source.scheduleKind === null ? "없음" : `${scheduleText(source)} (예약한 사람: ${source.scheduledBy})`}
            </span>{" "}
            <select
              aria-label={`${source.name} 의 예약 방식`}
              value={kindOf(source)}
              onChange={(event) => setKinds((before) => ({ ...before, [source.id]: event.target.value as ScheduleKind }))}
            >
              <option value="INTERVAL">몇 분마다</option>
              <option value="HOURLY">매시</option>
              <option value="DAILY">매일</option>
              <option value="WEEKLY">매주</option>
            </select>{" "}
            {kindOf(source) === "INTERVAL" && (
              <input
                aria-label={`${source.name} 의 예약 간격 (분)`}
                inputMode="numeric"
                autoComplete="off"
                size={7}
                value={typed[source.id] ?? (source.scheduleMinutes === null ? "" : String(source.scheduleMinutes))}
                onChange={(event) => setTyped((before) => ({ ...before, [source.id]: event.target.value }))}
              />
            )}
            {kindOf(source) === "HOURLY" && (
              <>
                <input
                  aria-label={`${source.name} 의 예약 분`}
                  inputMode="numeric"
                  autoComplete="off"
                  size={3}
                  value={minuteTextOf(source)}
                  onChange={(event) => setMinuteOf((before) => ({ ...before, [source.id]: event.target.value }))}
                />{" "}
                분
              </>
            )}
            {kindOf(source) === "WEEKLY" && (
              <>
                <select
                  aria-label={`${source.name} 의 예약 요일`}
                  value={weekdayOf(source)}
                  onChange={(event) => setWeekdays((before) => ({ ...before, [source.id]: event.target.value }))}
                >
                  {WEEKDAYS.map((name, index) => (
                    <option key={name} value={index + 1}>
                      {name}
                    </option>
                  ))}
                </select>{" "}
              </>
            )}
            {(kindOf(source) === "DAILY" || kindOf(source) === "WEEKLY") && (
              <input
                type="time"
                aria-label={`${source.name} 의 예약 시각`}
                value={timeOf(source)}
                onChange={(event) => setTimes((before) => ({ ...before, [source.id]: event.target.value }))}
              />
            )}{" "}
            <button type="button" disabled={scheduling !== null || !edited(source)} onClick={() => void schedule(source)}>
              예약 저장
            </button>
            {scheduled?.sourceId === source.id && (
              <span role={scheduled.ok ? "status" : "alert"} data-testid="collector-schedule-result">
                {" "}
                {scheduled.message}
              </span>
            )}
          </li>
        ))}
      </ul>
      {!effectiveDate && <p>읽어 오려면 위에서 적용일을 정하세요. 지금 돌리기는 적용일을 받지 않습니다: 수집이 돈 날이 적용일입니다.</p>}
      <p>
        <small>
          <strong>지금 돌리기</strong>는 예약을 기다리지 않고 같은 수집을 한 번 돌립니다 (앞에 읽어 넣은 표와 견줘 바뀐 행만
          넣습니다). 예약 간격 (분)을 적어 저장하면 서버가 그 간격마다 이 소스를 스스로 수집합니다 (예: 60 은 한 시간마다, 1440 은 하루마다.
          비우고 저장하면 예약을 지웁니다). 예약 방식을 매시, 매일, 매주로 고르면 정한 때에 수집합니다 (예: 매일 02:00, 매주
          월요일 06:00. 때는 서버의 설치 시간대의 것이고, 저장한 뒤에 오는 첫 때부터 돕니다). 데이터베이스의 소스는 앞에 읽어 넣은 표와 견줘 바뀐 행만 넣습니다. 그 날 이미 넣은
          행이 다시 바뀌면 다음 날의 수집에 들어갑니다. 결과는 소스 화면의 "수집 이력"에 남습니다.
        </small>
      </p>
    </div>
  );
}
