import { test as base, expect } from "@playwright/test";
import { E2E_OTHER_USER, login } from "./fixtures";

// D-28 수용 기준: 나머지 화면의 상태의 말에도 배지가 입혀진다. 말은 그대로이고 뜻에 따라 색이 다르다.
// 색의 값과 명암비는 모양 시험 (look.spec.ts)이 같은 배지에서 잰다. 여기서는 화면마다 배지가 놓였는지와 그 색의 이름을 본다.

base("감사 기록, 사용자, Pack 정의, 조치의 이력에 상태의 배지가 있다", async ({ browser, baseURL }) => {
  const context = await browser.newContext({ baseURL });
  await login(context, E2E_OTHER_USER);
  const page = await context.newPage();

  // 감사 기록: 결과. 성공은 초록, 시작은 색이 없다.
  await page.goto("/audit");
  const audit = page.getByRole("table", { name: "감사 기록" });
  await expect(audit).toBeVisible();
  await expect(audit.locator('.badge[data-tone="ok"]', { hasText: "성공" }).first()).toBeVisible();
  await expect(audit.locator('.badge[data-tone="neutral"]', { hasText: "시작" }).first()).toBeVisible();

  // 사용자: 비밀번호를 스스로 정했는지. 로그인이 막히지 않은 사람의 칸은 말만 있다 (배지는 막혔을 때만).
  await page.goto("/users");
  const mine = page.locator(`tr[data-user-id="${E2E_OTHER_USER.loginId}"]`);
  await expect(mine.getByTestId("user-password").locator(".badge")).toHaveText("스스로 정함");
  await expect(mine.getByTestId("user-locked")).toHaveText("아님");
  await expect(mine.getByTestId("user-locked").locator(".badge")).toHaveCount(0);

  // Pack 정의: 규칙이 켜져 있는지.
  await page.goto("/pack-definition");
  await page.getByLabel("Pack", { exact: true }).selectOption("e2e-actions");
  const enabled = page.getByTestId("rule-enabled").first();
  await expect(enabled).toHaveText("켜짐");
  await expect(enabled.locator('.badge[data-tone="ok"]')).toBeVisible();
  // 적재 이력: 처음 적재했는지 고쳐 적재했는지.
  await expect(page.getByTestId("load-outcome").first().locator(".badge")).toBeVisible();

  await context.close();
});

// D-29: 남은 곳. 묶어 본 조치의 상태마다의 수, 용어 사전의 종류.
base("묶어 본 조치의 수와 용어 사전의 종류에 배지가 있다", async ({ browser, baseURL }) => {
  const context = await browser.newContext({ baseURL });
  await login(context, E2E_OTHER_USER);
  const page = await context.newPage();

  // 묶어 본 조치: 상태마다의 수가 배지 하나씩이다. 칸의 글자는 그대로다 ("대기 5" 처럼 말과 수).
  await page.goto("/actions?packId=e2e-actions");
  await expect(page.getByRole("table", { name: "조치 목록" })).toBeVisible();
  await page.getByLabel("묶어 보기").click();
  await expect(page.getByLabel("묶어 보기")).toBeChecked();
  const counts = page.getByTestId("group-statuses").first();
  await expect(counts).toBeVisible();
  await expect(counts).toHaveText(/^대기 \d+$/);
  await expect(counts.locator('.badge[data-tone="warn"]')).toHaveText(/^대기 \d+$/);

  // 용어 사전: 종류.
  await page.goto("/glossary");
  await page.getByLabel("Pack", { exact: true }).selectOption("e2e-actions");
  const kind = page.getByRole("table").first().locator("tbody tr td").first();
  await expect(kind.locator(".badge")).toBeVisible();

  await context.close();
});
