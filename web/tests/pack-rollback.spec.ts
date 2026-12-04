import { E2E_OTHER_USER, expect, login, test } from "./fixtures";

// B-36 수용 기준: Pack 정의 화면의 적재 이력에서 앞의 적재로 되돌린다. 되돌린 뒤의 버전은 그 버전 그대로이고 이력에
// 되돌리기로 남는다 (D7 10절 "앞의 버전으로 되돌리기", D2 AD-540).
//
// 서버의 시험용 실행이 두 번 적재해 둔 Pack (e2e-rollback: 둘째 적재가 개체 유형 "운영지침"의 이름표를 고쳤다)에 한다.
// 띄워 둔 서버를 다시 써도 된다: 지금 적재된 버전을 보고 다른 쪽의 적재로 되돌린다.

const PACK_ID = "e2e-rollback";

test("적재 이력에서 앞의 적재로 되돌리면 그 버전의 정의가 되고 이력에 되돌리기로 남는다", async ({ page, context }) => {
  // 되돌리기는 Pack 관리 권한이 있는 사람의 일이다: 관리자로 본다.
  await login(context, E2E_OTHER_USER);
  await page.goto("/pack-definition");
  await page.getByLabel("Pack", { exact: true }).selectOption(PACK_ID);
  await expect(page.getByTestId("definition")).toHaveAttribute("data-pack-id", PACK_ID);
  const history = page.getByRole("region", { name: "적재 이력" });
  await expect(history.locator("tr[data-load-seq]").first()).toBeVisible();
  const before = await history.locator("tr[data-load-seq]").count();
  // 지금 적재된 것 (첫 줄)에는 되돌리는 단추가 없다.
  await expect(history.locator("tr[data-load-seq]").first().getByTestId("load-rollback")).toContainText("지금 적재된 것");
  await expect(history.locator("tr[data-load-seq]").first().getByRole("button", { name: "이 적재로 되돌리기" })).toHaveCount(0);

  // B-37: 적재의 정의 파일을 묶음으로 내려받는다. 서버가 준 이름의 zip 이다.
  const [received] = await Promise.all([
    page.waitForEvent("download"),
    history.locator('tr[data-load-seq="1"]').getByRole("button", { name: "정의 파일 받기" }).click(),
  ]);
  expect(received.suggestedFilename()).toBe("e2e-rollback-v1-load1.zip");

  // 지금의 버전이 1 이면 둘째 적재로, 아니면 첫 적재로 되돌린다.
  const now = (await page.getByTestId("pack-version").textContent()) ?? "";
  const target = now.trim() === "1" ? 2 : 1;
  const wanted = target === 1 ? "1" : "2";
  const row = history.locator(`tr[data-load-seq="${target}"]`);
  await row.getByRole("button", { name: "이 적재로 되돌리기" }).click();
  // 한 번 확인을 받는다. 그만두면 아무 일도 없다.
  await row.getByRole("button", { name: "그만둔다" }).click();
  await expect(history.locator("tr[data-load-seq]")).toHaveCount(before);
  await row.getByRole("button", { name: "이 적재로 되돌리기" }).click();
  await row.getByRole("button", { name: "되돌린다" }).click();

  await expect(history.getByTestId("rollback-result")).toContainText(`${target}번째 적재 (버전 ${wanted})로 되돌렸습니다`);
  // 이력의 맨 위에 되돌리기가 남고, 정의의 버전이 그 버전이 된다.
  const latest = history.locator("tr[data-load-seq]").first();
  await expect(history.locator("tr[data-load-seq]")).toHaveCount(before + 1);
  await expect(latest.getByTestId("load-outcome")).toContainText("되돌리기");
  await expect(latest.getByTestId("load-outcome")).toContainText(`${target}번째 적재로`);
  await expect(latest.getByTestId("load-version")).toContainText(`→ ${wanted}`);
  await expect(page.getByTestId("pack-version")).toHaveText(wanted);
});

test("Pack 관리 권한이 없는 사람에게는 되돌리는 단추가 보이지 않는다", async ({ page }) => {
  await page.goto("/pack-definition");
  await page.getByLabel("Pack", { exact: true }).selectOption(PACK_ID);
  await expect(page.getByTestId("definition")).toHaveAttribute("data-pack-id", PACK_ID);
  const history = page.getByRole("region", { name: "적재 이력" });
  await expect(history.locator("tr[data-load-seq]").first()).toBeVisible();
  await expect(history.getByTestId("load-rollback")).toHaveCount(0);
  await expect(history.getByRole("button", { name: "이 적재로 되돌리기" })).toHaveCount(0);
  await expect(history.getByRole("button", { name: "정의 파일 받기" })).toHaveCount(0);
});
