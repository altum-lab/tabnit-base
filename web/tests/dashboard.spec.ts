import { expect, test } from "./fixtures";

// D-30 수용 기준: 대시보드가 고른 Pack 의 변동, 조치의 수와 최근의 변동과 판을 한 화면에 보인다.
// 수는 서버의 목록 API 가 준 전체 수 (total) 그대로다: 화면은 세지 않는다. 수를 누르면 그 조건의 화면으로 간다.

const PACK = "e2e-actions";

test("대시보드가 메뉴의 맨 위에 있고, 고른 Pack 의 수가 서버가 준 전체 수와 같다", async ({ page, request }) => {
  const total = async (path: string, query: Record<string, string>) => {
    const response = await request.get(`${path}?${new URLSearchParams({ packId: PACK, limit: "1", ...query })}`);
    expect(response.status(), path).toBe(200);
    return String((await response.json()).total);
  };

  await page.goto("/dashboard");
  await expect(page.getByRole("heading", { name: "대시보드", level: 1 })).toBeVisible();
  const menu = page.getByRole("navigation", { name: "화면" });
  await expect(menu.getByRole("link").first()).toHaveText("대시보드");
  await expect(menu.getByRole("link", { name: "대시보드" })).toHaveAttribute("aria-current", "page");

  await page.getByLabel("Pack", { exact: true }).selectOption(PACK);
  await expect(page).toHaveURL(/packId=e2e-actions/);

  const stat = (name: string) => page.getByTestId(`stat-${name}`);
  await expect(stat("change-events")).toHaveText(await total("/api/v1/change-events", {}));
  await expect(stat("processed")).toHaveText(await total("/api/v1/change-events", { status: "PROCESSED" }));
  await expect(stat("failed")).toHaveText(await total("/api/v1/change-events", { status: "FAILED" }));
  await expect(stat("actions-pending")).toHaveText(await total("/api/v1/actions", { status: "PENDING" }));
  await expect(stat("actions-confirmed")).toHaveText(await total("/api/v1/actions", { status: "CONFIRMED" }));
  await expect(stat("actions-done")).toHaveText(await total("/api/v1/actions", { status: "DONE" }));
  await expect(stat("editions")).toHaveText(await total("/api/v1/editions", {}));

  // 최근의 변동 이벤트: 서버가 준 차례의 앞 다섯.
  const events = await (await request.get(`/api/v1/change-events?${new URLSearchParams({ packId: PACK, limit: "5" })}`)).json();
  const rows = page.getByRole("table", { name: "최근의 변동 이벤트" }).locator("tbody tr");
  await expect(rows).toHaveCount(events.changes.length);
  expect(await rows.evaluateAll((list) => list.map((row) => row.getAttribute("data-change-event-id")))).toEqual(
    events.changes.map((change: { changeEventId: string }) => change.changeEventId),
  );
  // 최근에 받은 판.
  const editions = await (await request.get(`/api/v1/editions?${new URLSearchParams({ packId: PACK, limit: "5" })}`)).json();
  await expect(page.getByRole("table", { name: "최근에 받은 판" }).locator("tbody tr")).toHaveCount(editions.editions.length);

  // 수를 누르면 그 조건의 화면으로 간다.
  await page.getByRole("link", { name: /대기 조치/ }).click();
  await expect(page).toHaveURL(/\/actions\?/);
  await expect(page).toHaveURL(/packId=e2e-actions/);
  await expect(page).toHaveURL(/status=PENDING/);
  await expect(page.getByRole("heading", { name: "조치", level: 1 })).toBeVisible();
});

test("Pack 을 고르지 않으면 수를 묻지 않고 고르라고 알린다", async ({ page }) => {
  await page.goto("/dashboard");
  await expect(page.getByLabel("Pack", { exact: true })).toBeVisible();
  await expect(page.getByTestId("dashboard-guide")).toBeVisible();
  await expect(page.getByTestId("stat-change-events")).toHaveCount(0);
});

// D-32: 마지막에 본 Pack 을 이 브라우저가 기억한다. 주소에 Pack 이 없이 대시보드를 열면 그 Pack 으로 연다.
test("다른 화면에서 본 Pack 을 기억해 대시보드가 그 Pack 으로 열린다", async ({ page }) => {
  await page.goto(`/actions?packId=${PACK}`);
  await expect(page.getByRole("table", { name: "조치 목록" })).toBeVisible();

  await page.goto("/");
  await expect(page).toHaveURL(/\/dashboard\?packId=e2e-actions$/);
  await expect(page.getByLabel("Pack", { exact: true })).toHaveValue(PACK);
  await expect(page.getByTestId("stat-change-events")).toBeVisible();

  // 고르지 않음으로 돌리면 잊는다: 다시 열어도 고르라고 알린다.
  await page.getByLabel("Pack", { exact: true }).selectOption("");
  await expect(page.getByTestId("dashboard-guide")).toBeVisible();
  await page.goto("/dashboard");
  await expect(page.getByTestId("dashboard-guide")).toBeVisible();
  await expect(page).toHaveURL(/\/dashboard$/);
});

test("기억한 Pack 이 더 없으면 쓰지 않는다", async ({ page }) => {
  await page.goto("/actions?packId=없는-pack");
  await expect(page.getByRole("heading", { name: "조치", level: 1 })).toBeVisible();
  await page.goto("/dashboard");
  await expect(page.getByTestId("dashboard-guide")).toBeVisible();
  await expect(page).toHaveURL(/\/dashboard$/);
});
