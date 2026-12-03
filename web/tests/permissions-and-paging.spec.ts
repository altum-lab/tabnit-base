import type { Page } from "@playwright/test";
import { expect, test } from "./fixtures";

// D-25 수용 기준.
// (1) 판 올리기와 조치 결정의 칸은 그 권한이 있는 사람에게만 보인다. 가리는 것은 편의다: 권한은 서버가 확인한다 (API 시험).
//     화면은 서버가 준 내 정보의 permissions 로 가린다. 여기서는 그 답의 권한을 줄여 화면이 어떻게 그리는지 본다
//     (시험용 서버의 사용자는 둘뿐이고 둘 다 이 권한을 갖는다).
// (2) 조회 시점을 비운 채 쪽을 넘기면 첫 답의 조회 시점을 그대로 보낸다 (D7 2절 "나눠 주기": 쪽마다 날짜가 달라지지 않게).

const PACK = "e2e-actions";

async function withPermissions(page: Page, permissions: string[]) {
  await page.route("**/api/v1/session", async (route) => {
    if (route.request().method() !== "GET") {
      return route.fallback();
    }
    const response = await route.fetch();
    await route.fulfill({ response, json: { ...(await response.json()), permissions } });
  });
}

test("판 올리기 권한이 없으면 올리는 칸이 없고 까닭을 알리며, 목록은 그대로 본다", async ({ page }) => {
  await withPermissions(page, ["READ", "ACTION_DECIDE"]);
  await page.goto(`/changes?packId=${PACK}`);
  await expect(page.getByLabel("Pack", { exact: true })).toHaveValue(PACK);
  await expect(page.getByRole("region", { name: "변동 이벤트" })).toBeVisible();
  await expect(page.getByTestId("upload-not-allowed")).toBeVisible();
  await expect(page.getByRole("button", { name: "올리기" })).toHaveCount(0);
  await expect(page.getByRole("button", { name: "올리지 않고 돌려 보기" })).toHaveCount(0);
  await expect(page.getByLabel("파일")).toHaveCount(0);
});

test("조치 결정 권한이 없으면 상태를 바꾸는 칸과 담당자를 바꾸는 칸과 묶음의 단추가 없고 까닭을 알린다", async ({ page }) => {
  await withPermissions(page, ["READ", "EDITION_WRITE"]);
  await page.goto(`/actions?packId=${PACK}`);
  const table = page.getByRole("table", { name: "조치 목록" });
  await table.getByRole("button", { name: "근거와 이력 보기" }).first().click();
  // 근거와 이력은 그대로 본다.
  await expect(page.getByRole("region", { name: "근거 경로" }).first()).toBeVisible();
  await expect(page.getByTestId("decide-not-allowed").first()).toBeVisible();
  await expect(page.getByRole("button", { name: "확정", exact: true })).toHaveCount(0);
  await expect(page.getByTestId("assign-not-allowed").first()).toBeVisible();
  await expect(page.getByRole("button", { name: "담당자 바꾸기" })).toHaveCount(0);

  await page.getByLabel("묶어 보기").click();
  const groups = page.getByRole("table", { name: "조치 묶음 목록" });
  await expect(groups).toBeVisible();
  await expect(groups.getByRole("button", { name: /확정$/ })).toHaveCount(0);
  await expect(groups.getByRole("button", { name: "조치 보기" }).first()).toBeVisible();
});

test("권한이 있으면 그 칸들이 그대로 있다", async ({ page }) => {
  await page.goto(`/changes?packId=${PACK}`);
  await expect(page.getByRole("button", { name: "올리기" })).toBeVisible();
  await expect(page.getByTestId("upload-not-allowed")).toHaveCount(0);
  await page.goto(`/actions?packId=${PACK}`);
  await page.getByRole("table", { name: "조치 목록" }).getByRole("button", { name: "근거와 이력 보기" }).first().click();
  await expect(page.getByRole("button", { name: "확정", exact: true }).first()).toBeVisible();
  await expect(page.getByTestId("decide-not-allowed")).toHaveCount(0);
});

// 쪽을 넘기는 요청의 주소에서 조회 시점을 읽는다.
function asOfOf(url: string) {
  return new URL(url).searchParams.get("asOf");
}

test("개체 찾기: 조회 시점을 비운 채 다음 쪽을 받으면 첫 답의 조회 시점을 보낸다", async ({ page }) => {
  await page.goto("/relations");
  const picker = page.getByRole("region", { name: "개체 찾기" });
  await picker.getByLabel("Pack", { exact: true }).selectOption("e2e-wide");
  const [first] = await Promise.all([
    page.waitForResponse((response) => response.url().includes("/api/v1/entities?") && response.status() === 200),
    picker.getByRole("button", { name: "찾기" }).click(),
  ]);
  expect(asOfOf(first.url()), "첫 요청은 조회 시점을 보내지 않는다").toBeNull();
  const answered = (await first.json()).asOf as string;

  const [second] = await Promise.all([
    page.waitForRequest((request) => request.url().includes("/api/v1/entities?") && request.url().includes("offset=50")),
    picker.getByTestId("pager").getByRole("button").last().click(),
  ]);
  expect(asOfOf(second.url())).toBe(answered);
});

test("제약의 위반: 조회 시점을 비운 채 다음 쪽을 받으면 첫 답의 조회 시점을 보낸다", async ({ page }) => {
  const asked: string[] = [];
  await page.route("**/api/v1/constraint-violations?*", (route) => {
    asked.push(route.request().url());
    const offset = Number(new URL(route.request().url()).searchParams.get("offset") ?? "0");
    return route.fulfill({
      json: {
        packId: PACK, asOf: "2026-04-01", checked: true, maxRows: 200000, entityCount: 3, relationCount: 2, valueCount: 5,
        total: 120, offset, limit: 50,
        violations: [{ severity: "WARNING", entity: null, pathKind: "NONE", pathName: null, pathLabel: null, value: null,
          valueEntity: null, constraintKind: "Or", constraintName: "지어낸제약", message: `지어낸 문구 ${offset}.` }],
      },
    });
  });
  await page.goto(`/changes?packId=${PACK}`);
  const section = page.getByRole("region", { name: "제약의 위반" });
  await expect(section.getByText("지어낸 문구 0.")).toBeVisible();
  expect(asOfOf(asked[0]!), "첫 요청은 조회 시점을 보내지 않는다").toBeNull();
  await section.getByTestId("pager").getByRole("button").last().click();
  await expect(section.getByText("지어낸 문구 50.")).toBeVisible();
  expect(asOfOf(asked[asked.length - 1]!)).toBe("2026-04-01");
});

test("개체로 영향 묻기: 조회 시점을 비운 채 다음 쪽을 받으면 첫 답의 조회 시점을 보낸다", async ({ page }) => {
  const asked: string[] = [];
  await page.route("**/api/v1/impact?*", async (route) => {
    asked.push(route.request().url());
    const response = await route.fetch();
    const json = await response.json();
    // 쪽이 더 있는 것처럼 전체 수를 늘린다: 시험용 자료의 영향 대상은 한 쪽에 다 든다.
    await route.fulfill({ response, json: response.status() === 200 ? { ...json, total: 120 } : json });
  });
  await page.goto("/impact");
  const asker = page.getByRole("region", { name: "개체로 영향 묻기" });
  await asker.getByLabel("출발 개체의 id").fill("e2e-actions|운영지침|G-01");
  const [first] = await Promise.all([
    page.waitForResponse((response) => response.url().includes("/api/v1/impact?") && response.status() === 200),
    asker.getByRole("button", { name: "영향 묻기" }).click(),
  ]);
  expect(asOfOf(first.url()), "첫 요청은 조회 시점을 보내지 않는다").toBeNull();
  const answered = (await first.json()).asOf as string;
  const [second] = await Promise.all([
    page.waitForResponse((response) => response.url().includes("/api/v1/impact?") && response.url().includes("offset=")),
    asker.getByTestId("pager").getByRole("button").last().click(),
  ]);
  expect(asOfOf(second.url())).toBe(answered);
  expect(asked.length).toBe(2);
  // 지어낸 답을 그만 끼운다: 시험이 끝난 뒤에 남은 요청이 닫힌 답을 읽지 않게 한다.
  await page.unrouteAll({ behavior: "wait" });
});
