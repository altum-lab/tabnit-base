import { expect, test } from "./fixtures";

// E-35 (D2 AD-560): 수신함은 판의 알림 (변동 감지)을 조치의 알림과 나란히 보이고, 그 Pack 의 변동 감지 화면으로 잇는다.
//
// 서버가 그 알림을 만드는 것 (누가 받는가, 판마다 하나)은 서버의 시험 (ChangeNotificationApiTests)이 본다. 여기서는 화면이
// 그 모양의 알림을 어떻게 그리는지만 본다: 수신함의 답을 지어낸 것으로 바꿔 준다 (조치가 없는 알림 하나, 조치의 알림 하나).

const PACK = "e2e-actions";

const LIST = {
  unreadOnly: false,
  total: 2,
  unread: 1,
  offset: 0,
  limit: 50,
  notifications: [
    {
      id: 902,
      kind: "CHANGE_DETECTED",
      actionId: null,
      packId: PACK,
      changeEventId: null,
      inputSourceId: "guideline",
      editionId: "지어낸-판-2",
      actor: null,
      createdAt: "2026-03-01T00:00:00Z",
      readAt: null,
      title: "변동이 감지되었습니다: 입력 자료 guideline 의 2판에서 3건",
      body: "변동이 감지되었습니다.\n\n변동: 추가 1건, 변경 2건, 삭제 0건\n",
      mailStatus: "NOT_SENT",
      mailSentAt: null,
    },
    {
      id: 901,
      kind: "DONE",
      actionId: "지어낸-조치",
      packId: PACK,
      changeEventId: "지어낸-변동",
      inputSourceId: null,
      editionId: null,
      actor: "e2e-admin",
      createdAt: "2026-02-01T00:00:00Z",
      readAt: "2026-02-02T00:00:00Z",
      title: "조치가 완료되었습니다: 지어낸 할 일",
      body: "조치가 완료되었습니다.\n",
      mailStatus: "NOT_SENT",
      mailSentAt: null,
    },
  ],
};

test.afterEach(async ({ page }) => {
  await page.unrouteAll({ behavior: "ignoreErrors" });
});

test("수신함은 변동 감지의 알림을 보이고 그 Pack 의 변동 감지 화면으로 잇는다", async ({ page }) => {
  await page.route("**/api/v1/notifications?*", (route) => route.fulfill({ json: LIST }));
  await page.route("**/api/v1/notifications", (route) => route.fulfill({ json: LIST }));
  await page.goto("/inbox");

  const detected = page.locator("tbody tr", { hasText: "변동이 감지되었습니다" });
  await expect(detected).toContainText("변동 감지");
  // 사람이 넣지 않은 판이다.
  await expect(detected).toContainText("예약 수집");
  // 조치의 알림은 앞과 같다.
  const done = page.locator("tbody tr", { hasText: "조치가 완료되었습니다" });
  await expect(done.getByRole("link", { name: "그 변동의 조치 보기" })).toBeVisible();
  await expect(detected.getByRole("link", { name: "그 변동의 조치 보기" })).toHaveCount(0);

  await detected.getByRole("link", { name: "그 Pack 의 변동 보기" }).click();
  await expect(page).toHaveURL(new RegExp(`/changes\\?packId=${PACK}`));
  await expect(page.getByLabel("Pack", { exact: true })).toHaveValue(PACK);
});
