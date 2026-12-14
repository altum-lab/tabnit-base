import type { Page } from "@playwright/test";
import { expect, test } from "./fixtures";

// B-21 수용 기준: 변동 하나에 지금의 규칙을 쓰기 없이 돌려 조치의 후보를 본다 (D7 6절, D2 AD-441).
//
// 변동 감지 화면의 변동 이벤트 목록의 줄에서 "규칙 돌려 보기"를 누른다. 화면은 서버(simulateRules)가 준 수와 줄을 그대로
// 보여 준다. 자료는 서버의 시험용 실행이 넣는다 (E2eSeedData): e2e-actions 는 조치까지 만들어 둔 Pack, e2e-failed 는
// 변동이 실패로 남아 있는 Pack 이다. 이 시험은 읽기만 한다.

type Change = { changeEventId: string; actionCount: number; status: string };
type Simulation = {
  outcome: string;
  actionCount: number;
  impact: { targetCount: number } | null;
  actions: { action: { ruleNo: string; dueDate: string; actionText: string }; storedState: string }[];
  failures: { ruleNo: string; code: string }[];
  stored: { compared: boolean; actionCount: number; onlyStoredCount: number };
};

// 이 파일의 시험들은 서버의 답을 가로채 바꿔 끼운다 (page.route). 시험이 끝날 때 아직 오가는 요청이 있으면
// 가로챈 쪽이 "시험이 끝났다"는 오류를 내고 그 시험이 실패로 적힌다 (기대한 값은 다 맞았는데도). 시험마다 끝에
// 가로채기를 걷고, 걷는 동안 오가던 요청의 오류는 버린다. 기대하는 값은 바꾸지 않는다.
test.afterEach(async ({ page }) => {
  await page.unrouteAll({ behavior: "ignoreErrors" });
});

function list(page: Page) {
  return page.getByRole("region", { name: "변동 이벤트" });
}

function panel(page: Page) {
  return page.getByRole("region", { name: "규칙을 돌려 본 결과" });
}

async function open(page: Page, packId: string) {
  await page.goto("/changes");
  await page.getByLabel("Pack", { exact: true }).selectOption(packId);
  await expect(list(page).getByRole("table", { name: "변동 이벤트" })).toBeVisible();
}

test("처리된 변동에 규칙을 돌려 보면 만들어질 조치가 서버가 준 그대로 나오고 저장된 것과 같다고 알린다", async ({ page, request }) => {
  const changes = (
    (await (await request.get("/api/v1/change-events", { params: { packId: "e2e-actions" } })).json()) as { changes: Change[] }
  ).changes;
  const index = changes.findIndex((change) => change.actionCount > 0);
  expect(index).toBeGreaterThanOrEqual(0);
  const change = changes[index]!;
  const answer = (await (
    await request.get("/api/v1/rule-simulation", { params: { changeEventId: change.changeEventId } })
  ).json()) as Simulation;
  expect(answer.outcome).toBe("WOULD_CREATE");
  expect(answer.actionCount).toBe(change.actionCount);

  await open(page, "e2e-actions");
  const row = list(page).locator("tbody tr").nth(index);
  await row.getByRole("button", { name: "규칙 돌려 보기" }).click();

  const outcome = panel(page).getByTestId("simulation-outcome");
  await expect(outcome).toContainText("저장하지 않았습니다");
  await expect(outcome).toContainText(`만들어질 조치 ${answer.actionCount}`);
  await expect(outcome).toContainText(`영향 대상 ${answer.impact!.targetCount}`);
  // 처리된 변동은 다시 처리되지 않는다: 돌려 본 조치가 만들어진다는 뜻으로 읽히지 않게 적는다.
  await expect(panel(page).getByTestId("simulation-processed")).toContainText("다시 처리되지 않습니다");
  // 저장된 조치와 견준 것.
  await expect(panel(page).getByTestId("simulation-stored")).toContainText(`저장된 조치 ${answer.stored.actionCount}`);
  await expect(panel(page).getByTestId("simulation-stored")).toContainText("나오지 않는 것 0");
  // 줄은 서버가 준 차례 그대로다.
  const rows = panel(page).getByRole("table", { name: "만들어질 조치" }).locator("tbody tr");
  await expect(rows).toHaveCount(answer.actions.length);
  for (const [at, candidate] of answer.actions.entries()) {
    await expect(rows.nth(at)).toContainText(candidate.action.ruleNo);
    await expect(rows.nth(at)).toContainText(candidate.action.actionText);
    await expect(rows.nth(at)).toContainText(candidate.action.dueDate);
    await expect(rows.nth(at).getByTestId("stored-state")).toHaveText("이미 있습니다 (같음)");
  }
  // 돌려 본 것은 아무것도 바꾸지 않았다: 목록의 조치의 수가 그대로다.
  await page.reload();
  await page.getByLabel("Pack", { exact: true }).selectOption("e2e-actions");
  await expect(list(page).locator("tbody tr").nth(index).getByTestId("action-count")).toHaveText(String(change.actionCount));
});

test("실패한 변동에 규칙을 돌려 보면 처리하면 실패한다고 어느 규칙이 왜 그런지와 함께 알린다", async ({ page, request }) => {
  const changes = (
    (await (await request.get("/api/v1/change-events", { params: { packId: "e2e-failed" } })).json()) as { changes: Change[] }
  ).changes;
  const index = changes.findIndex((change) => change.status === "FAILED");
  expect(index).toBeGreaterThanOrEqual(0);
  const answer = (await (
    await request.get("/api/v1/rule-simulation", { params: { changeEventId: changes[index]!.changeEventId } })
  ).json()) as Simulation;
  expect(answer.outcome).toBe("WOULD_FAIL");
  expect(answer.failures.length).toBeGreaterThan(0);

  await open(page, "e2e-failed");
  await list(page).locator("tbody tr").nth(index).getByRole("button", { name: "규칙 돌려 보기" }).click();

  const outcome = panel(page).getByTestId("simulation-outcome");
  await expect(outcome).toContainText("저장하지 않았습니다");
  await expect(outcome).toContainText("지금 처리하면 실패합니다");
  await expect(outcome).toContainText("규칙 실행");
  // 처리되지 않은 변동에는 그 말이 없다: 고친 뒤 다시 처리하면 만들어진다.
  await expect(panel(page).getByTestId("simulation-processed")).toHaveCount(0);
  const failures = panel(page).getByRole("list", { name: "실패하는 규칙" }).getByRole("listitem");
  await expect(failures).toHaveCount(answer.failures.length);
  await expect(failures.first()).toContainText(`규칙 ${answer.failures[0]!.ruleNo}`);
  // 무엇을 하면 되는지까지 적는다.
  await expect(failures.first()).toContainText("규칙의 기한 일수를 고쳐 Pack 을 다시 적재하세요");
  await expect(panel(page).getByRole("table", { name: "만들어질 조치" })).toHaveCount(0);
  // 처리되지 않은 변동에는 견줄 저장된 조치가 없다.
  await expect(panel(page).getByTestId("simulation-stored")).toHaveCount(0);
});

test("규칙을 고친 뒤라면 새로 생길 조치와 내용이 달라진 조치와 더는 나오지 않는 조치의 수를 가려 보인다", async ({ page, request }) => {
  const changes = (
    (await (await request.get("/api/v1/change-events", { params: { packId: "e2e-actions" } })).json()) as { changes: Change[] }
  ).changes;
  const index = changes.findIndex((change) => change.actionCount > 0);
  // 시험용 서버의 규칙은 고치지 않는다. 서버의 답에서 견준 결과만 바꿔 끼운다.
  await page.route("**/api/v1/rule-simulation?*", async (route) => {
    const response = await route.fetch();
    const body = (await response.json()) as Simulation;
    body.actions[0]!.storedState = "NEW";
    if (body.actions.length > 1) {
      body.actions[1]!.storedState = "DIFFERENT";
    }
    body.stored.onlyStoredCount = 3;
    await route.fulfill({ response, json: body });
  });
  await open(page, "e2e-actions");
  await list(page).locator("tbody tr").nth(index).getByRole("button", { name: "규칙 돌려 보기" }).click();

  const rows = panel(page).getByRole("table", { name: "만들어질 조치" }).locator("tbody tr");
  await expect(rows.nth(0).getByTestId("stored-state")).toHaveText("새로 생깁니다");
  if ((await rows.count()) > 1) {
    await expect(rows.nth(1).getByTestId("stored-state")).toHaveText("이미 있습니다 (내용이 다름)");
  }
  await expect(panel(page).getByTestId("simulation-stored")).toContainText("나오지 않는 것 3");
});

test("다른 줄을 누르면 그 변동의 결과로 바뀌고, 서버가 답하지 않으면 그 사실을 알린다", async ({ page, request }) => {
  const changes = (
    (await (await request.get("/api/v1/change-events", { params: { packId: "e2e-actions" } })).json()) as { changes: Change[] }
  ).changes;
  expect(changes.length).toBeGreaterThan(1);
  await open(page, "e2e-actions");
  const rows = list(page).locator("tbody tr");

  await rows.nth(0).getByRole("button", { name: "규칙 돌려 보기" }).click();
  await expect(panel(page)).toHaveAttribute("data-change-event-id", changes[0]!.changeEventId);
  await expect(panel(page).getByTestId("simulation-outcome")).toBeVisible();

  await rows.nth(1).getByRole("button", { name: "규칙 돌려 보기" }).click();
  await expect(panel(page)).toHaveAttribute("data-change-event-id", changes[1]!.changeEventId);
  await expect(panel(page).getByTestId("simulation-outcome")).toBeVisible();

  await page.route("**/api/v1/rule-simulation?*", (route) => route.abort());
  await rows.nth(0).getByRole("button", { name: "규칙 돌려 보기" }).click();
  await expect(panel(page).getByRole("alert")).toContainText("서버에 연결하지 못했습니다");
  // 목록은 그대로다.
  await expect(list(page).getByRole("table", { name: "변동 이벤트" })).toBeVisible();
});

test("처리된 변동이 지금은 실패한다면 저장된 조치와 견주지 못했다고 적는다", async ({ page, request }) => {
  const changes = (
    (await (await request.get("/api/v1/change-events", { params: { packId: "e2e-actions" } })).json()) as { changes: Change[] }
  ).changes;
  const index = changes.findIndex((change) => change.actionCount > 0);
  const stored = changes[index]!.actionCount;
  // 시험용 서버의 규칙은 고치지 않는다. 서버의 답을 규칙이 실패한 것으로 바꿔 끼운다: 실패하면 만들어질 조치가 없어
  // 서버는 저장된 조치 전부를 "지금은 나오지 않는 것"으로 센다.
  await page.route("**/api/v1/rule-simulation?*", async (route) => {
    const response = await route.fetch();
    const body = (await response.json()) as Record<string, unknown> & Simulation;
    Object.assign(body, { outcome: "WOULD_FAIL", failedStage: "RULES", failureCode: "RULE_FAILED", actionCount: 0, actions: [] });
    body.failures = [{ ruleNo: "0001", code: "VALUE_FORMAT_MISMATCH" }];
    body.stored.onlyStoredCount = body.stored.actionCount;
    await route.fulfill({ response, json: body });
  });
  await open(page, "e2e-actions");
  await list(page).locator("tbody tr").nth(index).getByRole("button", { name: "규칙 돌려 보기" }).click();

  await expect(panel(page).getByTestId("simulation-outcome")).toContainText("지금 처리하면 실패합니다");
  const line = panel(page).getByTestId("simulation-stored");
  await expect(line).toContainText(`저장된 조치 ${stored}`);
  await expect(line).toContainText("견주지 못했습니다");
  // 저장된 조치가 더는 나오지 않는다는 뜻으로 읽히는 수를 적지 않는다.
  await expect(line).not.toContainText("나오지 않는 것");
});

// ── B-22: 꺼 둔 규칙을 켠 것으로 돌려 본다 (D2 AD-443) ───────────────────────────

test("꺼 둔 규칙이 없는 Pack 에서는 켠 것으로 돌려 보는 칸이 없다", async ({ page, request }) => {
  const changes = (
    (await (await request.get("/api/v1/change-events", { params: { packId: "e2e-actions" } })).json()) as { changes: Change[] }
  ).changes;
  await open(page, "e2e-actions");
  await list(page).locator("tbody tr").nth(0).getByRole("button", { name: "규칙 돌려 보기" }).click();

  await expect(panel(page)).toHaveAttribute("data-change-event-id", changes[0]!.changeEventId);
  await expect(panel(page).getByTestId("simulation-outcome")).toBeVisible();
  await expect(panel(page).getByLabel("꺼 둔 규칙도 켠 것으로 돌려 본다")).toHaveCount(0);
});

test("꺼 둔 규칙이 있으면 켠 것으로 돌려 볼 수 있고, 꺼 둔 규칙에서 나온 조치를 가려 보인다", async ({ page, request }) => {
  const changes = (
    (await (await request.get("/api/v1/change-events", { params: { packId: "e2e-actions" } })).json()) as { changes: Change[] }
  ).changes;
  const index = changes.findIndex((change) => change.actionCount > 0);
  // 시험용 서버에는 꺼 둔 규칙이 없다. 서버의 답을 꺼 둔 규칙이 하나 있는 것으로 바꿔 끼운다:
  // 켠 것으로 돌려 달라고 하면 첫 조치를 꺼 둔 규칙에서 나온 것으로 표시해 답한다.
  const asked: string[] = [];
  await page.route("**/api/v1/rule-simulation?*", async (route) => {
    const url = new URL(route.request().url());
    asked.push(url.searchParams.get("includeDisabled") ?? "없음");
    const response = await route.fetch();
    const body = (await response.json()) as Record<string, unknown> & {
      actions: { fromDisabledRule: boolean }[];
    };
    const included = url.searchParams.get("includeDisabled") === "true";
    Object.assign(body, { disabledRuleCount: 1, includeDisabled: included });
    if (included) {
      body.actions[0]!.fromDisabledRule = true;
    }
    await route.fulfill({ response, json: body });
  });
  await open(page, "e2e-actions");
  await list(page).locator("tbody tr").nth(index).getByRole("button", { name: "규칙 돌려 보기" }).click();

  // 처음에는 끈 채로 돌린다: 처리할 때와 같다.
  const box = panel(page).getByLabel("꺼 둔 규칙도 켠 것으로 돌려 본다");
  await expect(box).not.toBeChecked();
  await expect(panel(page).getByTestId("simulation-disabled")).toContainText("꺼 둔 규칙 1");
  await expect(panel(page).getByTestId("from-disabled")).toHaveCount(0);

  await box.check();

  // 칸을 켜면 화면이 다시 묻는다. 답이 올 때까지 결과의 칸이 화면에 없다 (돌려 보는 중의 글만 보인다). 전체 실행에서
  // 드물게 이 답이 기본의 한도 (5초)를 넘겨 떨어졌다 (실패의 기록: 켜기 전의 글을 한 번 본 뒤 한도까지 칸이 없었다).
  // 아래에서 끌 때와 같은 한도로 기다린다. 무엇을 보는지는 그대로다: 켠 것으로 돌린 답의 글과 서버에 물은 값.
  await expect(panel(page).getByTestId("simulation-outcome")).toContainText("꺼 둔 규칙을 켠 것으로 돌렸습니다", { timeout: 20_000 });
  const rows = panel(page).getByRole("table", { name: "만들어질 조치" }).locator("tbody tr");
  await expect(rows.nth(0).getByTestId("from-disabled")).toHaveText("꺼 둔 규칙");
  await expect(panel(page).getByTestId("from-disabled")).toHaveCount(1);
  // 서버에 켠 것으로 돌려 달라고 물었다.
  expect(asked.at(-1)).toBe("true");

  await box.uncheck();
  // 끈 채로 다시 돌린 답이 올 때까지 기다린다. 다시 돌리는 동안에는 결과의 칸과 표가 화면에 없다 (돌려 보는 중의 글만
  // 보인다): 그 사이에는 "켠 것으로 돌렸다는 글이 없다"와 "꺼 둔 규칙의 표시가 0개다"가 답이 오기 전에도 맞아 버리고,
  // 그러면 바로 아래에서 서버에 물은 것을 볼 때 새 요청이 아직 나가지 않았을 수 있다 (흔들린 까닭으로 본다).
  // 그래서 없는 것을 보기 전에, 새 요청이 나간 것과 결과의 칸이 다시 보이는 것을 먼저 기다린다.
  await expect.poll(() => asked.at(-1), { timeout: 20_000 }).not.toBe("true");
  await expect(panel(page).getByTestId("simulation-outcome")).toBeVisible({ timeout: 20_000 });
  await expect(panel(page).getByTestId("simulation-outcome")).not.toContainText("꺼 둔 규칙을 켠 것으로 돌렸습니다");
  await expect(panel(page).getByTestId("from-disabled")).toHaveCount(0);
  // 시험이 끝날 때 아직 오가는 요청이 있어도 깨지지 않게 한다.
  await page.unrouteAll({ behavior: "ignoreErrors" });
});
