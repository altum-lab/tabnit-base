import { E2E_OTHER_USER, expect, login, test } from "./fixtures";

// E-36 수용 기준 (D2 AD-558 의 (9), AD-564): 시스템 운영자가 화면에서 백업을 뜨고, 목록을 보고, 파일의 이름을 입력해 복원한다.
//
// 서버가 실제로 뜨고 복원하는 것 (한 시점의 것을 뜬다, 따로 넣어 확인한 뒤에만 바꿔 끼운다, 확인이 틀리면 그대로다)은 서버의
// 시험 (BackupServiceTest, BackupsApiTests)과 설치한 제품으로 돌려 보는 점검 (tools/backup-restore-check.sh)이 본다.
// 여기서는 화면이 그 답을 어떻게 그리고 무엇을 보내는지만 본다: 서버의 답을 지어낸 것으로 바꿔 준다 (실제로 복원하면 다른
// 시험이 쓰는 자료가 바뀐다).

const NAME = "tabnit-20261206-100203.dump";

const BACKUP = {
  name: NAME,
  sizeBytes: 3 * 1024 * 1024,
  modifiedAt: "2026-12-06T01:02:03Z",
  version: "1.0.0",
  sha256: "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
  tables: 51,
  rows: 1814,
  restorable: true,
  problem: null,
};

const BROKEN = { ...BACKUP, name: "alone.dump", version: null, sha256: null, tables: null, rows: null, restorable: false, problem: "SUMMARY_MISSING" };

test.afterEach(async ({ page }) => {
  await page.unrouteAll({ behavior: "ignoreErrors" });
});

test("백업을 뜨면 목록에 보이고, 파일의 이름을 입력해야 복원을 청한다", async ({ context, page }) => {
  let made = false;
  const sent: unknown[] = [];
  await page.route("**/api/v1/backups", (route) => {
    if (route.request().method() === "POST") {
      made = true;
      return route.fulfill({ json: BACKUP });
    }
    return route.fulfill({ json: { enabled: true, restoresRestart: true, maxUploadBytes: 2147483648, backups: made ? [BACKUP, BROKEN] : [BROKEN] } });
  });
  await page.route("**/api/v1/backup-restores", (route) => {
    const body = route.request().postDataJSON() as { name: string; confirmName: string };
    sent.push(body);
    if (body.confirmName !== body.name) {
      return route.fulfill({
        status: 400,
        contentType: "application/problem+json",
        json: { code: "RESTORE_NOT_CONFIRMED", field: "confirmName", detail: "확인으로 입력한 이름이 복원할 백업 파일의 이름과 다릅니다 (지어낸 문구)." },
      });
    }
    return route.fulfill({ json: { name: body.name, tables: 51, rows: 1814, restarting: true } });
  });
  await login(context, E2E_OTHER_USER);
  await page.goto("/backups");
  await expect(page.getByRole("heading", { name: "백업", exact: true })).toBeVisible();

  // 복원할 수 없는 백업은 까닭과 함께 보이고 복원의 단추가 없다.
  const broken = page.locator('tr[data-backup-name="alone.dump"]');
  await expect(broken).toContainText("곁의 .summary 파일이 없어 복원할 수 없습니다");
  await expect(broken.getByRole("button", { name: "복원…" })).toHaveCount(0);

  await page.getByRole("button", { name: "지금 백업" }).click();
  await expect(page.getByTestId("backups-result")).toContainText(`백업했습니다: ${NAME} (표 51개, 행 1814개)`);
  const row = page.locator(`tr[data-backup-name="${NAME}"]`);
  await expect(row).toContainText("1.0.0");
  await expect(row).toContainText("3.0MB");
  await expect(row.getByRole("button", { name: "백업 파일" })).toBeVisible();

  // 복원: 무엇이 사라지는지 알리고, 이름을 입력하기 전에는 보낼 수 없다.
  await row.getByRole("button", { name: "복원…" }).click();
  const confirm = page.getByRole("form", { name: "복원의 확인" });
  await expect(confirm).toContainText("지금의 자료가 모두");
  await expect(confirm).toContainText("서버가 다시 뜹니다");
  await expect(confirm.getByRole("button", { name: "복원", exact: true })).toBeDisabled();
  // 틀린 이름은 서버가 거부한다: 서버의 문구를 보인다.
  await confirm.getByLabel("계속하려면 복원할 파일의 이름을 그대로 입력하세요").fill("다른-이름.dump");
  await confirm.getByRole("button", { name: "복원", exact: true }).click();
  await expect(page.getByTestId("backups-result")).toHaveRole("alert");
  await expect(page.getByTestId("backups-result")).toContainText("지어낸 문구");

  await confirm.getByLabel("계속하려면 복원할 파일의 이름을 그대로 입력하세요").fill(NAME);
  await confirm.getByRole("button", { name: "복원", exact: true }).click();
  await expect(page.getByTestId("backups-result")).toContainText("복원했습니다");
  // 서버가 다시 뜨는 동안 다른 단추는 없다.
  await expect(page.getByTestId("backups-restarting")).toBeVisible();
  await expect(page.getByRole("button", { name: "지금 백업" })).toHaveCount(0);
  expect(sent).toEqual([
    { name: NAME, confirmName: "다른-이름.dump" },
    { name: NAME, confirmName: NAME },
  ]);
});

test("화면의 백업을 쓰지 않는 서버에서는 그렇다고 알리고 단추가 없다", async ({ context, page }) => {
  // 화면 시험의 서버는 백업 폴더를 정하지 않았다: 서버의 실제 답이다.
  await login(context, E2E_OTHER_USER);
  await page.goto("/backups");
  await expect(page.getByTestId("backups-disabled")).toBeVisible();
  await expect(page.getByRole("button", { name: "지금 백업" })).toHaveCount(0);
});
