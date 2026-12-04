import { readFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { expect, test } from "./fixtures";

// 시연 대본의 S5 (품질 게이트)를 제조 안전 Pack 으로 화면에서 지나간다 (docs/demo-script.md, D2 AD-548, AD-550).
//
// 서버의 시험용 실행이 적재해 둔 Pack (e2e-demo-s5)을 쓴다: 제조 안전 Pack 의 사본에 물질안전자료의 격리의 기준 0.85 를
// 적고 그 시나리오의 판을 모두 올린 것이다. 올리는 파일은 합격 기준 1-4 의 결함 파일이다 (저장소의 것 그대로. 지어낸 값이다).
// 격리될 행과 점수는 그 합격 기준의 정답과 같다: 2행 SDS-01 (0.50), 3행 SDS-02 (0.50), 16행 SDS-93 (0.50), 17행 SDS-94 (0.00).
//
// 대본의 준비 (서버의 Pack 폴더에서 기준을 더해 다시 적재하기)와 되돌리기는 여기서 하지 않는다: 서버의 시험
// (VerificationResultsApiTests)과 pack-rollback.spec.ts 가 본다. 이 Pack 은 처음부터 기준을 적어 적재한 것이다.

const PACK_ID = "e2e-demo-s5";
const INPUT_SOURCE = "safety-sheet";
const EFFECTIVE_DATE = "2026-12-20";
const FILE = resolve(
  dirname(fileURLToPath(import.meta.url)),
  "../../packs/manufacturing-safety/questions/acceptance/data/safety-sheet-defects.csv",
);
const QUARANTINED: Array<[rowNo: number, key: string, score: string]> = [
  [2, "SDS-01", "0.50"],
  [3, "SDS-02", "0.50"],
  [16, "SDS-93", "0.50"],
  [17, "SDS-94", "0.00"],
];

test("결함을 심은 물질안전자료 목록을 돌려 보고 올리면 행 넷이 격리되고, 판정하면 그대로 처리된다", async ({ page }) => {
  await page.goto("/changes");
  await page.getByLabel("Pack").selectOption(PACK_ID);
  await page.getByLabel("입력 자료").selectOption(INPUT_SOURCE);
  await expect(page.getByTestId("latest-edition")).toBeVisible();
  const quarantined = page.getByTestId("quarantined");

  // 띄워 둔 서버를 다시 쓰면 이 파일은 이미 올라가 있다 (같은 적용일로 두 번 올릴 수 없다): 그때는 올리는 단계를 건너뛰고
  // 격리된 행의 목록만 본다.
  const alreadyUploaded = (await page.getByTestId("latest-effective-date").textContent()) === EFFECTIVE_DATE;
  if (!alreadyUploaded) {
    const content = readFileSync(FILE);
    await page.getByLabel("적용일").fill(EFFECTIVE_DATE);
    await page.getByLabel("파일").setInputFiles({ name: "safety-sheet-defects.csv", mimeType: "text/csv", buffer: content });

    // 돌려 보기: 격리될 행 넷과 점수가 보인다. 저장하지 않는다.
    await page.getByRole("button", { name: "올리지 않고 돌려 보기" }).click();
    const trial = page.getByRole("region", { name: "돌려 본 결과" });
    await expect(trial.getByTestId("trial-outcome")).toContainText("저장하지 않았습니다");
    await expect(trial.getByTestId("quarantined-summary").locator("tbody tr")).toHaveCount(QUARANTINED.length);
    for (const [rowNo, key, score] of QUARANTINED) {
      const row = trial.getByTestId("quarantined-summary").locator(`tr[data-row-no="${rowNo}"]`);
      await expect(row).toContainText(key);
      await expect(row).toContainText(score);
    }
    await expect(quarantined.getByTestId("quarantined-empty")).toBeVisible();

    // 올리기: 판은 받아들이고 그 넷은 격리된 행에 들어간다.
    await page.getByRole("button", { name: "올리기" }).click();
    const result = page.getByRole("region", { name: "올린 결과" });
    await expect(result.getByTestId("outcome")).toContainText("받아들인 항목");
    await expect(result.getByTestId("quarantined-summary").locator("tbody tr")).toHaveCount(QUARANTINED.length);
    for (const [rowNo, key, score] of QUARANTINED) {
      const row = result.getByTestId("quarantined-summary").locator(`tr[data-row-no="${rowNo}"]`);
      await expect(row).toContainText(key);
      await expect(row).toContainText(score);
      await expect(row).toContainText("0.85");
    }
    await expect(page.getByTestId("latest-effective-date")).toHaveText(EFFECTIVE_DATE);

    // 판정을 기다리는 행 넷. 하나를 반려하고 하나를 승인한다.
    for (const [, key] of QUARANTINED) {
      await expect(quarantined.locator("tbody tr", { hasText: key })).toContainText("판정을 기다림");
    }
    await quarantined.getByLabel("판정의 사유").fill("시연: 값이 둘 다 틀렸다");
    await quarantined.locator("tbody tr", { hasText: "SDS-94" }).getByRole("button", { name: "반려" }).click();
    await expect(quarantined.getByTestId("quarantine-decision-result")).toContainText("반려했습니다");
    await expect(quarantined.locator("tbody tr", { hasText: "SDS-94" })).toHaveCount(0);

    await quarantined.getByLabel("판정의 사유").fill("시연: 자료판번호는 다음 판에서 채운다");
    await quarantined.locator("tbody tr", { hasText: "SDS-93" }).getByRole("button", { name: "승인해 넣기" }).click();
    await expect(quarantined.getByTestId("quarantine-decision-result")).toContainText("승인해 넣었습니다");
    await expect(quarantined.locator("tbody tr", { hasText: "SDS-93" })).toHaveCount(0);
  }

  // 판정한 행도 본다: 넷이 모두 목록에 있고, 판정한 둘에는 그 상태가 적힌다.
  await quarantined.getByLabel("판정을 기다리는 행만 보기").uncheck();
  for (const [, key] of QUARANTINED) {
    await expect(quarantined.locator("tbody tr", { hasText: key }).first()).toBeVisible();
  }
  await expect(quarantined.locator("tbody tr", { hasText: "SDS-93" }).first()).toContainText("승인해 넣음");
  await expect(quarantined.locator("tbody tr", { hasText: "SDS-94" }).first()).toContainText("반려");
  await expect(quarantined.locator("tbody tr", { hasText: "SDS-01" }).first()).toContainText("판정을 기다림");
});
