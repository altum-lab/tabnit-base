import { type FormEvent, useCallback, useContext, useEffect, useRef, useState } from "react";
import { api, type BackupList } from "../api/client";
import type { components } from "../api/schema";
import { CONNECTION_FAILED, messageOf } from "../api/problem";
import { can } from "../roles";
import { SessionContext } from "../session";
import { formatInstant } from "../time";

// 백업 화면 (카드 E-36, D7 9절 "화면의 백업과 복원", D2 AD-564). 서버의 listBackups, createBackup, downloadBackupFile,
// uploadBackupSummary, uploadBackupFile, restoreBackup (docs/api/openapi.yaml) 을 부른다.
//
// 이 화면은 계산하지 않는다.
// - 줄과 차례, 표와 행의 수, 지문, 복원을 청할 수 있는지는 서버가 준 것이다. 파일을 열어 보거나 다시 세지 않는다.
// - 복원해도 되는지 (지문, 행의 수, 제약, 이 버전으로 뜨는지)는 서버가 본다. 화면은 확인으로 파일의 이름을 받아 넘긴다.
// - 시스템 권한이 없으면 서버에 묻지 않고 볼 수 없다고 알린다 (서버도 403 으로 거부한다).

type View = { kind: "loading" } | { kind: "loaded"; list: BackupList } | { kind: "failed"; message: string };

type Done = { ok: boolean; message: string } | null;

const PROBLEM_LABEL: Record<string, string> = {
  SUMMARY_MISSING: "곁의 .summary 파일이 없어 복원할 수 없습니다",
  SUMMARY_INVALID: "곁의 .summary 파일의 꼴이 틀려 복원할 수 없습니다",
  NOT_READABLE: "서버가 이 파일을 읽을 권한이 없습니다 (서버에서 bash install.sh 를 한 번 실행하면 고칩니다)",
  ORIGINALS_INCOMPLETE: "곁의 문서의 원문의 묶음 (.originals.tar)과 그 요약 (.originals.summary) 가운데 하나가 없어 복원할 수 없습니다",
  ORIGINALS_INVALID: "곁의 문서의 원문의 묶음의 요약 (.originals.summary)의 꼴이 틀려 복원할 수 없습니다",
};

// 복원하며 문서의 원문을 어떻게 했는지 서버가 답한 것을 글로 옮긴다. 수는 서버가 센 것이다.
function originalsMessage(originals: components["schemas"]["BackupRestoredOriginals"]): string {
  switch (originals.code) {
    case "RESTORED":
      return ` 문서의 원문: 곁의 묶음에서 ${originals.extracted}개를 풀었고 ${originals.present}개는 이미 있었습니다.`;
    case "NOT_IN_BACKUP":
      return ` 주의: 이 데이터에는 문서의 개정 ${originals.recorded}개가 적혀 있는데 백업의 곁에 원문의 묶음 (.originals.tar)이 없습니다. 서버의 원문 폴더에 그 파일이 남아 있지 않으면 그 원문은 내려받지 못합니다.`;
    case "DOCUMENTS_DISABLED":
      return " 주의: 백업의 곁에 문서의 원문의 묶음이 있는데 이 서버는 문서 통합을 켜지 않아 원문은 풀지 않았습니다.";
    default:
      return "";
  }
}

// 크기를 MB 로 적는다. 1MB 가 안 되면 KB 로 적는다.
function size(bytes: number): string {
  return bytes >= 1024 * 1024 ? `${(bytes / (1024 * 1024)).toFixed(1)}MB` : `${Math.max(1, Math.round(bytes / 1024))}KB`;
}

export function BackupsPage() {
  const session = useContext(SessionContext);
  const allowed = can(session, "SYSTEM");
  const timeZone = session?.timeZone;
  const [view, setView] = useState<View>({ kind: "loading" });
  const [busy, setBusy] = useState<string | null>(null);
  const [done, setDone] = useState<Done>(null);
  // 복원하려고 고른 백업과, 확인으로 적고 있는 이름.
  const [restoring, setRestoring] = useState<string | null>(null);
  const [confirmName, setConfirmName] = useState("");
  // 복원한 뒤 서버가 다시 뜨기를 기다리는 중인가.
  const [restarting, setRestarting] = useState(false);
  const [dumpFile, setDumpFile] = useState<File | null>(null);
  const [summaryFile, setSummaryFile] = useState<File | null>(null);
  const latest = useRef(0);

  const load = useCallback(async () => {
    const turn = ++latest.current;
    try {
      const { data, error, response } = await api.GET("/api/v1/backups");
      if (turn !== latest.current) {
        return;
      }
      setView(data ? { kind: "loaded", list: data } : { kind: "failed", message: messageOf(error, response.status) });
    } catch {
      if (turn === latest.current) {
        setView({ kind: "failed", message: CONNECTION_FAILED });
      }
    }
  }, []);

  useEffect(() => {
    if (allowed) {
      void load();
    }
  }, [allowed, load]);

  async function backupNow() {
    setBusy("backup");
    setDone(null);
    try {
      const { data, error, response } = await api.POST("/api/v1/backups");
      setDone(
        data
          ? {
              ok: true,
              message:
                `백업했습니다: ${data.name} (표 ${data.tables}개, 행 ${data.rows}개` +
                (data.originalFiles !== null && data.originalFiles !== undefined
                  ? `, 문서의 원문 ${data.originalFiles}개). 곁의 .summary, .originals.tar, .originals.summary 와 한 벌입니다. 원문의 묶음은 이 화면으로 내려받지 못합니다: 서버의 백업 폴더에서 넷을 함께 이 서버 밖에 옮겨 두세요.`
                  : "). 곁의 .summary 와 한 벌입니다: 둘을 함께 내려받아 이 서버 밖에 옮겨 두세요."),
            }
          : { ok: false, message: messageOf(error, response.status) },
      );
    } catch {
      setDone({ ok: false, message: CONNECTION_FAILED });
    } finally {
      setBusy(null);
      void load();
    }
  }

  async function download(name: string, part: "DUMP" | "SUMMARY") {
    setBusy(`download-${name}-${part}`);
    setDone(null);
    try {
      const { data, error, response } = await api.GET("/api/v1/backup-files", { params: { query: { name, part } }, parseAs: "blob" });
      if (!data) {
        setDone({ ok: false, message: messageOf(error, response.status) });
        return;
      }
      const url = URL.createObjectURL(data);
      const link = document.createElement("a");
      link.href = url;
      link.download = part === "DUMP" ? name : `${name}.summary`;
      document.body.append(link);
      link.click();
      link.remove();
      // 주소는 조금 뒤에 지운다: 누르자마자 지우면 브라우저에 따라 파일이 저장되지 않는다.
      window.setTimeout(() => URL.revokeObjectURL(url), 60_000);
    } catch {
      setDone({ ok: false, message: CONNECTION_FAILED });
    } finally {
      setBusy(null);
    }
  }

  async function upload(event: FormEvent) {
    event.preventDefault();
    if (!dumpFile || !summaryFile) {
      return;
    }
    setBusy("upload");
    setDone(null);
    try {
      // 두 걸음이다: 곁의 파일의 글을 먼저 보내고, 이어서 백업 파일의 내용을 보낸다. 맞는지는 서버가 본다.
      const first = await api.POST("/api/v1/backup-summary-uploads", { body: { name: dumpFile.name, summary: await summaryFile.text() } });
      if (!first.response.ok) {
        setDone({ ok: false, message: messageOf(first.error, first.response.status) });
        return;
      }
      const { data, error, response } = await api.POST("/api/v1/backup-uploads", {
        params: { query: { name: dumpFile.name } },
        // 본문은 파일의 내용 그대로다 (JSON 으로 바꾸지 않는다).
        body: dumpFile as unknown as string,
        bodySerializer: (body) => body as unknown as Blob,
        headers: { "Content-Type": "application/octet-stream" },
      });
      setDone(
        data
          ? { ok: true, message: `올렸습니다: ${data.name} (버전 ${data.version}, 표 ${data.tables}개, 행 ${data.rows}개).` }
          : { ok: false, message: messageOf(error, response.status) },
      );
      if (data) {
        setDumpFile(null);
        setSummaryFile(null);
        (event.target as HTMLFormElement).reset();
      }
    } catch {
      setDone({ ok: false, message: CONNECTION_FAILED });
    } finally {
      setBusy(null);
      void load();
    }
  }

  async function restore(name: string) {
    setBusy("restore");
    setDone(null);
    try {
      const { data, error, response } = await api.POST("/api/v1/backup-restores", { body: { name, confirmName } });
      if (data) {
        setRestoring(null);
        setConfirmName("");
        setDone({
          ok: true,
          message:
            `복원했습니다: ${data.name} (표 ${data.tables}개, 행 ${data.rows}개가 백업할 때와 같습니다).` +
            originalsMessage(data.originals) +
            (data.restarting ? " 서버가 다시 뜨는 중입니다. 1분쯤 뒤에 다시 로그인하세요." : ""),
        });
        if (data.restarting) {
          setRestarting(true);
          return;
        }
      } else {
        setDone({ ok: false, message: messageOf(error, response.status) });
      }
    } catch {
      setDone({ ok: false, message: CONNECTION_FAILED });
    } finally {
      setBusy(null);
    }
    void load();
  }

  const list = view.kind === "loaded" ? view.list : null;

  return (
    <section aria-labelledby="backups-title">
      <h1 id="backups-title">백업</h1>
      <p>
        저장소 전체를 파일로 뜨고, 뜬 파일로 되돌립니다. 백업은 파일 둘이 한 벌입니다 (<code>.dump</code> 와 그 곁의{" "}
        <code>.dump.summary</code>). 서버의 설치 스크립트 (<code>bash install.sh backup</code>)로 뜬 것도 여기에 함께 보입니다.
        백업에는 모든 자료가 들어 있습니다 (사용자의 비밀번호의 해시와 감사 기록까지): 내려받은 파일을 조심해 다루세요.
      </p>
      {session?.documentsEnabled && (
        // 문서 통합을 켠 설치에서만 보인다 (D2 AD-606). 꺼져 있으면 이 화면은 지금과 같다.
        <p role="note" data-testid="backups-documents-note">
          <strong>이 화면의 백업은 문서의 원문을 묶은 파일을 백업 폴더에 함께 만듭니다</strong> (<code>.originals.tar</code> 와 그
          요약 <code>.originals.summary</code>: 설치 스크립트가 만드는 것과 같습니다). 복원하면 그 묶음의 원문을 풉니다 (이미 있는
          원문은 건드리지 않습니다). <strong>원문의 묶음은 이 화면의 내려받기와 올리기에 들어 있지 않습니다</strong>: 다른 곳에
          두거나 다른 서버로 옮길 때는 서버의 백업 폴더에서 네 파일을 함께 옮기세요.
        </p>
      )}
      {!allowed ? (
        <p role="status" data-testid="backups-not-allowed">
          백업은 시스템 권한이 있는 사람 (시스템 운영자)만 볼 수 있습니다.
        </p>
      ) : (
        <>
          {view.kind === "loading" && <p role="status">백업의 목록을 불러오는 중입니다…</p>}
          {view.kind === "failed" && <p role="alert">{view.message}</p>}
          {list && !list.enabled && (
            <p role="status" data-testid="backups-disabled">
              이 서버는 화면의 백업을 쓰도록 설정되어 있지 않습니다. 백업과 복원은 서버에서 <code>bash install.sh backup</code>,{" "}
              <code>bash install.sh restore</code> 로 합니다.
            </p>
          )}
          {done && (
            <p role={done.ok ? "status" : "alert"} data-testid="backups-result">
              {done.message}
            </p>
          )}
          {restarting && (
            <p role="status" data-testid="backups-restarting">
              서버가 복원한 자료로 다시 뜨고 있습니다. 이 화면의 다른 단추는 쓸 수 없습니다.{" "}
              <button type="button" onClick={() => window.location.assign("/")}>
                다시 로그인하러 가기
              </button>
            </p>
          )}
          {list && list.enabled && !restarting && (
            <>
              <p>
                <button type="button" disabled={busy !== null} onClick={() => void backupNow()}>
                  {busy === "backup" ? "백업하는 중…" : "지금 백업"}
                </button>{" "}
                <small>서버를 내리지 않고 뜹니다 (로그인이 끊기지 않습니다). 한 시점의 자료입니다.</small>
              </p>
              {list.backups.length === 0 ? (
                <p data-testid="backups-empty">백업이 없습니다.</p>
              ) : (
                <table>
                  <caption>서버의 백업</caption>
                  <thead>
                    <tr>
                      <th scope="col">파일</th>
                      <th scope="col">고친 때</th>
                      <th scope="col">버전</th>
                      <th scope="col">표</th>
                      <th scope="col">행</th>
                      <th scope="col">크기</th>
                      <th scope="col">내려받기</th>
                      <th scope="col">복원</th>
                    </tr>
                  </thead>
                  <tbody>
                    {list.backups.map((backup) => (
                      <tr key={backup.name} data-backup-name={backup.name} data-restorable={backup.restorable}>
                        <td>
                          <code>{backup.name}</code>
                          {backup.problem !== null && (
                            <>
                              <br />
                              <small role="note">{PROBLEM_LABEL[backup.problem] ?? backup.problem}</small>
                            </>
                          )}
                        </td>
                        <td>
                          {backup.problem === "NOT_READABLE" ? "" : <time dateTime={backup.modifiedAt}>{formatInstant(backup.modifiedAt, timeZone)}</time>}
                        </td>
                        <td>{backup.version ?? ""}</td>
                        <td>{backup.tables ?? ""}</td>
                        <td>
                          {backup.rows ?? ""}
                          {backup.originalFiles !== null && backup.originalFiles !== undefined && (
                            // 서버가 곁의 묶음의 요약에서 읽은 수다.
                            <small data-testid="backup-originals"> (문서의 원문 {backup.originalFiles}개)</small>
                          )}
                        </td>
                        <td>{backup.problem === "NOT_READABLE" ? "" : size(backup.sizeBytes)}</td>
                        <td>
                          {backup.problem !== "NOT_READABLE" && (
                            <>
                              <button type="button" disabled={busy !== null} onClick={() => void download(backup.name, "DUMP")}>
                                백업 파일
                              </button>{" "}
                              {backup.problem !== "SUMMARY_MISSING" && (
                                <button type="button" disabled={busy !== null} onClick={() => void download(backup.name, "SUMMARY")}>
                                  .summary
                                </button>
                              )}
                            </>
                          )}
                        </td>
                        <td>
                          {backup.restorable && (
                            <button
                              type="button"
                              disabled={busy !== null}
                              onClick={() => {
                                setRestoring(backup.name);
                                setConfirmName("");
                                setDone(null);
                              }}
                            >
                              복원…
                            </button>
                          )}
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              )}

              {restoring !== null && (
                <form
                  aria-label="복원의 확인"
                  data-testid="backups-restore-confirm"
                  onSubmit={(event) => {
                    event.preventDefault();
                    void restore(restoring);
                  }}
                >
                  <h2>복원의 확인</h2>
                  <p role="alert">
                    <strong>지금의 자료가 모두 {restoring} 을(를) 뜰 때의 것으로 바뀝니다.</strong> 그 뒤에 올린 판, 확정한 조치, 만든
                    사용자, 감사 기록이 사라집니다. 서버는 백업을 따로 넣어 확인한 뒤에만 바꿉니다: 확인이 틀리면 아무것도 바뀌지
                    않습니다. 지금의 자료는 서버의 데이터베이스에 이름을 바꿔 하나 남겨 둡니다 (다음 복원 때 지워집니다).
                    {list.restoresRestart && " 복원하면 서버가 다시 뜹니다: 1분쯤 화면이 멈추고 모두 다시 로그인해야 합니다."}
                  </p>
                  <p>
                    <label>
                      계속하려면 복원할 파일의 이름을 그대로 입력하세요{" "}
                      <input
                        name="confirmName"
                        autoComplete="off"
                        autoCapitalize="none"
                        spellCheck={false}
                        size={36}
                        value={confirmName}
                        onChange={(event) => setConfirmName(event.target.value)}
                      />
                    </label>
                  </p>
                  <p>
                    {/* 이름이 같은지는 서버가 본다. 비어 있을 때만 막는다. */}
                    <button type="submit" disabled={busy !== null || confirmName === ""}>
                      {busy === "restore" ? "복원하는 중…" : "복원"}
                    </button>{" "}
                    <button type="button" disabled={busy !== null} onClick={() => setRestoring(null)}>
                      그만두기
                    </button>
                  </p>
                </form>
              )}

              <form aria-label="백업 올리기" onSubmit={(event) => void upload(event)}>
                <h2>다른 곳에서 뜬 백업 올리기</h2>
                <p>
                  다른 서버에서 뜬 백업을 이 서버의 목록에 넣습니다. 한 벌인 두 파일을 함께 고릅니다. 서버는 지문이 맞고 백업
                  파일로 읽을 수 있을 때만 받습니다 (크기의 한도 {size(list.maxUploadBytes)}). 올린 백업으로 복원하면 이 서버의
                  자료가 모두 그것으로 바뀝니다: 어디서 온 파일인지 확인하고 올리세요.
                </p>
                <p>
                  <label>
                    백업 파일 (.dump) <input type="file" name="backupDump" accept=".dump" onChange={(event) => setDumpFile(event.target.files?.[0] ?? null)} />
                  </label>{" "}
                  <label>
                    곁의 파일 (.dump.summary){" "}
                    <input type="file" name="backupSummary" accept=".summary" onChange={(event) => setSummaryFile(event.target.files?.[0] ?? null)} />
                  </label>{" "}
                  <button type="submit" disabled={busy !== null || !dumpFile || !summaryFile}>
                    {busy === "upload" ? "올리는 중…" : "올리기"}
                  </button>
                </p>
              </form>
            </>
          )}
        </>
      )}
    </section>
  );
}
