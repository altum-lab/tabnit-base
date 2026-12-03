import { expect as baseExpect, test as baseTest, type Page } from "@playwright/test";
import { apiAs, E2E_OTHER_USER, expect, login, test } from "./fixtures";

// D-22 수용 기준: 관리자가 화면에서 서버에 둔 Pack 을 골라 적재한다. 틀린 Pack 은 문제를 모두 보이며 거부한다.
// 적재의 경고가 보인다. 담당자에게는 열리지 않는다 (D7 10절, D2 AD-416).
//
// 시험용 서버의 Pack 폴더에는 시험용 Pack 의 사본 셋이 놓여 있다 (E2eSeedData.preparePacksDirectory):
// e2e-loadable (문제없다), e2e-warning (경고가 하나 나온다), e2e-broken (검증에서 거부된다).
// 띄워 둔 서버를 다시 쓸 수 있다: 이미 적재된 것을 다시 적재하면 "바꾸지 않았다"로 답한다. 그래서 처음인지 다시인지를
// 고정해 기대하지 않고 서버의 답과 견준다.

function loader(page: Page) {
  return page.getByRole("region", { name: "Pack 적재" });
}

async function openAsAdmin(page: Page, context: import("@playwright/test").BrowserContext) {
  await login(context, E2E_OTHER_USER);
  await page.goto("/pack-definition");
  await baseExpect(loader(page).getByLabel("서버에 둔 Pack")).toBeVisible();
}

// 고르고 적재를 누른다. 이미 적재된 것이면 확인을 받으므로 한 번 더 누른다.
async function load(page: Page, packId: string) {
  await loader(page).getByLabel("서버에 둔 Pack").selectOption(packId);
  await loader(page).getByRole("button", { name: "적재", exact: true }).click();
  const confirm = loader(page).getByRole("button", { name: "다시 적재" });
  if (await confirm.isVisible().catch(() => false)) {
    await confirm.click();
  }
}

baseTest("서버에 놓인 Pack 의 폴더가 서버가 준 이름과 순서 그대로 보인다", async ({ page, context, baseURL }) => {
  await openAsAdmin(page, context);

  const admin = await apiAs(baseURL, E2E_OTHER_USER);
  const answer = (await (await admin.get("/api/v1/pack-folders")).json()) as {
    configured: boolean;
    folders: { packId: string; loaded: boolean }[];
  };
  await admin.dispose();
  baseExpect(answer.configured).toBe(true);
  baseExpect(answer.folders.map((folder) => folder.packId)).toEqual(
    baseExpect.arrayContaining(["e2e-broken", "e2e-loadable", "e2e-warning"]),
  );
  const options = await loader(page)
    .getByLabel("서버에 둔 Pack")
    .locator("option[data-pack-id]")
    .evaluateAll((items) => items.map((item) => item.getAttribute("data-pack-id")));
  baseExpect(options).toEqual(answer.folders.map((folder) => folder.packId));
});

baseTest("문제없는 Pack 을 골라 적재하면 결과를 알리고 그 Pack 의 정의를 보인다", async ({ page, context }) => {
  await openAsAdmin(page, context);

  await load(page, "e2e-loadable");

  // 처음이면 적재했다, 다시면 바꾸지 않았다. 둘 다 적재된 것이다.
  await baseExpect(loader(page).getByTestId("load-result")).toContainText(/적재했습니다|바꾸지 않았습니다|정의를 바꿨습니다/);
  await baseExpect(loader(page).getByTestId("load-result")).toContainText("e2e-loadable");
  await baseExpect(loader(page).getByRole("list", { name: "적재의 경고" })).toHaveCount(0);
  await baseExpect(page.getByTestId("definition")).toHaveAttribute("data-pack-id", "e2e-loadable");
  // 적재된 것으로 표시가 바뀐다.
  await baseExpect(loader(page).locator('option[data-pack-id="e2e-loadable"]')).toHaveAttribute("data-loaded", "true");
});

baseTest("이미 적재된 Pack 을 다시 적재할 때는 한 번 확인을 받고 그만둘 수 있다", async ({ page, context }) => {
  await openAsAdmin(page, context);
  await load(page, "e2e-loadable");
  await baseExpect(loader(page).getByTestId("load-result")).toBeVisible();

  // 이제는 적재된 Pack 이다: 적재를 누르면 바로 보내지 않고 확인을 받는다.
  let sent = 0;
  await page.route("**/api/v1/pack-loads", (route) => {
    sent++;
    return route.continue();
  });
  await loader(page).getByLabel("서버에 둔 Pack").selectOption("e2e-loadable");
  await loader(page).getByRole("button", { name: "적재", exact: true }).click();
  await baseExpect(loader(page).getByTestId("reload-confirm")).toContainText("지금의 정의를 바꿉니다");
  baseExpect(sent).toBe(0);

  await loader(page).getByRole("button", { name: "그만두기" }).click();
  await baseExpect(loader(page).getByTestId("reload-confirm")).toHaveCount(0);
  baseExpect(sent).toBe(0);

  await loader(page).getByRole("button", { name: "적재", exact: true }).click();
  await loader(page).getByRole("button", { name: "다시 적재" }).click();
  await baseExpect(loader(page).getByTestId("load-result")).toContainText("바꾸지 않았습니다");
  baseExpect(sent).toBe(1);
});

baseTest("적재의 경고를 서버가 준 수와 문구 그대로 보인다", async ({ page, context, baseURL }) => {
  await openAsAdmin(page, context);

  await load(page, "e2e-warning");

  await baseExpect(loader(page).getByTestId("load-result")).toBeVisible();
  // 다시 적재해도 같은 경고가 나온다: 서버에 한 번 더 물어 견준다.
  const admin = await apiAs(baseURL, E2E_OTHER_USER);
  const answer = (await (await admin.post("/api/v1/pack-loads", { data: { packId: "e2e-warning" } })).json()) as {
    warnings: { file: string; item: string; message: string }[];
  };
  await admin.dispose();
  baseExpect(answer.warnings.length).toBeGreaterThan(0);
  const shown = loader(page).getByRole("list", { name: "적재의 경고" }).locator("li");
  await baseExpect(shown).toHaveCount(answer.warnings.length);
  await baseExpect(shown.first()).toContainText(answer.warnings[0]!.message);
  await baseExpect(shown.first()).toContainText(answer.warnings[0]!.item);
  await baseExpect(loader(page).getByTestId("warning-count")).toHaveText(String(answer.warnings.length));
});

baseTest("틀린 Pack 은 적재하지 않고 문제를 서버가 준 수만큼 모두 보인다", async ({ page, context, baseURL }) => {
  await openAsAdmin(page, context);

  await load(page, "e2e-broken");

  const admin = await apiAs(baseURL, E2E_OTHER_USER);
  const response = await admin.post("/api/v1/pack-loads", { data: { packId: "e2e-broken" } });
  baseExpect(response.status()).toBe(422);
  const answer = (await response.json()) as { problems: { file: string; item: string; message: string }[] };
  await admin.dispose();
  baseExpect(answer.problems.length).toBeGreaterThan(0);

  await baseExpect(loader(page).getByRole("alert")).toContainText("적재하지 않았습니다");
  const shown = loader(page).getByRole("list", { name: "Pack 의 문제" }).locator("li");
  // 화면에 보인 문제의 수가 API 의 답과 같다.
  await baseExpect(shown).toHaveCount(answer.problems.length);
  await baseExpect(loader(page).getByTestId("problem-count")).toHaveText(String(answer.problems.length));
  for (let i = 0; i < answer.problems.length; i++) {
    await baseExpect(shown.nth(i)).toContainText(answer.problems[i]!.message);
  }
  // 적재되지 않았다.
  await baseExpect(loader(page).locator('option[data-pack-id="e2e-broken"]')).toHaveAttribute("data-loaded", "false");
  await baseExpect(loader(page).getByTestId("load-result")).toHaveCount(0);
});

test("담당자에게는 Pack 적재의 칸이 없고 서버는 403 으로 막는다", async ({ page, request }) => {
  await page.goto("/pack-definition");
  await expect(page.getByRole("heading", { name: "Pack 정의" })).toBeVisible();
  await expect(page.getByRole("region", { name: "Pack 적재" })).toHaveCount(0);

  expect((await request.get("/api/v1/pack-folders")).status()).toBe(403);
  expect((await request.post("/api/v1/pack-loads", { data: { packId: "e2e-loadable" } })).status()).toBe(403);
});

baseTest("서버에 Pack 폴더가 정해져 있지 않으면 설치 설정을 확인하라고 알린다", async ({ page, context }) => {
  await login(context, E2E_OTHER_USER);
  await page.route("**/api/v1/pack-folders", (route) =>
    route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({ configured: false, folders: [] }) }),
  );
  await page.goto("/pack-definition");

  await baseExpect(loader(page)).toContainText("Pack 폴더가 정해져 있지 않습니다");
  await baseExpect(loader(page).getByRole("button", { name: "적재", exact: true })).toHaveCount(0);
});

// ── 코드 검토(/code-review 125)가 짚은 것 ─────────────────────────────────────

baseTest("방금 적재한 Pack 은 폴더의 목록이 아직 옛것이어도 다시 적재할 때 확인을 받는다", async ({ page, context }) => {
  await openAsAdmin(page, context);
  // 폴더의 목록이 늘 "적재되지 않았다"고 답하게 한다: 다시 받는 것이 늦거나, 받은 것이 옛것일 때와 같다.
  await page.route("**/api/v1/pack-folders", async (route) => {
    const response = await route.fetch();
    const body = (await response.json()) as { configured: boolean; folders: { packId: string; loaded: boolean }[] };
    await route.fulfill({ response, json: { ...body, folders: body.folders.map((folder) => ({ ...folder, loaded: false })) } });
  });
  await page.reload();
  await baseExpect(loader(page).getByLabel("서버에 둔 Pack")).toBeVisible();
  let posts = 0;
  page.on("request", (request) => {
    if (request.method() === "POST" && request.url().endsWith("/api/v1/pack-loads")) {
      posts++;
    }
  });

  await loader(page).getByLabel("서버에 둔 Pack").selectOption("e2e-loadable");
  await loader(page).getByRole("button", { name: "적재", exact: true }).click();
  await baseExpect(loader(page).getByTestId("load-result")).toContainText("e2e-loadable");
  baseExpect(posts).toBe(1);

  // 한 번 더 누르면 바로 보내지 않고 확인을 받는다 (D2 AD-416).
  await loader(page).getByRole("button", { name: "적재", exact: true }).click();
  await baseExpect(loader(page).getByTestId("reload-confirm")).toBeVisible();
  baseExpect(posts).toBe(1);
});

baseTest("다른 Pack 을 고르면 앞의 Pack 의 결과가 남지 않는다", async ({ page, context }) => {
  await openAsAdmin(page, context);
  await load(page, "e2e-broken");
  await baseExpect(loader(page).getByRole("alert")).toContainText("적재하지 않았습니다");

  await loader(page).getByLabel("서버에 둔 Pack").selectOption("e2e-loadable");
  await baseExpect(loader(page).getByRole("alert")).toHaveCount(0);
  await baseExpect(loader(page).getByRole("list", { name: "Pack 의 문제" })).toHaveCount(0);
});

baseTest("적재한 뒤 Pack 의 목록을 받지 못하면 까닭만 알리고 정의를 열지 않는다", async ({ page, context }) => {
  await openAsAdmin(page, context);
  // 적재 뒤에 목록을 다시 받는 것이 실패하게 한다.
  await page.route("**/api/v1/packs", (route) => route.abort());

  let definitionRequests = 0;
  page.on("request", (request) => {
    if (request.url().includes("/api/v1/pack-definition")) {
      definitionRequests++;
    }
  });

  await load(page, "e2e-loadable");
  await baseExpect(loader(page).getByTestId("load-result")).toContainText("e2e-loadable");

  // 목록이 없는데 고르는 칸도 없이 정의만 떠 있지 않다: 정의를 청하지도 않는다.
  await baseExpect(page.getByRole("alert").filter({ hasText: "다시" })).toBeVisible();
  // 고치기 전에는 목록이 실패한 뒤에 정의를 청했다: 그 청이 나갈 틈을 준 뒤에 본다.
  await page.waitForTimeout(1500);
  baseExpect(definitionRequests).toBe(0);
  await baseExpect(page.getByTestId("definition")).toHaveCount(0);
});

// ── B-33: 적재의 승인 (D7 10절 "적재의 승인", D2 AD-498) ─────────────────────────────
//
// 시험용 서버는 승인을 요구하지 않는 설치다 (기본). 승인을 요구하는 설치의 화면은 서버의 답을 지어내 본다: 규칙 (올린
// 사람과 승인한 사람이 달라야 한다, 폴더가 그대로여야 한다)은 서버의 시험 (PackLoadApprovalApiTests)이 본다. 여기서는
// 화면이 서버의 답을 그대로 보이는지와 무엇을 보내는지를 본다. 모든 이름은 지어낸 것이다.

test("승인을 요구하지 않는 설치에는 요청의 칸이 없다", async ({ page, context }) => {
  await openAsAdmin(page, context);
  await baseExpect(loader(page).getByRole("button", { name: "적재", exact: true })).toBeVisible();
  await baseExpect(loader(page).getByTestId("approval-required")).toHaveCount(0);
  await baseExpect(loader(page).getByRole("region", { name: "승인을 기다리는 적재 요청" })).toHaveCount(0);
});

test("승인을 요구하는 설치에서는 적재를 요청하고, 남이 올린 요청만 승인할 수 있다", async ({ page, context }) => {
  const pending: {
    packId: string;
    seq: number;
    status: string;
    packVersion: string;
    previousVersion: string | null;
    changeCount: number;
    requestedAt: string;
    requestedBy: string;
    decidedAt: null;
    decidedBy: null;
    loadSeq: null;
  }[] = [
    {
      packId: "e2e-theirs",
      seq: 3,
      status: "PENDING",
      packVersion: "4",
      previousVersion: "3",
      changeCount: 5,
      requestedAt: "2026-03-02T01:00:00Z",
      requestedBy: "e2e-someone-else",
      decidedAt: null,
      decidedBy: null,
      loadSeq: null,
    },
  ];
  const sent: { url: string; body: unknown }[] = [];
  await page.route("**/api/v1/pack-folders", (route) =>
    route.fulfill({
      json: { configured: true, approvalRequired: true, folders: [{ packId: "e2e-mine", loaded: false }] },
    }),
  );
  await page.route("**/api/v1/pack-load-requests**", (route) => {
    if (route.request().method() === "GET") {
      return route.fulfill({ json: { total: pending.length, offset: 0, limit: 50, requests: pending } });
    }
    sent.push({ url: route.request().url(), body: route.request().postDataJSON() });
    const made = {
      packId: "e2e-mine",
      seq: 1,
      status: "PENDING",
      packVersion: "1",
      previousVersion: null,
      changeCount: 0,
      requestedAt: "2026-03-02T02:00:00Z",
      requestedBy: E2E_OTHER_USER.loginId,
      decidedAt: null,
      decidedBy: null,
      loadSeq: null,
    };
    pending.push(made);
    return route.fulfill({ 
      // 승인할 수 있는 다른 사람이 없다고 서버가 알린다 (D2 AD-502).
      json: { packId: "e2e-mine", outcome: "REQUESTED", request: made, warnings: [], approverAvailable: false },
    });
  });
  await page.route("**/api/v1/pack-load-decisions", (route) => {
    const body = route.request().postDataJSON() as { packId: string; seq: number; decision: string };
    sent.push({ url: route.request().url(), body });
    if (body.decision === "APPROVE") {
      return route.fulfill({
        status: 409,
        contentType: "application/problem+json",
        json: { code: "PACK_FOLDER_CHANGED", detail: "Pack e2e-theirs 의 폴더가 적재를 요청한 때와 다릅니다." },
      });
    }
    pending.splice(
      pending.findIndex((item) => item.packId === body.packId),
      1,
    );
    return route.fulfill({ json: { packId: body.packId, seq: body.seq, status: "REJECTED", outcome: null, warnings: [] } });
  });

  await openAsAdmin(page, context);
  await baseExpect(loader(page).getByTestId("approval-required")).toBeVisible();
  const requests = loader(page).getByRole("region", { name: "승인을 기다리는 적재 요청" });
  await baseExpect(requests.getByTestId("pack-load-requests-total")).toHaveText("1");

  // 적재가 아니라 요청을 보낸다.
  await loader(page).getByLabel("서버에 둔 Pack").selectOption("e2e-mine");
  await loader(page).getByRole("button", { name: "적재 요청", exact: true }).click();
  await baseExpect(loader(page).getByTestId("request-result")).toContainText("아직 적재되지 않았습니다");
  await baseExpect(loader(page).getByTestId("no-approver")).toContainText("승인할 수 있는 다른 사람이 없습니다");
  baseExpect(sent[0]?.url).toContain("/api/v1/pack-load-requests");
  baseExpect(sent[0]?.body).toEqual({ packId: "e2e-mine" });
  await baseExpect(requests.getByTestId("pack-load-requests-total")).toHaveText("2");

  // 내가 올린 요청에는 승인 단추가 없고 거둘 수만 있다. 남이 올린 요청에는 승인과 반려가 있다.
  const mine = requests.locator('tr[data-request-pack="e2e-mine"]');
  await baseExpect(mine.getByTestId("request-mine")).toBeVisible();
  await baseExpect(mine.getByRole("button", { name: "승인" })).toHaveCount(0);
  await baseExpect(mine.getByRole("button", { name: "요청 거두기" })).toBeVisible();
  const theirs = requests.locator('tr[data-request-pack="e2e-theirs"]');
  await baseExpect(theirs).toContainText("3 → 4");
  await baseExpect(theirs).toContainText("5줄");
  await baseExpect(theirs.getByTestId("request-by")).toHaveText("e2e-someone-else");

  // 이미 적재된 Pack 을 바꾸는 요청은 승인하기 전에 한 번 확인을 받는다. 그만두면 보내지 않는다.
  await theirs.getByRole("button", { name: "승인" }).click();
  await baseExpect(requests.getByTestId("approve-confirm")).toContainText("3 → 4");
  await requests.getByRole("button", { name: "그만두기" }).click();
  await baseExpect(requests.getByTestId("approve-confirm")).toHaveCount(0);
  baseExpect(sent).toHaveLength(1);
  // 서버가 승인을 받지 않으면 그 문구를 보인다.
  await theirs.getByRole("button", { name: "승인" }).click();
  await requests.getByRole("button", { name: "승인해 적재" }).click();
  await baseExpect(requests.getByTestId("request-refused")).toContainText("요청한 때와 다릅니다");
  baseExpect(sent[1]?.body).toEqual({ packId: "e2e-theirs", seq: 3, decision: "APPROVE" });

  // 반려하면 목록에서 빠진다.
  await theirs.getByRole("button", { name: "반려" }).click();
  await baseExpect(requests.getByTestId("request-decided")).toContainText("반려했습니다");
  baseExpect(sent[2]?.body).toEqual({ packId: "e2e-theirs", seq: 3, decision: "REJECT" });
  await baseExpect(requests.locator('tr[data-request-pack="e2e-theirs"]')).toHaveCount(0);
});
