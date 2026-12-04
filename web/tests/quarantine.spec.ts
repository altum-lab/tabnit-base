import type { Page } from "@playwright/test";
import { expect, test } from "./fixtures";

// C-22 수용 기준: 점수가 기준에 못 미치는 행은 넣지 않고 격리한다. 관리자가 판정한다. 풀린 행은 변경 묶음으로 들어온다.
//
// 변동 감지 화면에서 판을 올리고, "격리된 행"에서 승인하고 반려한다. 서버의 시험용 실행이 적재해 둔 Pack (e2e-quality:
// 시험용 Pack 의 사본에 운영지침 목록의 격리의 기준 0.85 를 적은 것)을 쓴다. 그 Pack 의 제약: 운영지침은 제목이 있어야
// 하고 점검 주기는 1 이상이다. 파일의 내용은 지어낸 값이고 실행마다 다르다 (띄워 둔 서버를 다시 써도 된다).

const PACK_ID = "e2e-quality";
const INPUT_SOURCE = "guideline";
const HEADER = "지침번호,제목,점검주기일";

function csv(...rows: string[]) {
  return Buffer.from([HEADER, ...rows].join("\n") + "\n", "utf-8");
}

function nextDay(date: string) {
  const next = new Date(`${date}T00:00:00Z`);
  next.setUTCDate(next.getUTCDate() + 1);
  return next.toISOString().slice(0, 10);
}

async function choose(page: Page) {
  await page.goto("/changes");
  await page.getByLabel("Pack").selectOption(PACK_ID);
  await page.getByLabel("입력 자료").selectOption(INPUT_SOURCE);
  await expect(page.getByTestId("latest-edition")).toBeVisible();
}

async function laterDate(page: Page) {
  const latest = page.getByTestId("latest-effective-date");
  return (await latest.count()) > 0 ? nextDay((await latest.textContent()) ?? "") : "2026-01-01";
}

async function fill(page: Page, effectiveDate: string, name: string, content: Buffer) {
  await page.getByLabel("적용일").fill(effectiveDate);
  await page.getByLabel("파일").setInputFiles({ name, mimeType: "text/csv", buffer: content });
}

test("기준에 못 미치는 행은 격리되고, 승인하면 들어오고, 반려하면 들어오지 않는다", async ({ page }) => {
  const run = Date.now();
  await choose(page);
  const date = await laterDate(page);
  // 한 행은 지켰고, 한 행은 점검 주기가 0 이고 (0.50), 한 행은 제목도 없다 (0.00).
  const content = csv(`Q-${run}-1,지킨 지침 ${run},30`, `Q-${run}-2,주기가 틀린 지침 ${run},0`, `Q-${run}-3,,0`);

  // 돌려 보면 올리면 격리될 행과 점수가 보인다.
  await fill(page, date, "지침.csv", content);
  await page.getByRole("button", { name: "올리지 않고 돌려 보기" }).click();
  const trial = page.getByRole("region", { name: "돌려 본 결과" });
  await expect(trial.getByTestId("trial-outcome")).toContainText("저장하지 않았습니다");
  await expect(trial.getByTestId("quarantined-summary").locator("tbody tr")).toHaveCount(2);
  await expect(trial.getByTestId("quarantined-summary").locator('tr[data-row-no="3"]')).toContainText("0.50");

  // 올린다: 한 행만 받아들이고 두 행을 격리한다.
  await page.getByRole("button", { name: "올리기" }).click();
  const result = page.getByRole("region", { name: "올린 결과" });
  await expect(result.getByTestId("outcome")).toContainText("받아들인 항목 1개");
  const summary = result.getByTestId("quarantined-summary");
  await expect(summary.locator("tbody tr")).toHaveCount(2);
  await expect(summary.locator('tr[data-row-no="3"]')).toContainText(`Q-${run}-2`);
  await expect(summary.locator('tr[data-row-no="3"]')).toContainText("0.50");
  await expect(summary.locator('tr[data-row-no="3"]')).toContainText("0.85");
  await expect(summary.locator('tr[data-row-no="4"]')).toContainText("0.00");
  await expect(result.getByText("격리했습니다").first()).toBeVisible();

  // 격리된 행의 목록: 그 행의 값과 판정의 단추.
  const quarantined = page.getByTestId("quarantined");
  const second = quarantined.locator("tbody tr", { hasText: `Q-${run}-2` });
  const third = quarantined.locator("tbody tr", { hasText: `Q-${run}-3` });
  await expect(second).toContainText("판정을 기다림");
  await expect(second).toContainText("0.50 / 0.85");
  await expect(second).toContainText("점검주기일: 0");
  await expect(third).toContainText("(빈 칸)");

  // 승인한다: 그 행이 들어오고 변동이 생긴다. 판정을 기다리는 목록에서 빠진다.
  await quarantined.getByLabel("판정의 사유").fill(`현장에서 확인했다 ${run}`);
  await second.getByRole("button", { name: "승인해 넣기" }).click();
  await expect(quarantined.getByTestId("quarantine-decision-result")).toContainText("승인해 넣었습니다");
  await expect(quarantined.getByTestId("quarantine-decision-result")).toContainText("변동 이벤트");
  await expect(quarantined.locator("tbody tr", { hasText: `Q-${run}-2` })).toHaveCount(0);
  // 넣은 판이 지난 판의 목록에 변경 묶음으로 보인다: 적용일은 격리된 판의 것이다.
  await expect(page.getByTestId("latest-effective-date")).toHaveText(date);

  // 반려한다: 들어오지 않는다.
  await third.getByRole("button", { name: "반려" }).click();
  await expect(quarantined.getByTestId("quarantine-decision-result")).toContainText("반려했습니다");
  await expect(quarantined.getByTestId("quarantined-empty")).toContainText("판정을 기다리는 격리된 행이 없습니다");

  // 판정한 행도 본다: 누가 왜 판정했는지와 상태. 단추는 없다.
  await quarantined.getByLabel("판정을 기다리는 행만 보기").uncheck();
  const approved = quarantined.locator("tbody tr", { hasText: `Q-${run}-2` });
  await expect(approved).toContainText("승인해 넣음");
  await expect(approved).toContainText(`현장에서 확인했다 ${run}`);
  await expect(approved.getByRole("button")).toHaveCount(0);
  await expect(quarantined.locator("tbody tr", { hasText: `Q-${run}-3` })).toContainText("반려");
});

test("새 판에서 고쳐져 온 행은 들어가고, 앞 판의 판정하지 않은 격리는 닫힌다", async ({ page }) => {
  const run = Date.now();
  await choose(page);
  const first = await laterDate(page);
  await fill(page, first, "지침 가.csv", csv(`R-${run}-1,지킨 지침 ${run},30`, `R-${run}-2,주기가 틀린 지침 ${run},0`));
  await page.getByRole("button", { name: "올리기" }).click();
  await expect(page.getByTestId("latest-effective-date")).toHaveText(first);
  const quarantined = page.getByTestId("quarantined");
  await expect(quarantined.locator("tbody tr", { hasText: `R-${run}-2` })).toContainText("판정을 기다림");

  // 고친 파일을 다음 판으로 올린다.
  const second = nextDay(first);
  await fill(page, second, "지침 나.csv", csv(`R-${run}-1,지킨 지침 ${run},30`, `R-${run}-2,주기를 고친 지침 ${run},60`));
  await page.getByRole("button", { name: "올리기" }).click();
  const result = page.getByRole("region", { name: "올린 결과" });
  await expect(result.getByTestId("outcome")).toContainText("받아들인 항목 2개");
  await expect(result.getByTestId("quarantined-summary")).toHaveCount(0);

  await expect(quarantined.getByTestId("quarantined-empty")).toBeVisible();
  await quarantined.getByLabel("판정을 기다리는 행만 보기").uncheck();
  const closed = quarantined.locator("tbody tr", { hasText: `R-${run}-2` });
  await expect(closed).toContainText("뒤의 투입이 다시 판단해 닫힘");
  await expect(closed.getByRole("button")).toHaveCount(0);
});

// C-29 수용 기준: 판정할 때 "다음에도 이렇게"를 고르면 다음 판에서 같은 행에 그 판정이 자동으로 적용되고, 어느 판정에서
// 왔는지가 남는다. 남긴 판정을 보고 끌 수 있다 (D2 AD-531).
test("판정을 남기면 같은 행이 다시 왔을 때 자동으로 처리되고, 남긴 판정을 보고 끌 수 있다", async ({ page }) => {
  const run = Date.now();
  await choose(page);
  const first = await laterDate(page);
  const rows = [`S-${run}-1,지킨 지침 ${run},30`, `S-${run}-2,주기가 틀린 지침 ${run},0`, `S-${run}-3,,0`];
  await fill(page, first, "지침 가.csv", csv(...rows));
  await page.getByRole("button", { name: "올리기" }).click();
  await expect(page.getByTestId("latest-effective-date")).toHaveText(first);
  const quarantined = page.getByTestId("quarantined");

  // 둘째 행은 승인을, 셋째 행은 반려를 남긴다.
  await quarantined.getByLabel("다음에도 이렇게").check();
  await quarantined.locator("tbody tr", { hasText: `S-${run}-2` }).getByRole("button", { name: "승인해 넣기" }).click();
  await expect(quarantined.getByTestId("quarantine-decision-result")).toContainText("이 판정을 남겼습니다");
  // 남기는 것은 판정마다 다시 고른다.
  await expect(quarantined.getByLabel("다음에도 이렇게")).not.toBeChecked();
  await quarantined.getByLabel("다음에도 이렇게").check();
  await quarantined.locator("tbody tr", { hasText: `S-${run}-3` }).getByRole("button", { name: "반려" }).click();
  await expect(quarantined.getByTestId("quarantine-decision-result")).toContainText("이 판정을 남겼습니다");

  // 남긴 판정의 목록에 둘이 보인다.
  const rules = page.getByTestId("quarantine-rules");
  const approveRule = rules.locator("tbody tr", { hasText: `S-${run}-2` });
  const rejectRule = rules.locator("tbody tr", { hasText: `S-${run}-3` });
  await expect(approveRule.getByTestId("rule-decision")).toHaveText("다음에도 넣는다");
  await expect(rejectRule.getByTestId("rule-decision")).toHaveText("다음에도 넣지 않는다");
  await expect(approveRule.getByTestId("rule-state")).toContainText("켜짐");

  // 다음 판: 같은 두 행이 그대로 왔다. 판정을 기다리는 행이 생기지 않고, 올린 결과에 자동으로 처리했다고 나온다.
  await page.getByLabel("적용일").fill(await laterDate(page));
  await page.getByLabel("파일").setInputFiles({
    name: "지침 나.csv",
    mimeType: "text/csv",
    buffer: csv(`S-${run}-1,고친 지침 ${run},30`, rows[1] ?? "", rows[2] ?? ""),
  });
  await page.getByRole("button", { name: "올리기" }).click();
  const result = page.getByRole("region", { name: "올린 결과" });
  const summary = result.getByTestId("quarantined-summary");
  await expect(summary.locator("tbody tr")).toHaveCount(2);
  await expect(summary.locator("tbody tr").nth(0)).toContainText("남긴 판정으로 자동 승인");
  await expect(summary.locator("tbody tr").nth(1)).toContainText("남긴 판정으로 자동 반려");
  await expect(quarantined.getByTestId("quarantined-empty")).toBeVisible();
  await quarantined.getByLabel("판정을 기다리는 행만 보기").uncheck();
  const auto = quarantined.locator('tbody tr[data-status="AUTO_APPROVED"]', { hasText: `S-${run}-2` });
  await expect(auto).toContainText("남긴 판정으로 자동 승인");
  await expect(auto.getByTestId("row-rule")).toContainText("남긴 판정");
  await expect(auto.getByRole("button")).toHaveCount(0);
  await expect(approveRule.getByTestId("rule-applied")).toHaveText("1");

  // 승인의 것을 끈다: 누가 껐는지가 보이고 단추가 없어진다.
  await approveRule.getByRole("button", { name: "끄기" }).click();
  await expect(approveRule.getByTestId("rule-state")).toContainText("꺼짐");
  await expect(approveRule.getByRole("button", { name: "끄기" })).toHaveCount(0);
  await expect(rejectRule.getByRole("button", { name: "끄기" })).toHaveCount(1);
});
