import { expect, test } from "./fixtures";

// D-33 수용 기준: 마지막에 본 Pack 을 기억해, Pack 을 고르는 화면이 주소에 Pack 없이 열리면 그 Pack 으로 열린다.
// 기억은 이 브라우저의 것이다. 시험마다 브라우저의 저장이 비어 있으므로 다른 시험은 앞과 같이 고르지 않은 채로 연다.

const PACK = "e2e-actions";

test("한 화면에서 고른 Pack 으로 다른 화면들이 열린다", async ({ page }) => {
  // 처음에는 기억한 것이 없다: 고르지 않은 채로 열린다.
  await page.goto("/glossary");
  await expect(page.getByLabel("Pack", { exact: true })).toHaveValue("");

  // 용어 사전에서 고른다 (이 화면은 주소에 Pack 을 두지 않는다: 그래도 기억한다).
  await page.getByLabel("Pack", { exact: true }).selectOption(PACK);
  await expect(page.getByTestId("glossary")).toHaveAttribute("data-pack-id", PACK);

  await page.goto("/changes");
  await expect(page.getByLabel("Pack", { exact: true })).toHaveValue(PACK);
  await expect(page).toHaveURL(/packId=e2e-actions/);
  await expect(page.getByRole("region", { name: "변동 이벤트" })).toBeVisible();

  await page.goto("/actions");
  await expect(page.getByLabel("Pack", { exact: true })).toHaveValue(PACK);
  await expect(page.getByRole("table", { name: "조치 목록" })).toBeVisible();

  await page.goto("/pack-definition");
  await expect(page.getByLabel("Pack", { exact: true })).toHaveValue(PACK);
  await expect(page.getByTestId("rule-enabled").first()).toBeVisible();

  await page.goto("/relations");
  await expect(page.getByRole("region", { name: "개체 찾기" }).getByLabel("Pack")).toHaveValue(PACK);
  await expect(page.getByLabel("전체를 볼 Pack")).toHaveValue(PACK);

  await page.goto("/glossary");
  await expect(page.getByLabel("Pack", { exact: true })).toHaveValue(PACK);

  await page.goto("/dashboard");
  await expect(page.getByLabel("Pack", { exact: true })).toHaveValue(PACK);
});

test("화면에서 고르지 않음으로 돌리면 그 화면은 되돌아가지 않고, 주소에 적힌 Pack 이 기억한 것보다 앞선다", async ({ page }) => {
  await page.goto(`/actions?packId=${PACK}`);
  await expect(page.getByRole("table", { name: "조치 목록" })).toBeVisible();

  await page.goto("/pack-definition");
  await expect(page.getByLabel("Pack", { exact: true })).toHaveValue(PACK);
  await page.getByLabel("Pack", { exact: true }).selectOption("");
  await expect(page.getByLabel("Pack", { exact: true })).toHaveValue("");

  // 주소에 다른 Pack 이 적혀 있으면 그것으로 열린다.
  await page.goto("/changes?packId=e2e-failed");
  await expect(page.getByLabel("Pack", { exact: true })).toHaveValue("e2e-failed");
});
