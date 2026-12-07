import { expect as baseExpect, test as baseTest } from "@playwright/test";
import { apiAs, E2E_OTHER_USER, E2E_USER, expect, login, test } from "./fixtures";

// E-22 수용 기준: 관리자가 감사 기록을 누가, 언제, 무엇으로 걸러 본다. 담당자는 볼 수 없다
// (D7 9절 "감사 기록 보기", D2 AD-414).
//
// 화면은 서버(listAuditRecords)가 준 줄과 순서, 전체 수를 그대로 보여 준다. 다시 세거나 정렬하지 않는다.
// 사용자는 서버의 시험용 실행이 만들어 둔다 (E2eSeedData): e2e-admin 은 관리자, e2e-officer 는 담당자다.
// 다른 시험들이 같은 서버에 요청을 보내므로 수는 고정된 값과 견주지 않고 서버의 답과 견준다.

type Records = { total: number; records: { id: number; action: string; actor: string | null; outcome: string }[] };

// 관리자로 로그인해야 하므로 함께 쓰는 준비(담당자로 로그인) 대신 여기서 로그인한다.
baseTest("관리자에게는 감사 기록의 메뉴가 보이고 가장 최근의 줄부터 서버가 준 차례대로 나온다", async ({ page, context, baseURL }) => {
  await login(context, E2E_OTHER_USER);
  await page.goto("/");

  await page.getByRole("navigation", { name: "화면" }).getByRole("link", { name: "감사 기록" }).click();

  const table = page.getByRole("table", { name: "감사 기록" });
  await baseExpect(table).toBeVisible();
  const shown = await table.locator("tbody tr").evaluateAll((rows) => rows.map((row) => Number(row.getAttribute("data-record-id"))));
  baseExpect(shown.length).toBeGreaterThan(1);
  // 일련번호의 내림차순 그대로다.
  baseExpect(shown).toEqual([...shown].sort((left, right) => right - left));
  await baseExpect(page.getByTestId("pager-position")).toContainText(/전체 \d+건/);
  // 한 줄에 누가, 무엇을, 결과가 보인다.
  const admin = await apiAs(baseURL, E2E_OTHER_USER);
  const answer = (await (await admin.get("/api/v1/audit-records", { params: { limit: "200" } })).json()) as Records;
  await admin.dispose();
  const row = table.locator(`tbody tr[data-record-id="${shown[shown.length - 1]}"]`);
  const expected = answer.records.find((record) => record.id === shown[shown.length - 1]);
  baseExpect(expected, "화면의 줄이 서버의 답에 있어야 한다").toBeTruthy();
  await baseExpect(row).toContainText(expected!.action);
});

baseTest("누가와 무엇을과 결과로 거르면 서버가 거른 줄과 수가 그대로 나온다", async ({ page, context, baseURL }) => {
  await login(context, E2E_OTHER_USER);
  // 담당자가 Pack 의 목록을 한 번 본다: 그 사람의 줄이 생긴다.
  const officer = await apiAs(baseURL, E2E_USER);
  await officer.get("/api/v1/packs");
  await officer.dispose();
  await page.goto("/audit");
  await baseExpect(page.getByRole("table", { name: "감사 기록" })).toBeVisible();

  await page.getByLabel("누가").fill(E2E_USER.loginId);
  await page.getByLabel("무엇을").fill("listPacks");
  await page.getByLabel("결과").selectOption("SUCCESS");
  await page.getByRole("button", { name: "찾기" }).click();

  const admin = await apiAs(baseURL, E2E_OTHER_USER);
  const answer = (await (
    await admin.get("/api/v1/audit-records", { params: { actor: E2E_USER.loginId, action: "listPacks", outcome: "SUCCESS" } })
  ).json()) as Records;
  await admin.dispose();
  baseExpect(answer.total).toBeGreaterThan(0);
  await baseExpect(page.getByTestId("pager-position")).toContainText(`전체 ${answer.total}건`);
  const rows = page.getByRole("table", { name: "감사 기록" }).locator("tbody tr");
  baseExpect(await rows.evaluateAll((trs) => trs.map((tr) => Number(tr.getAttribute("data-record-id"))))).toEqual(
    answer.records.map((record) => record.id),
  );
  for (const row of await rows.all()) {
    await baseExpect(row).toContainText(E2E_USER.loginId);
    await baseExpect(row).toContainText("listPacks");
    await baseExpect(row).toContainText("성공");
  }
});

baseTest("날짜로 거르고 맞는 줄이 없으면 없다고 말한다", async ({ page, context }) => {
  await login(context, E2E_OTHER_USER);
  await page.goto("/audit");
  await baseExpect(page.getByRole("table", { name: "감사 기록" })).toBeVisible();

  // 아무 요청도 없었던 먼 옛날의 하루.
  await page.getByLabel("시작 날짜").fill("2001-01-01");
  await page.getByLabel("끝 날짜").fill("2001-01-01");
  await page.getByRole("button", { name: "찾기" }).click();

  await baseExpect(page.getByRole("status")).toContainText("맞는 감사 기록이 없습니다");
  await baseExpect(page.getByRole("table", { name: "감사 기록" })).toHaveCount(0);

  // 끝 날짜가 시작 날짜보다 앞서면 서버가 알린 까닭을 보인다.
  await page.getByLabel("끝 날짜").fill("2000-12-31");
  await page.getByRole("button", { name: "찾기" }).click();
  await baseExpect(page.getByRole("alert")).toContainText("끝 날짜가 시작 날짜보다 앞섭니다");
});

// E-34 수용 기준: 감사 기록을 걸러 본 그대로 파일로 받는다. 파일의 행의 수 = 화면에 적힌 전체 건수 (D2 AD-526).
baseTest("감사 기록을 걸러 본 그대로 CSV 와 JSON 으로 받으면 파일의 줄의 수가 화면의 전체 건수와 같다", async ({ page, context }) => {
  await login(context, E2E_OTHER_USER);
  await page.goto("/audit");
  await page.getByLabel("누가").fill(E2E_OTHER_USER.loginId);
  // 거른 목록이 온 뒤에 전체 건수를 읽는다 (처음 열릴 때의 거르지 않은 목록의 수를 읽지 않게).
  await Promise.all([
    page.waitForResponse((response) => response.url().includes("/api/v1/audit-records?") && response.url().includes("actor=")),
    page.getByRole("button", { name: "찾기" }).click(),
  ]);
  await baseExpect(page.getByRole("table", { name: "감사 기록" })).toBeVisible();
  await baseExpect(page.getByRole("table", { name: "감사 기록" }).locator("tbody tr").first()).toContainText(E2E_OTHER_USER.loginId);
  const total = Number(/전체 (\d+)건/.exec((await page.getByTestId("pager-position").first().textContent()) ?? "")?.[1]);
  baseExpect(total).toBeGreaterThan(0);

  const group = page.getByRole("group", { name: "감사 기록 내보내기" });
  const [csvFile] = await Promise.all([page.waitForEvent("download"), group.getByRole("button", { name: "CSV" }).click()]);
  baseExpect(csvFile.suggestedFilename()).toBe("audit-records.csv");
  const csv = await (await import("node:fs/promises")).readFile(await csvFile.path(), "utf8");
  // 머리 행 하나와 줄마다 한 행이다. 찾은 때까지의 기록으로 묶여 있어 그 뒤에 남은 줄 (이 내보내기의 줄도)은 섞이지 않는다.
  const lines = csv.split("\r\n").filter((line) => line !== "");
  baseExpect((lines[0] ?? "").replace("\uFEFF", "")).toBe("id,occurredAt,actor,action,target,asOf,outcome,httpStatus,detail,startedId");
  baseExpect(lines.length - 1).toBe(total);

  const [jsonFile] = await Promise.all([page.waitForEvent("download"), group.getByRole("button", { name: "JSON" }).click()]);
  baseExpect(jsonFile.suggestedFilename()).toBe("audit-records.json");
  const json = JSON.parse(await (await import("node:fs/promises")).readFile(await jsonFile.path(), "utf8")) as Records & { actor: string };
  baseExpect(json.total).toBe(total);
  baseExpect(json.records.length).toBe(total);
  baseExpect(json.actor).toBe(E2E_OTHER_USER.loginId);
  baseExpect(json.records.every((record) => record.actor === E2E_OTHER_USER.loginId)).toBe(true);
});

test("담당자에게는 감사 기록의 메뉴가 없고 주소로 열어도 볼 수 없으며 서버는 403 으로 막는다", async ({ page, request }) => {
  await page.goto("/");
  await expect(page.getByRole("navigation", { name: "화면" }).getByRole("link", { name: "감사 기록" })).toHaveCount(0);

  await page.goto("/audit");
  await expect(page.getByRole("alert")).toContainText("시스템 운영자의 역할이 있는 사용자만 볼 수 있습니다");
  await expect(page.getByRole("table", { name: "감사 기록" })).toHaveCount(0);

  const response = await request.get("/api/v1/audit-records");
  expect(response.status()).toBe(403);
});

baseTest("받지 못하면 까닭을 알리고 다시 받을 수 있다", async ({ page, context }) => {
  await login(context, E2E_OTHER_USER);
  // 서버에 닿지 못하게 막아 둔다 (화면이 처음에 몇 번 받든 모두 막는다).
  await page.route("**/api/v1/audit-records*", (route) => route.abort());
  await page.goto("/audit");

  await baseExpect(page.getByRole("alert")).toBeVisible();
  await page.unroute("**/api/v1/audit-records*");
  await page.getByRole("button", { name: "찾기" }).click();
  await baseExpect(page.getByRole("table", { name: "감사 기록" })).toBeVisible();
});

// /code-review 123 이 짚은 것.
baseTest("거르는 값의 앞뒤 빈칸은 떼고 찾고, 권한이 없어 막힌 시도를 찾는 법을 알린다", async ({ page, context, baseURL }) => {
  await login(context, E2E_OTHER_USER);
  const officer = await apiAs(baseURL, E2E_USER);
  await officer.get("/api/v1/packs");
  await officer.dispose();
  await page.goto("/audit");
  await baseExpect(page.getByRole("table", { name: "감사 기록" })).toBeVisible();

  // 붙여 넣다 딸려 온 빈칸.
  await page.getByLabel("누가").fill(` ${E2E_USER.loginId} `);
  await page.getByLabel("무엇을").fill("listPacks ");
  await page.getByRole("button", { name: "찾기" }).click();

  const rows = page.getByRole("table", { name: "감사 기록" }).locator("tbody tr");
  await baseExpect(rows.first()).toBeVisible();
  await baseExpect(page.getByText("맞는 감사 기록이 없습니다")).toHaveCount(0);
  // 칸에도 뗀 값이 보인다: 무엇으로 찾았는지가 화면과 같다.
  await baseExpect(page.getByLabel("누가")).toHaveValue(E2E_USER.loginId);

  // 역할이 모자라 막힌 시도는 그 기능의 이름이 아니라 accessDenied 로 남는다.
  await baseExpect(page.getByTestId("audit-filter-hint")).toContainText("accessDenied");
});

// /code-review 123 이 짚은 것 (D2 AD-424): 쪽을 넘기는 일 자체가 감사 기록을 더한다.
baseTest("쪽을 넘겨도 앞 쪽의 줄이 다시 나오지 않고 전체 수가 그대로다", async ({ page, context, baseURL }) => {
  await login(context, E2E_OTHER_USER);
  // 한 쪽(50줄)을 넘도록 줄을 만든다.
  const officer = await apiAs(baseURL, E2E_USER);
  for (let i = 0; i < 30; i++) {
    await officer.get("/api/v1/packs");
  }
  await officer.dispose();
  await page.goto("/audit");
  const rows = page.getByRole("table", { name: "감사 기록" }).locator("tbody tr");
  await baseExpect(rows.first()).toBeVisible();
  const ids = () => rows.evaluateAll((trs) => trs.map((tr) => Number(tr.getAttribute("data-record-id"))));
  const firstPage = await ids();
  const position = (await page.getByTestId("pager-position").innerText()).match(/전체 (\d+)건/)![1];

  await page.getByRole("button", { name: "다음" }).click();
  await baseExpect(page.getByTestId("pager-position")).toContainText(`${firstPage.length + 1}`);
  const secondPage = await ids();
  // 앞 쪽의 바로 아래에서 이어진다.
  baseExpect(secondPage.filter((id) => firstPage.includes(id))).toEqual([]);
  baseExpect(secondPage[0]).toBeLessThan(firstPage[firstPage.length - 1]!);
  await baseExpect(page.getByTestId("pager-position")).toContainText(`전체 ${position}건`);
  // 붙든 것을 알린다.
  await baseExpect(page.getByTestId("audit-pinned")).toContainText("찾은 때까지의 기록");

  // 다시 찾으면 그 사이에 남은 것까지 본다.
  await page.getByRole("button", { name: "찾기" }).click();
  await baseExpect(rows.first()).toBeVisible();
  baseExpect((await ids())[0]).toBeGreaterThan(firstPage[0]!);
});

// E-27 수용 기준: 관리자가 감사 기록의 해시 체인을 검증한다. 어긋났으면 어느 줄인지 보인다 (D7 9절 "감사 기록의 검증",
// D2 AD-445). 화면은 서버(verifyAuditChain)의 답을 그대로 보인다: 스스로 해시를 계산하지 않는다.

baseTest("관리자가 감사 기록을 검증하면 이어져 있다는 것과 확인한 줄의 수, 마지막 줄의 해시가 보인다", async ({ page, context }) => {
  await login(context, E2E_OTHER_USER);
  await page.goto("/audit");
  await baseExpect(page.getByRole("table", { name: "감사 기록" })).toBeVisible();
  // 누르기 전에는 결과가 없다.
  await baseExpect(page.getByTestId("audit-chain-result")).toHaveCount(0);

  const answered = page.waitForResponse((response) => response.url().includes("/api/v1/audit-chain-check"));
  await page.getByRole("button", { name: "감사 기록 검증" }).click();
  const answer = (await (await answered).json()) as { intact: boolean; checkedCount: number; lastId: number; lastHash: string };

  baseExpect(answer.intact).toBe(true);
  const result = page.getByTestId("audit-chain-result");
  await baseExpect(result).toContainText("모든 줄이 이어져 있습니다");
  await baseExpect(result).toContainText(`확인한 줄 ${answer.checkedCount}`);
  await baseExpect(result).toContainText(`${answer.lastId}번`);
  await baseExpect(result.getByTestId("audit-chain-last-hash")).toHaveText(answer.lastHash);
  baseExpect(answer.lastHash).toMatch(/^[0-9a-f]{64}$/);
  // 시험용 서버에는 감사 기록의 열쇠가 없다: 서명하지 않는다고 알린다 (D2 AD-575).
  await baseExpect(result.getByTestId("audit-chain-signing")).toContainText("새 줄을 서명하지 않습니다");
});

baseTest("검증에서 어긋난 줄이 나오면 어느 줄이 왜 어긋났는지 경고로 보인다", async ({ page, context }) => {
  await login(context, E2E_OTHER_USER);
  await page.goto("/audit");
  await baseExpect(page.getByRole("table", { name: "감사 기록" })).toBeVisible();
  // 시험용 서버의 감사 기록은 고치지 않는다 (다른 시험이 함께 쓴다). 서버의 답을 바꿔 끼워 화면이 그대로 보이는지 본다.
  // 서버가 고친 줄을 찾아내는 것은 서버의 시험(AuditChainTest, AuditChainApiTests)이 본다.
  const broken = { intact: false, checkedCount: 41, lastId: 41, lastHash: "a".repeat(64), brokenId: 42, brokenReason: "CONTENT_MISMATCH", signing: true, signedCount: 3, firstSignedId: 39 };
  await page.route("**/api/v1/audit-chain-check", (route) => route.fulfill({ json: broken }));

  await page.getByRole("button", { name: "감사 기록 검증" }).click();

  const result = page.getByTestId("audit-chain-result");
  await baseExpect(result).toHaveAttribute("role", "alert");
  await baseExpect(result).toContainText("42번 줄에서 어긋났습니다");
  await baseExpect(result).toContainText("내용이나 해시가 고쳐졌습니다");
  await baseExpect(result).toContainText("확인한 줄 41");
  await baseExpect(result).not.toContainText("모든 줄이 이어져 있습니다");

  // 앞 줄과 이어지지 않는 경우의 까닭은 다르게 적는다.
  await page.unrouteAll({ behavior: "ignoreErrors" });
  await page.route("**/api/v1/audit-chain-check", (route) =>
    route.fulfill({ json: { ...broken, brokenId: 7, checkedCount: 6, lastId: 6, brokenReason: "PREVIOUS_MISMATCH" } }),
  );
  await page.getByRole("button", { name: "감사 기록 검증" }).click();
  await baseExpect(result).toContainText("7번 줄에서 어긋났습니다");
  await baseExpect(result).toContainText("앞의 줄이 지워졌거나 줄이 끼어들었습니다");
  await page.unrouteAll({ behavior: "ignoreErrors" });
});
