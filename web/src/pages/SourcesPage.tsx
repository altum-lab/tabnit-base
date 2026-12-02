import { type FormEvent, useCallback, useContext, useEffect, useRef, useState } from "react";
import { api, type PackSummary, type Source, type SourceConnectionTest } from "../api/client";
import { CONNECTION_FAILED, messageOf } from "../api/problem";
import { can } from "../roles";
import { SessionContext } from "../session";
import { SourceCollectionRuns } from "./SourceCollectionRuns";
import { formatInstant } from "../time";

// 소스 (카드 C-23, D7 "소스", D2 AD-485, AD-489). 시스템 권한이 있는 사람이 밖의 시스템 (데이터베이스, REST API)에서 읽을
// 것을 등록하고, 연결을 시험하고, 쓰지 않음으로 바꾼다. 서버의 listSources, createSource, updateSource,
// testSourceConnection 을 부른다. 소스에 예약의 간격을 적고 (카드 C-26, D2 AD-499) 수집의 이력을 본다.
//
// 이 화면은 정하지 않는다: 항목의 규칙, 붙을 수 있는지, 왜 붙지 못했는지는 서버가 정하고 화면은 서버의 문구를 그대로 보인다.
// 비밀 값 (비밀번호, 접속 키)을 적는 칸은 없다: 설치 설정에 두고 그 이름만 적는다. 소스를 지우는 단추도 없다.

type Packs = { kind: "loading" } | { kind: "loaded"; packs: PackSummary[] } | { kind: "failed"; message: string };

type View = { kind: "idle" } | { kind: "loading" } | { kind: "loaded"; sources: Source[] } | { kind: "failed"; message: string };

type Kind = Source["kind"];

const KIND_LABEL: Record<Kind, string> = { DATABASE: "데이터베이스", REST_API: "REST API" };

// 읽을 것이 어디에 있는지를 한 줄로 보인다. 서버가 준 항목을 이어 붙일 뿐이다.
function location(source: Source): string {
  return source.kind === "DATABASE"
    ? `${source.host}:${source.port} / ${source.database} / ${source.table}`
    : (source.url ?? "");
}

export function SourcesPage() {
  const session = useContext(SessionContext);
  const allowed = can(session, "SYSTEM");
  const [packs, setPacks] = useState<Packs>({ kind: "loading" });
  const [packId, setPackId] = useState("");
  const [view, setView] = useState<View>({ kind: "idle" });
  const [result, setResult] = useState<{ ok: boolean; message: string } | null>(null);
  const [busy, setBusy] = useState(false);
  // 지금 연결을 시험하고 있는 소스. 길게는 십여 초가 걸린다: 그 줄에 시험하는 중이라고 보인다.
  const [testing, setTesting] = useState<string | null>(null);
  // 가장 나중에 고른 Pack. 앞서 고른 Pack 의 목록이 늦게 와도 화면을 덮지 않게 한다.
  const chosen = useRef("");
  // 소스마다의 마지막 연결 테스트의 결과. 서버에 저장되지 않는다: 이 화면이 열려 있는 동안만 보인다.
  const [tests, setTests] = useState<Record<string, SourceConnectionTest>>({});
  // 등록할 소스.
  const [name, setName] = useState("");
  const [kind, setKind] = useState<Kind>("DATABASE");
  const [host, setHost] = useState("");
  const [port, setPort] = useState("");
  const [database, setDatabase] = useState("");
  const [table, setTable] = useState("");
  const [username, setUsername] = useState("");
  const [url, setUrl] = useState("");
  const [secretName, setSecretName] = useState("");
  // 차례를 정하는 열. 쉼표로 나눠 적는다.
  const [orderColumns, setOrderColumns] = useState("");
  const [inputSourceId, setInputSourceId] = useState("");
  // 예약의 간격 (분). 비우면 예약하지 않는다.
  const [scheduleMinutes, setScheduleMinutes] = useState("");
  // 목록에서 고치고 있는 예약의 간격. 소스마다 적은 글자다. 없으면 서버가 준 값을 보인다.
  const [schedules, setSchedules] = useState<Record<string, string>>({});
  // 수집의 이력을 펴 둔 소스.
  const [opened, setOpened] = useState<string | null>(null);

  useEffect(() => {
    if (!allowed) {
      return;
    }
    void (async () => {
      try {
        const { data, error, response } = await api.GET("/api/v1/packs");
        setPacks(data ? { kind: "loaded", packs: data.packs } : { kind: "failed", message: messageOf(error, response.status) });
      } catch {
        setPacks({ kind: "failed", message: CONNECTION_FAILED });
      }
    })();
  }, [allowed]);

  const load = useCallback(async (pack: string) => {
    chosen.current = pack;
    if (!pack) {
      setView({ kind: "idle" });
      return;
    }
    setView({ kind: "loading" });
    try {
      const { data, error, response } = await api.GET("/api/v1/sources", { params: { query: { packId: pack } } });
      if (chosen.current !== pack) {
        return;
      }
      setView(data ? { kind: "loaded", sources: data.sources } : { kind: "failed", message: messageOf(error, response.status) });
    } catch {
      if (chosen.current === pack) {
        setView({ kind: "failed", message: CONNECTION_FAILED });
      }
    }
  }, []);

  function choose(pack: string) {
    setPackId(pack);
    setInputSourceId("");
    setResult(null);
    setTests({});
    setSchedules({});
    setOpened(null);
    void load(pack);
  }

  async function create(event: FormEvent) {
    event.preventDefault();
    if (busy) {
      return;
    }
    setBusy(true);
    setResult(null);
    try {
      const common = {
        packId,
        name,
        kind,
        secretName: secretName === "" ? null : secretName,
        inputSourceId,
        scheduleMinutes: minutesOf(scheduleMinutes),
      };
      const body =
        kind === "DATABASE"
          ? {
              ...common,
              databaseKind: "POSTGRESQL" as const,
              host,
              // 수가 아닌 것을 적었으면 서버가 포트가 틀렸다고 알린다.
              port: /^\d+$/.test(port) ? Number(port) : null,
              database,
              table,
              username: username === "" ? null : username,
              // 적은 그대로 나눠 보낸다. 이름의 규칙은 서버가 본다.
              orderColumns: orderColumns
                .split(",")
                .map((column) => column.trim())
                .filter((column) => column !== ""),
            }
          : { ...common, url };
      const { data, error, response } = await api.POST("/api/v1/sources", { body });
      if (data) {
        setResult({
          ok: true,
          message: `소스 ${data.name} 을(를) 등록했습니다. 아직 붙어 보지 않았습니다: "연결 테스트"로 확인하세요.`,
        });
        setName("");
        await load(packId);
      } else {
        setResult({ ok: false, message: messageOf(error, response.status) });
      }
    } catch {
      setResult({ ok: false, message: CONNECTION_FAILED });
    } finally {
      setBusy(false);
    }
  }

  // 적은 글자를 보낼 값으로. 비우면 예약하지 않는다 (null). 수가 아닌 것은 서버가 틀렸다고 알리게 0 으로 보낸다.
  function minutesOf(text: string): number | null {
    const trimmed = text.trim();
    if (trimmed === "") {
      return null;
    }
    return /^\d{1,9}$/.test(trimmed) ? Number(trimmed) : 0;
  }

  async function setEnabled(source: Source, enabled: boolean) {
    await update(source, enabled, source.scheduleMinutes, (data) =>
      enabled ? `소스 ${data.name} 을(를) 다시 씁니다.` : `소스 ${data.name} 을(를) 쓰지 않음으로 바꿨습니다.`,
    );
  }

  async function saveSchedule(source: Source) {
    const minutes = minutesOf(schedules[source.id] ?? "");
    const done = await update(source, source.enabled, minutes, (data) =>
      data.scheduleMinutes === null
        ? `소스 ${data.name} 의 예약을 지웠습니다.`
        : `소스 ${data.name} 을(를) ${data.scheduleMinutes}분마다 수집하도록 예약했습니다.`,
    );
    if (done) {
      setSchedules((before) => {
        const { [source.id]: _saved, ...rest } = before;
        return rest;
      });
    }
  }

  async function update(source: Source, enabled: boolean, minutes: number | null, said: (data: Source) => string): Promise<boolean> {
    if (busy) {
      return false;
    }
    setBusy(true);
    setResult(null);
    let done = false;
    try {
      // 고치는 요청은 그 소스의 항목 전부를 싣는다: 본 그대로 보내고 쓰는지와 예약만 바꾼다.
      const { data, error, response } = await api.POST("/api/v1/source-updates", {
        body: {
          id: source.id,
          version: source.version,
          enabled,
          scheduleMinutes: minutes,
          packId: source.packId,
          name: source.name,
          kind: source.kind,
          databaseKind: source.databaseKind,
          host: source.host,
          port: source.port,
          database: source.database,
          table: source.table,
          username: source.username,
          orderColumns: source.orderColumns,
          url: source.url,
          secretName: source.secretName,
          inputSourceId: source.inputSourceId,
        },
      });
      if (data) {
        done = true;
        setResult({ ok: true, message: said(data) });
      } else {
        setResult({ ok: false, message: messageOf(error, response.status) });
      }
      await load(packId);
    } catch {
      setResult({ ok: false, message: CONNECTION_FAILED });
    } finally {
      setBusy(false);
    }
    return done;
  }

  async function test(source: Source) {
    if (busy) {
      return;
    }
    setBusy(true);
    setTesting(source.id);
    setResult(null);
    try {
      const { data, error, response } = await api.POST("/api/v1/source-connection-tests", { body: { id: source.id } });
      if (data) {
        setTests((before) => ({ ...before, [source.id]: data }));
      } else {
        setResult({ ok: false, message: messageOf(error, response.status) });
      }
    } catch {
      setResult({ ok: false, message: CONNECTION_FAILED });
    } finally {
      setTesting(null);
      setBusy(false);
    }
  }

  if (!allowed) {
    return (
      <section aria-labelledby="sources-title">
        <h1 id="sources-title">소스</h1>
        <p role="alert" data-testid="sources-denied">
          이 화면은 시스템 권한이 있는 사람 (시스템 운영자)만 씁니다. 필요하면 사용자를 관리하는 사람에게 역할을 요청하세요.
        </p>
      </section>
    );
  }

  const inputSources = packs.kind === "loaded" ? (packs.packs.find((pack) => pack.packId === packId)?.inputSources ?? []) : [];

  return (
    <section aria-labelledby="sources-title">
      <h1 id="sources-title">소스</h1>
      <p>
        밖의 시스템 (데이터베이스, REST API)에서 읽을 것을 등록하고 연결을 시험합니다. 소스 하나는 읽을 것 하나 (표 또는 주소)와
        그것이 들어갈 입력 자료 하나입니다. 비밀번호와 접속 키는 여기에 적지 않습니다: 서버를 운영하는 사람이 설치 설정에 두고,
        여기에는 그 이름만 적습니다. 소스는 지우지 않습니다: 쓰지 않는 소스는 쓰지 않음으로 바꿉니다.
      </p>

      {packs.kind === "loading" && <p role="status">Pack 의 목록을 불러오는 중입니다…</p>}
      {packs.kind === "failed" && <p role="alert">{packs.message}</p>}
      {packs.kind === "loaded" && packs.packs.length === 0 && <p>적재된 Pack 이 없습니다. Pack 을 적재한 뒤에 소스를 등록합니다.</p>}
      {packs.kind === "loaded" && packs.packs.length > 0 && (
        <p>
          <label htmlFor="sources-pack">Pack</label>{" "}
          {/* 처리하는 동안에는 Pack 을 바꾸지 못한다: 앞의 Pack 에 대한 답이 다른 Pack 의 화면에 뜨지 않게 한다. */}
          <select id="sources-pack" value={packId} disabled={busy} onChange={(event) => choose(event.target.value)}>
            <option value="">고르세요</option>
            {packs.packs.map((candidate) => (
              <option key={candidate.packId} value={candidate.packId}>
                {candidate.label} ({candidate.packId})
              </option>
            ))}
          </select>
        </p>
      )}

      {result && (
        <p role={result.ok ? "status" : "alert"} data-testid="sources-result">
          {result.message}
        </p>
      )}

      {packId && (
        <form onSubmit={create} aria-label="소스 등록">
          <h2>소스 등록</h2>
          <p>
            <label>
              이름 <input name="sourceName" autoComplete="off" value={name} onChange={(event) => setName(event.target.value)} required />
            </label>{" "}
            {/* 고르는 칸은 이름표를 밖에 둔다: 안에 두면 고를 것들의 글자까지 칸의 이름이 된다. */}
            <label htmlFor="source-kind">종류</label>{" "}
            <select id="source-kind" name="sourceKind" value={kind} onChange={(event) => setKind(event.target.value as Kind)}>
              <option value="DATABASE">{KIND_LABEL.DATABASE} (PostgreSQL)</option>
              <option value="REST_API">{KIND_LABEL.REST_API}</option>
            </select>{" "}
            <label htmlFor="source-input">입력 자료</label>{" "}
            <select id="source-input" name="sourceInput" value={inputSourceId} onChange={(event) => setInputSourceId(event.target.value)} required>
              <option value="">고르세요</option>
              {inputSources.map((input) => (
                <option key={input.inputSourceId} value={input.inputSourceId}>
                  {input.inputSourceLabel} ({input.inputSourceId})
                </option>
              ))}
            </select>
          </p>
          {kind === "DATABASE" ? (
            <p>
              <label>
                호스트 <input name="sourceHost" autoComplete="off" autoCapitalize="none" value={host} onChange={(event) => setHost(event.target.value)} required />
              </label>{" "}
              <label>
                포트 <input name="sourcePort" inputMode="numeric" autoComplete="off" size={6} value={port} onChange={(event) => setPort(event.target.value)} required />
              </label>{" "}
              <label>
                데이터베이스 <input name="sourceDatabase" autoComplete="off" autoCapitalize="none" value={database} onChange={(event) => setDatabase(event.target.value)} required />
              </label>{" "}
              <label>
                표 <input name="sourceTable" autoComplete="off" autoCapitalize="none" value={table} onChange={(event) => setTable(event.target.value)} required />
              </label>{" "}
              <label>
                로그인할 이름 <input name="sourceUsername" autoComplete="off" autoCapitalize="none" value={username} onChange={(event) => setUsername(event.target.value)} />
              </label>{" "}
              <label>
                차례를 정하는 열 <input name="sourceOrderColumns" autoComplete="off" autoCapitalize="none" value={orderColumns} onChange={(event) => setOrderColumns(event.target.value)} />
              </label>
            </p>
          ) : (
            <p>
              <label>
                주소 <input name="sourceUrl" autoComplete="off" autoCapitalize="none" size={50} value={url} onChange={(event) => setUrl(event.target.value)} required />
              </label>
            </p>
          )}
          <p>
            <label>
              비밀 값의 이름{" "}
              <input name="sourceSecretName" autoComplete="off" autoCapitalize="characters" value={secretName} onChange={(event) => setSecretName(event.target.value)} />
            </label>{" "}
            <label>
              예약 간격 (분){" "}
              <input name="sourceScheduleMinutes" inputMode="numeric" autoComplete="off" size={7} value={scheduleMinutes} onChange={(event) => setScheduleMinutes(event.target.value)} />
            </label>{" "}
            <button type="submit" disabled={busy}>
              등록
            </button>
            {busy && testing === null && <span role="status"> 처리하는 중입니다…</span>}
          </p>
          <p>
            <small>
              비밀 값의 이름은 영어 대문자, 숫자, 밑줄로 적습니다 (예: ERP_DB). 값은 설치 설정의 환경 변수{" "}
              <code>TABNIT_SOURCE_SECRET_이름</code> 에 두고, 그 값을 보낼 수 있는 곳도 설치 설정에 함께 적습니다: 소스가 붙는
              곳 (종류, http 와 https, 호스트, 포트)이 그것과 다르면 값을 보내지 않습니다. 주소에는 키를 적지 않습니다: 물음표 뒤는 받지 않고, 경로에도 적지 않습니다 (주소는 목록을 보는 모든 사람에게 보입니다). 데이터베이스는 비밀번호, REST API 는 접속 키입니다. 없으면 비워
              둡니다. 등록할 때는 붙어 보지 않습니다. 차례를 정하는 열은 표의 열의 이름을 쉼표로 나눠 적습니다 (보통 기본 키의 열.
              행마다 값이 달라야 합니다): 읽어 올 때 그 값의 글자 코드 순으로 행을 놓습니다. 적지 않으면 등록은 되지만 읽어 오지는
              못합니다. 읽어 오는 것은 변동 감지 화면에서 합니다. 예약 간격을 적으면 쓰는 소스를 그 분마다 서버가 스스로 수집합니다
              (예: 60 은 한 시간마다, 1440 은 하루마다. 비우면 예약하지 않습니다): 데이터베이스의 소스는 앞에 읽은 표와 견줘 바뀐
              행만 변경 묶음으로 넣고, 적용일은 수집이 돈 날입니다. 결과는 목록의 "수집 이력"에 남습니다.
            </small>
          </p>
        </form>
      )}

      {view.kind === "loading" && <p role="status">소스의 목록을 불러오는 중입니다…</p>}
      {view.kind === "failed" && (
        <p role="alert">
          {view.message}{" "}
          <button type="button" onClick={() => void load(packId)}>
            다시 불러오기
          </button>
        </p>
      )}
      {view.kind === "loaded" && view.sources.length === 0 && <p data-testid="sources-empty">이 Pack 에 등록한 소스가 없습니다.</p>}
      {view.kind === "loaded" && view.sources.length > 0 && (
        <table>
          <caption>소스 목록</caption>
          <thead>
            <tr>
              <th scope="col">이름</th>
              <th scope="col">종류</th>
              <th scope="col">읽을 것</th>
              <th scope="col">차례를 정하는 열</th>
              <th scope="col">로그인할 이름</th>
              <th scope="col">비밀 값의 이름</th>
              <th scope="col">입력 자료</th>
              <th scope="col">상태</th>
              <th scope="col">예약</th>
              <th scope="col">등록한 때</th>
              <th scope="col">연결 테스트</th>
              <th scope="col">하는 일</th>
            </tr>
          </thead>
          <tbody>
            {view.sources.map((source) => {
              const tested = tests[source.id];
              const typed = schedules[source.id];
              return [
                <tr key={source.id} data-source-id={source.id} data-source-name={source.name}>
                  <td>{source.name}</td>
                  <td data-testid="source-kind">{KIND_LABEL[source.kind]}</td>
                  <td data-testid="source-location">{location(source)}</td>
                  <td data-testid="source-order">{source.orderColumns.length > 0 ? source.orderColumns.join(", ") : "없음"}</td>
                  <td>{source.username ?? "없음"}</td>
                  <td data-testid="source-secret">{source.secretName ?? "없음"}</td>
                  <td>{source.inputSourceId}</td>
                  <td data-testid="source-enabled">{source.enabled ? "씀" : "쓰지 않음"}</td>
                  <td data-testid="source-schedule" data-minutes={source.scheduleMinutes ?? ""}>
                    {source.scheduleMinutes === null ? "없음" : `${source.scheduleMinutes}분마다`}
                    {source.scheduleMinutes !== null && !source.enabled && <small> (쓰지 않는 소스라 돌지 않습니다)</small>}
                    <br />
                    <input
                      aria-label={`${source.name} 의 예약 간격 (분)`}
                      inputMode="numeric"
                      autoComplete="off"
                      size={7}
                      value={typed ?? (source.scheduleMinutes === null ? "" : String(source.scheduleMinutes))}
                      onChange={(event) => setSchedules((before) => ({ ...before, [source.id]: event.target.value }))}
                    />{" "}
                    <button type="button" disabled={busy || typed === undefined} onClick={() => void saveSchedule(source)}>
                      예약 저장
                    </button>
                  </td>
                  <td>
                    <time dateTime={source.createdAt}>{formatInstant(source.createdAt, session?.timeZone)}</time>
                  </td>
                  <td data-testid="source-test" data-code={testing === source.id ? undefined : tested?.code}>
                    {testing === source.id ? (
                      <span role="status">연결을 시험하는 중입니다…</span>
                    ) : tested ? (
                      <span role={tested.ok ? "status" : "alert"}>{`${tested.ok ? "성공" : "실패"}: ${tested.message}`}</span>
                    ) : (
                      "아직 시험하지 않았습니다"
                    )}
                  </td>
                  <td>
                    <button type="button" disabled={busy} onClick={() => void test(source)}>
                      연결 테스트
                    </button>{" "}
                    {source.enabled ? (
                      <button type="button" disabled={busy} onClick={() => void setEnabled(source, false)}>
                        쓰지 않음으로
                      </button>
                    ) : (
                      <button type="button" disabled={busy} onClick={() => void setEnabled(source, true)}>
                        다시 씀으로
                      </button>
                    )}{" "}
                    <button
                      type="button"
                      aria-expanded={opened === source.id}
                      onClick={() => setOpened((before) => (before === source.id ? null : source.id))}
                    >
                      {opened === source.id ? "수집 이력 접기" : "수집 이력"}
                    </button>
                  </td>
                </tr>,
                opened === source.id && (
                  <tr key={`${source.id}-runs`}>
                    <td colSpan={12}>
                      <SourceCollectionRuns sourceId={source.id} sourceName={source.name} />
                    </td>
                  </tr>
                ),
              ];
            })}
          </tbody>
        </table>
      )}
    </section>
  );
}
