import { E2E_OTHER_USER, E2E_USER, expect, login, test } from "./fixtures";

// 모의 발송함 화면 (카드 B-34, D2 AD-508). 설치 설정으로 메일의 모의 발송을 켠 동안 생긴 알림마다 한 줄이다.
// 화면 시험의 서버는 모의 발송을 켜지 않고 뜬다: 꺼진 모습은 서버의 답 그대로 보고, 켜진 모습은 지어낸 답으로 본다.

test("시스템 운영자는 메뉴에서 모의 발송함을 열고, 꺼져 있으면 꺼져 있다고 보인다", async ({ context, page }) => {
  await login(context, E2E_OTHER_USER);
  await page.goto("/dashboard");
  await page.getByRole("link", { name: "모의 발송함" }).click();

  await expect(page.getByRole("heading", { name: "모의 발송함" })).toBeVisible();
  await expect(page.getByTestId("mock-mail-setting")).toContainText("꺼져 있습니다");
  await expect(page.getByTestId("mock-mail-setting")).toHaveAttribute("data-enabled", "false");
  await expect(page.getByTestId("mock-mail-empty")).toBeVisible();
});

test("시스템 권한이 없는 사람에게는 메뉴에 없고 주소로 열어도 볼 수 없다고 보인다", async ({ context, page }) => {
  await login(context, E2E_USER);
  await page.goto("/dashboard");
  await expect(page.getByRole("link", { name: "모의 발송함" })).toHaveCount(0);

  await page.goto("/mock-mails");
  await expect(page.getByTestId("mock-mail-not-allowed")).toBeVisible();
  await expect(page.getByRole("table", { name: "모의 발송" })).toHaveCount(0);
});

function mail(id: number) {
  return {
    id,
    recipient: `지어낸-담당자-${id % 3}`,
    kind: "ASSIGNED",
    actionId: `지어낸-조치-${id}`,
    packId: "지어낸-pack",
    changeEventId: "지어낸-변동",
    title: `조치가 배정되었습니다: 지어낸 할 일 ${id}`,
    body: `조치가 배정되었습니다.\n\n할 일: 지어낸 할 일 ${id}\n기한: 2026-06-08\n`,
    sentAt: `2026-06-02T03:04:${String(id % 60).padStart(2, "0")}Z`,
    mailStatus: "MOCK_SENT",
  };
}

test("켜져 있으면 받는 사람, 제목, 보낸 때, 모의 발송됨을 서버가 준 차례로 보이고 내용을 펴 보며 쪽을 넘긴다", async ({ context, page }) => {
  await login(context, E2E_OTHER_USER);
  const asked: number[] = [];
  await page.route("**/api/v1/mock-mails*", (route) => {
    const offset = Number(new URL(route.request().url()).searchParams.get("offset") ?? 0);
    asked.push(offset);
    const mails = Array.from({ length: Math.min(50, 70 - offset) }, (_, i) => mail(70 - offset - i));
    return route.fulfill({ json: { enabled: true, total: 70, offset, limit: 50, mails } });
  });
  await page.goto("/mock-mails");

  await expect(page.getByTestId("mock-mail-setting")).toContainText("켜져 있습니다");
  await expect(page.getByTestId("mock-mail-setting")).toHaveAttribute("data-enabled", "true");
  // 실제로 나간 메일이 없다는 것이 화면에 드러난다.
  await expect(page.getByTestId("mock-mail-notice")).toContainText("실제로 나간 메일은 없습니다");
  const table = page.getByRole("table", { name: "모의 발송" });
  const rows = table.locator("tbody tr[data-mail-id]");
  await expect(rows).toHaveCount(50);
  // 서버가 준 차례 그대로다.
  await expect(rows.first()).toHaveAttribute("data-mail-id", "70");
  await expect(rows.nth(1)).toHaveAttribute("data-mail-id", "69");
  await expect(rows.first().getByTestId("mail-recipient")).toHaveText("지어낸-담당자-1");
  await expect(rows.first().getByTestId("mail-title")).toHaveText("조치가 배정되었습니다: 지어낸 할 일 70");
  await expect(rows.first().getByTestId("mail-state")).toHaveText("모의 발송됨");
  await expect(rows.first().locator("time")).toHaveAttribute("datetime", "2026-06-02T03:04:10Z");

  await rows.first().getByRole("button", { name: "내용 보기" }).click();
  await expect(table.locator('[data-body-of="70"]')).toContainText("할 일: 지어낸 할 일 70");

  await page.getByRole("button", { name: "다음" }).first().click();
  await expect(rows).toHaveCount(20);
  await expect(rows.first()).toHaveAttribute("data-mail-id", "20");
  // 개발 모드는 처음 한 번을 두 번 묻는다 (StrictMode): 잇달아 같은 것은 하나로 본다 (지난 판의 시험과 같다).
  expect(asked.filter((offset, index) => index === 0 || asked[index - 1] !== offset)).toEqual([0, 50]);
});

test("모의 발송함을 읽지 못하면 서버의 문구를 보인다", async ({ context, page }) => {
  await login(context, E2E_OTHER_USER);
  await page.route("**/api/v1/mock-mails*", (route) =>
    route.fulfill({
      status: 500,
      contentType: "application/problem+json",
      json: { type: "about:blank", title: "서버 오류", status: 500, detail: "지어낸 실패입니다. 잠시 뒤 다시 하세요.", code: "INTERNAL" },
    }),
  );
  await page.goto("/mock-mails");
  await expect(page.getByRole("alert")).toContainText("지어낸 실패입니다");
});
