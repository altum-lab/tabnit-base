import type { Page } from "@playwright/test";
import { E2E_OTHER_USER, expect, login, test } from "./fixtures";

// C-24 수용 기준: 데이터베이스의 표 하나를 읽어 판으로 넣는다 (D7 "소스에서 읽어 오기", D2 AD-492).
//
// 시험용 서버가 뜰 때 Pack (e2e-collect), "밖의 데이터베이스"의 표 (시험용 PostgreSQL 의 다른 스키마), 그 표를 읽는 소스를
// 넣어 둔다 (E2eSeedData). 표는 바뀌지 않는다: 처음 읽어 오면 판이 생기고, 다시 읽어 오면 내용이 같아 판이 생기지 않는다.
// 띄워 둔 서버를 다시 써도 되도록 두 경우를 모두 받는다.

const PACK = "e2e-collect";
const SOURCE = "e2e-program-table";

async function choose(page: Page) {
  await page.goto("/changes");
  await page.getByLabel("Pack").selectOption(PACK);
  await page.getByLabel("입력 자료").selectOption("program");
  await expect(page.getByTestId("source-collector")).toBeVisible();
}

function nextDay(date: string) {
  const next = new Date(`${date}T00:00:00Z`);
  next.setUTCDate(next.getUTCDate() + 1);
  return next.toISOString().slice(0, 10);
}

async function laterDate(page: Page) {
  const latest = page.getByTestId("latest-effective-date");
  return (await latest.count()) > 0 ? nextDay((await latest.textContent()) ?? "") : "2026-01-01";
}

test("소스에서 읽어 오면 표의 행이 판으로 들어가고, 표가 그대로이면 다시 읽어 와도 판이 생기지 않는다", async ({ context, page }) => {
  await login(context, E2E_OTHER_USER);
  await choose(page);
  const collector = page.getByTestId("source-collector");
  const row = collector.locator(`li[data-source-name="${SOURCE}"]`);
  await expect(row).toContainText("e2e_ext.program");
  // 적용일을 정하기 전에는 읽어 오지 못한다.
  await expect(row.getByRole("button", { name: "읽어 오기" })).toBeDisabled();

  const first = await laterDate(page);
  await page.getByLabel("적용일").fill(first);
  await row.getByRole("button", { name: "읽어 오기" }).click();
  const outcome = page.getByTestId("outcome");
  await expect(outcome).toBeVisible();
  // 처음이면 1판을 받아들인다 (표의 세 행). 띄워 둔 서버에 이미 읽어 온 판이 있으면 내용이 같다고 알린다.
  await expect(outcome).toContainText(/새 판을 받아들였습니다: e2e-collect 의 .* 1판, 적용일 .*받아들인 항목\s*3개|내용이 바로 앞 판과 같아 새 판을 만들지 않았습니다/);

  // 다시 읽어 온다: 표가 그대로라 판이 생기지 않는다.
  await choose(page);
  await page.getByLabel("적용일").fill(nextDay(await laterDate(page)));
  await page.getByTestId("source-collector").locator(`li[data-source-name="${SOURCE}"]`).getByRole("button", { name: "읽어 오기" }).click();
  await expect(page.getByTestId("outcome")).toContainText("내용이 바로 앞 판과 같아 새 판을 만들지 않았습니다");
  await expect(page.getByTestId("outcome")).toContainText("1판");
});

// C-25 수용 기준: 표 모양의 JSON 을 답하는 주소 하나를 읽어 판으로 넣는다. 시험용 서버가 뜰 때 "밖의 REST API" (그 서버
// 안의 작은 HTTP 서버)와 그것을 읽는 소스를 넣어 둔다. 답은 바뀌지 않는다.
test("REST API 소스에서 읽어 오면 주소가 답한 행이 판으로 들어가고, 답이 그대로이면 판이 생기지 않는다", async ({ context, page }) => {
  await login(context, E2E_OTHER_USER);
  await page.goto("/changes");
  await page.getByLabel("Pack").selectOption(PACK);
  await page.getByLabel("입력 자료").selectOption("guideline");
  const row = page.getByTestId("source-collector").locator('li[data-source-name="e2e-guideline-api"]');
  await expect(row).toContainText("/guidelines");

  await page.getByLabel("적용일").fill(await laterDate(page));
  await row.getByRole("button", { name: "읽어 오기" }).click();
  await expect(page.getByTestId("outcome")).toContainText(
    /새 판을 받아들였습니다: e2e-collect 의 .* 1판, 적용일 .*받아들인 항목\s*2개|내용이 바로 앞 판과 같아 새 판을 만들지 않았습니다/,
  );

  await page.goto("/changes");
  await page.getByLabel("Pack").selectOption(PACK);
  await page.getByLabel("입력 자료").selectOption("guideline");
  await page.getByLabel("적용일").fill(nextDay(await laterDate(page)));
  await page.getByTestId("source-collector").locator('li[data-source-name="e2e-guideline-api"]').getByRole("button", { name: "읽어 오기" }).click();
  await expect(page.getByTestId("outcome")).toContainText("내용이 바로 앞 판과 같아 새 판을 만들지 않았습니다");
});

test("등록된 소스가 없는 입력 자료에는 읽어 오기가 보이지 않는다", async ({ context, page }) => {
  await login(context, E2E_OTHER_USER);
  await page.goto("/changes");
  await page.getByLabel("Pack").selectOption(PACK);
  await page.getByLabel("입력 자료").selectOption("team");
  await expect(page.getByRole("button", { name: "올리기" })).toBeVisible();
  await expect(page.getByTestId("source-collector")).toHaveCount(0);
});

// C-26: 예약은 판 올리기 권한의 일이다. 읽어 오기의 자리에서 적는다 (D7 "수집의 예약과 증분", D2 AD-499).
// 서버의 답을 지어낸다: 실제로 예약하면 이 서버의 일꾼이 그 소스를 수집해 다른 시험의 판이 달라진다. 예약의 규칙 (권한,
// 간격의 범위, 예약한 때에 도는 것)은 서버의 시험 (ScheduledCollectionApiTests)이 본다.
test("읽어 오기의 자리에서 소스에 예약을 적고 지운다", async ({ context, page }) => {
  const sent: unknown[] = [];
  let scheduleMinutes: number | null = null;
  await page.route("**/api/v1/source-schedules", async (route) => {
    const body = route.request().postDataJSON() as { sourceId: string; version: number; scheduleMinutes: number | null };
    sent.push(body);
    // 본 소스의 버전이 함께 온다 (D2 AD-503).
    expect(Number.isInteger(body.version)).toBe(true);
    if (body.scheduleMinutes === 0) {
      return route.fulfill({
        status: 400,
        contentType: "application/problem+json",
        json: { code: "INVALID_SOURCE", field: "scheduleMinutes", detail: "예약의 간격이 틀렸습니다. 1 에서 525600 사이의 수로 넣으세요." },
      });
    }
    scheduleMinutes = body.scheduleMinutes;
    const listed = await (await page.request.get(`/api/v1/sources?packId=${PACK}`)).json();
    const source = listed.sources.find((one: { id: string }) => one.id === body.sourceId);
    // 서버의 답의 모양 그대로다: 간격의 예약이면 종류가 INTERVAL 이다 (카드 C-36, D2 AD-561).
    return route.fulfill({
      json: {
        ...source,
        scheduleMinutes,
        scheduleKind: scheduleMinutes === null ? null : "INTERVAL",
        scheduledBy: scheduleMinutes === null ? null : E2E_OTHER_USER.loginId,
      },
    });
  });
  await login(context, E2E_OTHER_USER);
  await choose(page);
  const row = page.getByTestId("source-collector").locator(`li[data-source-name="${SOURCE}"]`);
  await expect(row.getByTestId("collector-schedule")).toContainText("없음");
  const input = row.getByLabel(`${SOURCE} 의 예약 간격 (분)`);
  // 적기 전에는 저장하지 못한다.
  await expect(row.getByRole("button", { name: "예약 저장" })).toBeDisabled();

  // 틀린 값은 서버의 문구로 거부한다.
  await input.fill("없음");
  await row.getByRole("button", { name: "예약 저장" }).click();
  await expect(row.getByTestId("collector-schedule-result")).toHaveRole("alert");
  await expect(row.getByTestId("collector-schedule-result")).toContainText("예약의 간격이 틀렸습니다");
  await expect(row.getByTestId("collector-schedule")).toHaveAttribute("data-minutes", "");

  await input.fill("60");
  await row.getByRole("button", { name: "예약 저장" }).click();
  await expect(row.getByTestId("collector-schedule-result")).toContainText("60분마다 수집하도록 예약했습니다");
  await expect(row.getByTestId("collector-schedule")).toHaveAttribute("data-minutes", "60");
  await expect(row.getByTestId("collector-schedule")).toContainText(E2E_OTHER_USER.loginId);
  // 비우고 저장하면 예약을 지운다.
  await input.fill("");
  await row.getByRole("button", { name: "예약 저장" }).click();
  await expect(row.getByTestId("collector-schedule-result")).toContainText("예약을 지웠습니다");
  await expect(row.getByTestId("collector-schedule")).toContainText("없음");
  expect(sent.map((body) => (body as { scheduleMinutes: number | null }).scheduleMinutes)).toEqual([0, 60, null]);
});

// C-36 수용 기준 (D2 AD-561): 예약을 매시, 매일, 매주로 적는다. 서버의 답을 지어낸다 (위와 같은 까닭). 그 때에 도는 것과
// 틀린 값의 거부는 서버의 시험 (ScheduledCollectionApiTests, CollectionRunsTest)이 본다.
test("예약 방식을 매시, 매일, 매주로 골라 그 때를 적어 저장한다", async ({ context, page }) => {
  type Sent = { scheduleKind?: string; scheduleHour?: number; scheduleMinute?: number; scheduleWeekday?: number; scheduleMinutes?: number | null };
  const sent: Sent[] = [];
  await page.route("**/api/v1/source-schedules", async (route) => {
    const body = route.request().postDataJSON() as Sent & { sourceId: string };
    sent.push(body);
    const listed = await (await page.request.get(`/api/v1/sources?packId=${PACK}`)).json();
    const source = listed.sources.find((one: { id: string }) => one.id === body.sourceId);
    return route.fulfill({
      json: {
        ...source,
        scheduleMinutes: null,
        scheduleKind: body.scheduleKind,
        scheduleWeekday: body.scheduleWeekday ?? null,
        scheduleHour: body.scheduleHour ?? null,
        scheduleMinute: body.scheduleMinute ?? null,
        scheduledBy: E2E_OTHER_USER.loginId,
      },
    });
  });
  await login(context, E2E_OTHER_USER);
  await choose(page);
  const row = page.getByTestId("source-collector").locator(`li[data-source-name="${SOURCE}"]`);
  const kind = row.getByLabel(`${SOURCE} 의 예약 방식`);
  const save = row.getByRole("button", { name: "예약 저장" });
  await expect(kind).toHaveValue("INTERVAL");
  await expect(save).toBeDisabled();

  // 매일 02:00.
  await kind.selectOption("DAILY");
  await expect(row.getByLabel(`${SOURCE} 의 예약 간격 (분)`)).toHaveCount(0);
  await row.getByLabel(`${SOURCE} 의 예약 시각`).fill("02:00");
  await save.click();
  await expect(row.getByTestId("collector-schedule-result")).toContainText("매일 02:00에 수집하도록 예약했습니다");
  await expect(row.getByTestId("collector-schedule")).toHaveAttribute("data-kind", "DAILY");
  await expect(row.getByTestId("collector-schedule")).toContainText("매일 02:00");
  await expect(row.getByTestId("collector-schedule")).toContainText(E2E_OTHER_USER.loginId);
  // 저장한 값이 칸에 남는다.
  await expect(kind).toHaveValue("DAILY");
  await expect(row.getByLabel(`${SOURCE} 의 예약 시각`)).toHaveValue("02:00");

  // 매주 월요일 06:00.
  await kind.selectOption("WEEKLY");
  await row.getByLabel(`${SOURCE} 의 예약 요일`).selectOption("1");
  await row.getByLabel(`${SOURCE} 의 예약 시각`).fill("06:00");
  await save.click();
  await expect(row.getByTestId("collector-schedule")).toContainText("매주 월요일 06:00");

  // 매시 정각.
  await kind.selectOption("HOURLY");
  await row.getByLabel(`${SOURCE} 의 예약 분`).fill("0");
  await save.click();
  await expect(row.getByTestId("collector-schedule")).toContainText("매시 정각");

  expect(sent.map(({ scheduleKind, scheduleWeekday, scheduleHour, scheduleMinute }) => ({ scheduleKind, scheduleWeekday, scheduleHour, scheduleMinute }))).toEqual([
    { scheduleKind: "DAILY", scheduleWeekday: undefined, scheduleHour: 2, scheduleMinute: 0 },
    { scheduleKind: "WEEKLY", scheduleWeekday: 1, scheduleHour: 6, scheduleMinute: 0 },
    { scheduleKind: "HOURLY", scheduleWeekday: undefined, scheduleHour: undefined, scheduleMinute: 0 },
  ]);
  // 달력의 예약에는 간격을 함께 보내지 않는다.
  expect(sent.every((body) => !("scheduleMinutes" in body))).toBe(true);
});

// D-35 수용 기준: 변동 감지 화면에서 소스의 수집을 지금 돌리고 (바뀐 것만, 적용일은 오늘), 결과를 한국어로 본다.
// 소스 화면의 수집 이력은 결과를 배지로, 까닭을 코드만이 아니라 무엇을 하면 되는지의 글로 보인다.
test("소스의 수집을 지금 돌리면 결과가 한국어로 나오고, 수집 이력에 그 줄이 배지와 함께 남는다", async ({ context, page }) => {
  await login(context, E2E_OTHER_USER);
  await choose(page);
  const row = page.getByTestId("source-collector").locator(`li[data-source-name="${SOURCE}"]`);
  // 지금 돌리기는 적용일을 받지 않는다: 적용일을 정하지 않아도 누를 수 있다.
  const run = row.getByRole("button", { name: "지금 돌리기" });
  await expect(run).toBeEnabled();
  await run.click();
  const result = row.getByTestId("collector-run-result");
  await expect(result).toBeVisible();
  // 표가 그대로이면 바뀐 것이 없고, 처음이면 판이 생긴다 (띄워 둔 서버를 다시 써도 되도록 둘 다 받는다).
  await expect(result.locator(".badge")).toHaveText(/^(판이 생김|바뀐 것 없음)$/);
  await expect(result).toContainText(/읽은 행 \d+/);

  // 수집 이력: 맨 위의 줄이 방금 돌린 것이다 (내가 돌렸다).
  await page.goto("/sources");
  await page.getByLabel("Pack").selectOption(PACK);
  await page.locator(`tr[data-source-name="${SOURCE}"]`).getByRole("button", { name: "수집 이력", exact: true }).click();
  const first = page.getByTestId("source-runs").locator("tbody tr").first();
  await expect(first.getByTestId("run-actor")).toHaveText(E2E_OTHER_USER.loginId);
  await expect(first.getByTestId("run-outcome").locator(".badge")).toHaveText(/^(판이 생김|바뀐 것 없음)$/);
});

test("읽어 오지 못한 수집은 까닭을 코드와 함께 무엇을 하면 되는지의 글로 보인다", async ({ context, page }) => {
  await login(context, E2E_OTHER_USER);
  const run = (seq: number, outcome: string, reasonCode: string | null) => ({
    sourceId: "지어낸-소스", seq, trigger: "SCHEDULED", startedAt: "2026-03-01T00:00:00Z", outcome, mode: null,
    rowCount: null, incrementCount: null, changeCount: null, deferredCount: null, editionId: null, reasonCode, actor: "token:지어낸",
  });
  // 서버의 답을 지어낸다: 밖의 데이터베이스가 느리거나 닿지 않는 일을 시험용 서버로는 만들 수 없다.
  await page.route("**/api/v1/source-collection-runs*", (route) =>
    route.fulfill({
      json: {
        sourceId: "지어낸-소스", total: 3, offset: 0, limit: 50,
        runs: [run(3, "FAILED", "COLLECTION_TIMEOUT"), run(2, "REJECTED", "지어낸_모르는_코드"), run(1, "SKIPPED", null)],
      },
    }),
  );
  await page.goto("/sources");
  await page.getByLabel("Pack").selectOption(PACK);
  await page.locator(`tr[data-source-name="${SOURCE}"]`).getByRole("button", { name: "수집 이력", exact: true }).click();
  const rows = page.getByTestId("source-runs").locator("tbody tr");
  await expect(rows).toHaveCount(3);
  // 아는 코드: 무엇이 일어났고 무엇을 하면 되는지.
  await expect(rows.nth(0).getByTestId("run-outcome").locator('.badge[data-tone="hot"]')).toHaveText("읽어 오지 못함");
  await expect(rows.nth(0).getByTestId("run-reason")).toContainText("제한 시간");
  await expect(rows.nth(0).getByTestId("run-reason")).toContainText("COLLECTION_TIMEOUT");
  // 모르는 코드: 코드를 그대로 보이고 어디서 까닭을 볼 수 있는지 알린다.
  await expect(rows.nth(1).getByTestId("run-reason")).toContainText("지어낸_모르는_코드");
  await expect(rows.nth(1).getByTestId("run-reason")).toContainText("올리지 않고 돌려 보기");
  // 까닭이 없는 줄에는 까닭의 글이 없다.
  await expect(rows.nth(2).getByTestId("run-reason")).toHaveCount(0);
  await expect(rows.nth(2).getByTestId("run-outcome").locator(".badge")).toHaveText("다른 수집이 돌고 있어 건너뜀");
});
