import type { Page } from "@playwright/test";
import { expect, test } from "./fixtures";

// C-17 수용 기준: 파일을 올리지 않고 매핑에 돌려, 받아들일 항목과 행마다의 알림을 본다. 결과가 실제로 올렸을 때와 같다.
//
// 변동 감지 화면의 판 올리기 칸에서 "올리지 않고 돌려 보기"를 누른다. 서버의 시험용 실행이 적재해 둔 시험용 Pack 의
// 사본(e2e-changes)을 쓴다. 파일의 내용은 지어낸 값이고 실행마다 다르다 (띄워 둔 서버를 다시 써도 된다).

const PACK_ID = "e2e-changes";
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

const TRY = "올리지 않고 돌려 보기";

test("돌려 보면 저장하지 않았다고 알리고, 이어서 올리면 받아들인 항목과 알림이 돌려 본 것과 같다", async ({ page }) => {
  const run = Date.now();
  await choose(page);
  // 바탕이 될 판을 올린다.
  const first = await laterDate(page);
  await fill(page, first, "지침 가.csv", csv(`G-01,돌려 보기의 바탕 ${run},30`, `G-02,없어질 지침 ${run},90`));
  await page.getByRole("button", { name: "올리기" }).click();
  await expect(page.getByTestId("outcome")).toContainText("새 판을 받아들였습니다");
  await expect(page.getByTestId("latest-effective-date")).toHaveText(first);

  // G-01 을 고치고, G-02 를 빼고, G-03 을 더하고, 한 행은 번호가 비었다.
  const second = nextDay(first);
  const content = csv(`G-01,돌려 보기의 바탕 ${run},14`, `G-03,새 지침 ${run},60`, `,번호가 없는 지침 ${run},30`);
  await fill(page, second, "지침 나.csv", content);
  await page.getByRole("button", { name: TRY }).click();

  const trial = page.getByRole("region", { name: "돌려 본 결과" });
  const outcome = trial.getByTestId("trial-outcome");
  await expect(outcome).toContainText("저장하지 않았습니다");
  await expect(outcome).toContainText("받아들일 항목 2");
  await expect(outcome).toContainText("추가 1, 변경 1, 삭제 1");
  const trialNotices = trial.getByRole("table", { name: "돌려 본 알림" }).locator("tbody tr");
  await expect(trialNotices).toHaveCount(1);
  await expect(trialNotices.first()).toContainText("4번째 행을 건너뛰었습니다");
  await expect(trialNotices.first()).toContainText("SKIPPED_ROW, BLANK_KEY");
  const shown = await trialNotices.allInnerTexts();
  // 아무것도 올라가지 않았다: 지금의 판이 그대로이고 올린 결과는 앞의 것이다.
  await expect(page.getByTestId("latest-effective-date")).toHaveText(first);
  await page.reload();
  await page.getByLabel("Pack").selectOption(PACK_ID);
  await page.getByLabel("입력 자료").selectOption(INPUT_SOURCE);
  await expect(page.getByTestId("latest-effective-date")).toHaveText(first);

  // 같은 파일을 실제로 올린다.
  await fill(page, second, "지침 나.csv", content);
  await page.getByRole("button", { name: "올리기" }).click();

  await expect(page.getByTestId("outcome")).toContainText("새 판을 받아들였습니다");
  await expect(page.getByTestId("outcome")).toContainText("받아들인 항목 2");
  const uploaded = page.getByRole("table", { name: "투입의 알림" }).locator("tbody tr");
  await expect(uploaded).toHaveCount(1);
  expect(await uploaded.allInnerTexts()).toEqual(shown);
  await expect(page.getByRole("table", { name: "바뀐 항목" }).locator("tbody tr")).toHaveCount(3);
  // 올리고 나면 돌려 본 결과는 지운다: 옛 것이다.
  await expect(trial).toHaveCount(0);
});

test("앞 판과 내용이 같은 파일은 올려도 판이 생기지 않는다고 알린다", async ({ page }) => {
  const run = Date.now();
  await choose(page);
  const first = await laterDate(page);
  const content = csv(`G-01,같은 내용을 돌려 본다 ${run},30`);
  await fill(page, first, "같은 내용.csv", content);
  await page.getByRole("button", { name: "올리기" }).click();
  await expect(page.getByTestId("outcome")).toContainText("새 판을 받아들였습니다");

  await fill(page, nextDay(first), "같은 내용.csv", content);
  await page.getByRole("button", { name: TRY }).click();

  const outcome = page.getByRole("region", { name: "돌려 본 결과" }).getByTestId("trial-outcome");
  await expect(outcome).toContainText("저장하지 않았습니다");
  await expect(outcome).toContainText("바로 앞 판과 내용이 같습니다");
  await expect(page.getByRole("table", { name: "돌려 본 알림" })).toHaveCount(0);
});

test("거부될 파일은 올리면 거부된다고 까닭과 함께 알리고 화면이 멈추지 않는다", async ({ page }) => {
  await choose(page);
  const date = await laterDate(page);

  await fill(page, date, "틀린 파일.csv", Buffer.from("이런 열은 없다\n값\n", "utf-8"));
  await page.getByRole("button", { name: TRY }).click();

  const trial = page.getByRole("region", { name: "돌려 본 결과" });
  await expect(trial.getByTestId("trial-outcome")).toContainText("올리면 거부됩니다");
  await expect(trial.getByTestId("trial-outcome")).toContainText("열");
  await expect(trial.getByTestId("trial-outcome")).toContainText("다시 올리세요");
  // 고쳐서 다시 돌려 보거나 올릴 수 있다.
  await expect(page.getByRole("button", { name: TRY })).toBeEnabled();
  await expect(page.getByRole("button", { name: "올리기" })).toBeEnabled();
});

test("파일이나 적용일이나 입력 자료를 바꾸면 돌려 본 결과를 지운다", async ({ page }) => {
  const run = Date.now();
  await choose(page);
  const date = await laterDate(page);
  const trial = page.getByRole("region", { name: "돌려 본 결과" });

  await fill(page, date, "하나.csv", csv(`G-01,지울 결과 ${run},30`));
  await page.getByRole("button", { name: TRY }).click();
  await expect(trial).toBeVisible();
  // 적용일을 바꾼다.
  await page.getByLabel("적용일").fill(nextDay(date));
  await expect(trial).toHaveCount(0);

  await page.getByRole("button", { name: TRY }).click();
  await expect(trial).toBeVisible();
  // 파일을 바꾼다.
  await page.getByLabel("파일").setInputFiles({ name: "둘.csv", mimeType: "text/csv", buffer: csv(`G-01,다른 파일 ${run},30`) });
  await expect(trial).toHaveCount(0);

  await page.getByRole("button", { name: TRY }).click();
  await expect(trial).toBeVisible();
  // 입력 자료를 바꾼다.
  await page.getByLabel("입력 자료").selectOption("program");
  await expect(trial).toHaveCount(0);
});

test("파일을 고르지 않으면 돌려 보지 않고, 서버가 답하지 않으면 그 사실을 알린다", async ({ page }) => {
  const run = Date.now();
  await choose(page);
  const date = await laterDate(page);
  // 파일이 없으면 누를 수 없다.
  await page.getByLabel("적용일").fill(date);
  await expect(page.getByRole("button", { name: TRY })).toBeDisabled();

  await fill(page, date, "하나.csv", csv(`G-01,서버가 답하지 않는다 ${run},30`));
  await page.route("**/api/v1/mapping-tests", (route) => route.abort());
  await page.getByRole("button", { name: TRY }).click();

  await expect(page.getByRole("alert")).toContainText("서버에 연결하지 못했습니다");
  await expect(page.getByRole("region", { name: "돌려 본 결과" })).toHaveCount(0);
  await expect(page.getByRole("button", { name: "올리기" })).toBeEnabled();
});
