import { expect, test } from "./fixtures";

// C-37 수용 기준 (D2 AD-558 의 (7), AD-562): 읽지 못한 행이 격리된 행의 자리에 따로 보이고, 확인으로 닫는다.
//
// 서버가 읽지 못한 행을 가리고 닫는 것 (건너뛴 행의 알림에서 읽는다, 새 전체 판이 닫는다, 두 번 확인할 수 없다)은 서버의 시험
// (UnreadableRowsTest, UnreadableRowsApiTests)이 본다. 여기서는 화면이 그 답을 어떻게 그리고 무엇을 보내는지만 본다:
// 두 주소의 답을 지어낸 것으로 바꿔 준다 (실제로 판을 올리면 다른 시험이 보는 판이 달라진다).

const PACK = "e2e-actions";
const ID = `${PACK}|guideline|1|3`;

function row(status: "PENDING" | "ACKNOWLEDGED") {
  return {
    id: ID,
    packId: PACK,
    inputSourceId: "guideline",
    inputSourceLabel: "운영지침 목록",
    editionId: `${PACK}|guideline|1`,
    editionNo: 1,
    effectiveDate: "2026-01-01",
    rowNo: 3,
    reasons: [
      {
        kind: "SKIPPED_ROW",
        rowNo: 3,
        code: "INVALID_VALUE",
        subject: "점검주기일",
        detail: "많음",
        message: "3행의 점검주기일 열의 값 \"많음\"을 읽지 못해 이 행을 건너뛰었습니다 (지어낸 문구).",
      },
    ],
    status,
    acknowledgedBy: status === "ACKNOWLEDGED" ? "e2e-officer" : null,
    acknowledgedAt: status === "ACKNOWLEDGED" ? "2026-03-05T02:03:04Z" : null,
    note: status === "ACKNOWLEDGED" ? "원본을 고친다" : null,
    closedByEditionId: null,
    canAcknowledge: status === "PENDING",
  };
}

test.afterEach(async ({ page }) => {
  await page.unrouteAll({ behavior: "ignoreErrors" });
});

test("읽지 못한 행이 까닭과 함께 보이고 확인하면 닫힌다", async ({ page }) => {
  let acknowledged = false;
  const asked: string[] = [];
  const sent: unknown[] = [];
  await page.route("**/api/v1/unreadable-rows?*", (route) => {
    const status = new URL(route.request().url()).searchParams.get("status");
    asked.push(status ?? "");
    const rows = acknowledged ? (status === "PENDING" ? [] : [row("ACKNOWLEDGED")]) : [row("PENDING")];
    return route.fulfill({ json: { packId: PACK, status, total: rows.length, offset: 0, limit: 50, rows } });
  });
  await page.route("**/api/v1/unreadable-row-acknowledgements", (route) => {
    sent.push(route.request().postDataJSON());
    acknowledged = true;
    return route.fulfill({ json: row("ACKNOWLEDGED") });
  });

  await page.goto("/changes");
  await page.getByLabel("Pack", { exact: true }).selectOption(PACK);
  const unreadable = page.getByTestId("quarantined").getByTestId("unreadable-rows");
  await expect(unreadable.getByRole("heading", { name: "읽지 못한 행" })).toBeVisible();
  const line = unreadable.locator(`tr[data-unreadable-id="${ID}"]`);
  // 까닭의 문구와 상태는 서버가 준 것이다. 승인하는 단추는 없다.
  await expect(line).toContainText("운영지침 목록");
  await expect(line).toContainText("지어낸 문구");
  await expect(line).toContainText("확인을 기다림");
  await expect(line.getByRole("button", { name: "승인해 넣기" })).toHaveCount(0);
  // 처음에는 확인을 기다리는 것만 묻는다.
  expect(asked[0]).toBe("PENDING");

  await unreadable.getByLabel("확인의 사유").fill("원본을 고친다");
  await line.getByRole("button", { name: "확인" }).click();
  await expect(unreadable.getByTestId("unreadable-result")).toContainText("운영지침 목록 1판의 3행을 확인했습니다");
  expect(sent).toEqual([{ unreadableRowId: ID, note: "원본을 고친다" }]);
  // 기다리는 행이 없다.
  await expect(unreadable.getByTestId("unreadable-empty")).toBeVisible();

  // 확인한 행도 본다: 누가 확인했는지가 보이고 다시 확인하는 단추는 없다.
  await unreadable.getByLabel("확인을 기다리는 행만 보기").uncheck();
  await expect(line).toContainText("확인함");
  await expect(line).toContainText("e2e-officer");
  await expect(line).toContainText("원본을 고친다");
  await expect(line.getByRole("button", { name: "확인" })).toHaveCount(0);
});
