import type { APIRequestContext, Locator, Page } from "@playwright/test";
import { E2E_OTHER_USER, E2E_USER, apiAs, expect, login, test } from "./fixtures";

// D-06 수용 기준: 조치 목록과 근거가 실제 API 에서 온다.
// D-07 수용 기준: 화면에서 확정하면 상태와 이력이 바뀐다.
//
// 자료는 서버의 시험용 실행이 넣는다 (server/api/src/test 의 E2eSeedData).
// - e2e-actions: 시험용 Pack 의 시나리오를 올려 조치까지 만들어 둔 Pack. 이 시험은 읽기만 한다.
// - e2e-changes: 확정과 보류의 시험이 쓴다. 시험마다 새 판을 올려 대기인 조치를 새로 만든다.
//   그래서 띄워 둔 서버를 다시 써도 시험이 서로의 조치를 건드리지 않는다.
//
// 화면은 서버가 준 값과 순서를 그대로 보여 줘야 한다. 다시 세거나 정렬하지 않는다.

const READ_PACK = "e2e-actions";
const WRITE_PACK = "e2e-changes";

type Action = {
  id: string;
  changeEventId: string;
  ruleNo: string;
  ruleLabel: string;
  actionText: string;
  priority: number;
  dueDate: string;
  status: string;
  appliesTo: string;
  target: { entityId: string; entityType: string; entityTypeLabel: string; entityKey: string; displayName: string | null };
  basis: {
    entity: { entityId: string; entityTypeLabel: string; entityKey: string; displayName: string | null };
    inputSourceId: string;
    inputSourceLabel: string;
    editionNo: number;
    effectiveDate: string;
  };
};

async function listActions(request: APIRequestContext, params: Record<string, string>) {
  // 한 번에 받을 수 있는 가장 큰 크기로 받는다. 시험 자료의 조치는 그보다 적다.
  const response = await request.get("/api/v1/actions", { params: { limit: "200", ...params } });
  expect(response.ok()).toBe(true);
  return (await response.json()) as { total: number; actions: Action[] };
}

function nextDay(date: string) {
  const next = new Date(`${date}T00:00:00Z`);
  next.setUTCDate(next.getUTCDate() + 1);
  return next.toISOString().slice(0, 10);
}

// 새 판을 올려 대기인 조치 하나를 새로 만든다. 지침 G-01 의 점검 주기를 고치면 그 지침 자신에 거는 조치가 나온다.
async function freshAction(request: APIRequestContext): Promise<Action> {
  const packs = (await (await request.get("/api/v1/packs")).json()) as {
    packs: { packId: string; inputSources: { inputSourceId: string; latestEdition: { effectiveDate: string } | null }[] }[];
  };
  const source = packs.packs.find((pack) => pack.packId === WRITE_PACK)?.inputSources.find((s) => s.inputSourceId === "guideline");
  const latest = source?.latestEdition?.effectiveDate;
  const first = latest ? nextDay(latest) : "2026-01-01";
  const run = Date.now();
  const upload = async (effectiveDate: string, cycle: number) => {
    const response = await request.post("/api/v1/editions", {
      multipart: {
        packId: WRITE_PACK,
        inputSourceId: "guideline",
        effectiveDate,
        file: {
          name: "지침.csv",
          mimeType: "text/csv",
          buffer: Buffer.from(`지침번호,제목,점검주기일\nG-01,조치 시험 ${run},${cycle}\n`, "utf-8"),
        },
      },
    });
    expect(response.ok()).toBe(true);
    return (await response.json()) as { changes: { changeEventId: string; itemKey: string }[] };
  };
  await upload(first, 30);
  const second = await upload(nextDay(first), 14);
  const change = second.changes.find((candidate) => candidate.itemKey === "G-01");
  expect(change).toBeDefined();
  const actions = await listActions(request, { packId: WRITE_PACK, changeEventId: change?.changeEventId ?? "" });
  // 조치가 하나도 없으면 이 시험은 뜻이 없다.
  const fresh = actions.actions[0];
  if (!fresh) {
    throw new Error("새 판을 올렸는데 조치가 만들어지지 않았습니다. 시험용 Pack 의 규칙을 확인하세요.");
  }
  expect(fresh.status).toBe("PENDING");
  return fresh;
}

// 목록이 그려질 때까지 기다린 뒤에 읽는다. 기다리지 않으면 응답이 오기 전의 빈 화면을 읽는다.
async function shownActionIds(page: Page) {
  const table = page.getByRole("table", { name: "조치 목록" });
  await expect(table).toBeVisible();
  return table.locator("tbody tr[data-action-id]").evaluateAll((rows) => rows.map((r) => r.getAttribute("data-action-id")));
}

function row(page: Page, actionId: string): Locator {
  return page.locator(`tr[data-action-id="${cssEscape(actionId)}"]`);
}

function detail(page: Page, actionId: string): Locator {
  return page.locator(`[data-detail-of="${cssEscape(actionId)}"]`);
}

// 조치의 id 에는 세로 막대와 역슬래시가 들어 있다. 속성 값으로 찾을 때 역슬래시와 따옴표를 가린다.
function cssEscape(value: string) {
  return value.replace(/\\/g, "\\\\").replace(/"/g, '\\"');
}

async function open(page: Page, actionId: string) {
  await row(page, actionId).getByRole("button", { name: "근거와 이력 보기" }).click();
  await expect(detail(page, actionId)).toBeVisible();
  // 이력이 다 올 때까지 기다린다. 기다리지 않고 다음 일을 하면, 늦게 온 이력의 답이 그 뒤의 상태를 담아 와
  // 화면이 시험의 기대보다 먼저 바뀐다 (예: 다른 곳에서 확정한 뒤에 온 답이 확정 단추를 없앤다).
  await expect(detail(page, actionId).getByRole("region", { name: "이력" })).not.toContainText("불러오는 중");
}

test("Pack 을 고르면 대기인 조치를 서버가 준 순서로 근거 조항과 그 판과 함께 보여 준다", async ({ page, request }) => {
  const expected = await listActions(request, { packId: READ_PACK, status: "PENDING" });
  expect(expected.total).toBeGreaterThan(1);

  await page.goto("/actions");
  await page.getByLabel("Pack").selectOption(READ_PACK);

  await expect(page.getByRole("table", { name: "조치 목록" })).toBeVisible();
  // 고른 Pack 과 상태는 주소에 남는다.
  await expect(page).toHaveURL(new RegExp(`packId=${READ_PACK}`));
  await expect(page.getByLabel("상태")).toHaveValue("PENDING");
  // 수는 서버가 준 값이고 순서는 서버가 준 그대로다 (기한이 이른 것부터).
  await expect(page.getByTestId("action-total")).toHaveText(`${expected.total}건`);
  expect(await shownActionIds(page)).toEqual(expected.actions.map((action) => action.id));
  // 한 줄에 해야 할 일, 대상, 기한, 우선순위, 상태, 근거 조항과 그 판이 있다.
  const first = expected.actions[0];
  if (!first) {
    throw new Error("읽을 조치가 없습니다.");
  }
  const line = row(page, first.id);
  await expect(line).toContainText(first.actionText);
  await expect(line).toContainText(first.ruleNo);
  await expect(line).toContainText(first.target.entityId);
  await expect(line).toContainText(first.dueDate);
  await expect(line).toContainText("대기");
  await expect(line).toContainText(first.basis.entity.entityId);
  // 근거 조항의 판의 입력 자료는 이름표로 보인다 (B-15). 시험용 Pack 의 매핑에는 식별자와 다른 이름표가 적혀 있다.
  expect(first.basis.inputSourceLabel).not.toBe(first.basis.inputSourceId);
  await expect(line).toContainText(`${first.basis.inputSourceLabel} ${first.basis.editionNo}판`);
  await expect(line).toContainText(first.basis.effectiveDate);
});

test("조치를 펼치면 근거 경로가 서버가 준 단계 그대로 나오고 이력이 없으면 없다고 말한다", async ({ page, request }) => {
  const all = await listActions(request, { packId: READ_PACK });
  const reached = all.actions.find((action) => action.appliesTo === "IMPACT_TARGET");
  const own = all.actions.find((action) => action.appliesTo === "CHANGE_TARGET");
  expect(reached).toBeDefined();
  expect(own).toBeDefined();
  if (!reached || !own) {
    return;
  }
  const scope = (await (await request.get("/api/v1/impact-scopes", { params: { changeEventId: reached.changeEventId, limit: "200" } })).json()) as {
    targets: { entityId: string; path: { startEntityId: string; asOf: string; steps: { relationId: string; relationType: string }[] } }[];
  };
  const target = scope.targets.find((candidate) => candidate.entityId === reached.target.entityId);
  const firstStep = target?.path.steps[0];
  if (!target || !firstStep) {
    throw new Error("영향 대상에 거는 조치의 대상이 그 변동의 영향 범위에 없습니다.");
  }

  await page.goto(`/actions?packId=${READ_PACK}&status=ALL`);
  await open(page, reached.id);
  // 경로가 어느 날짜의 관계로 닿았는지를 말로 적는다: 판의 적용일이면 변동 후, 그 전날이면 변동 전.
  const dates = (await (
    await request.get("/api/v1/impact-scopes", { params: { changeEventId: reached.changeEventId, limit: "1" } })
  ).json()) as { asOfPrevious: string; asOfEffective: string };
  const basis = target.path.asOf === dates.asOfEffective ? "변동 후의 관계" : "변동 전의 관계";
  expect([dates.asOfEffective, dates.asOfPrevious]).toContain(target.path.asOf);
  await expect(detail(page, reached.id).getByTestId("path-basis")).toHaveText(basis);

  // 근거 경로: 시작한 변동 대상, 닿은 날짜, 따라간 관계가 서버가 준 차례대로.
  const path = detail(page, reached.id).getByRole("region", { name: "근거 경로" });
  await expect(path).toContainText(target.path.startEntityId);
  await expect(path).toContainText(target.path.asOf);
  const steps = await path.locator("ol > li").evaluateAll((items) => items.map((item) => item.getAttribute("data-relation-id")));
  expect(steps).toEqual(target.path.steps.map((step) => step.relationId));
  await expect(path.locator("ol > li").first()).toContainText(firstStep.relationType);
  // 펼쳐서 읽기만 한 것은 목록을 낡게 하지 않는다.
  await expect(page.getByTestId("list-outdated")).toHaveCount(0);
  // 아직 아무도 확정하거나 보류하지 않았다.
  await expect(detail(page, reached.id).getByRole("region", { name: "이력" })).toContainText("아직 확정하거나 보류한 적이 없습니다");

  // 대상이 바뀐 개체 자신인 조치는 근거 경로가 없다고 말한다.
  await open(page, own.id);
  await expect(detail(page, own.id).getByRole("region", { name: "근거 경로" })).toContainText("근거 경로가 없습니다");
});

test("보류하고 확정하면 상태와 이력이 바뀐다", async ({ page, request }) => {
  const action = await freshAction(request);
  // 변동 하나의 조치만 걸러서 연다.
  await page.goto(`/actions?packId=${WRITE_PACK}&status=ALL&changeEventId=${encodeURIComponent(action.changeEventId)}`);
  await open(page, action.id);
  const panel = detail(page, action.id);

  // 사유 없이 보류하면 서버가 이유를 알리고 아무것도 바뀌지 않는다.
  await panel.getByRole("button", { name: "보류" }).click();
  await expect(panel.getByRole("alert")).toContainText("사유");
  await expect(row(page, action.id)).toContainText("대기");

  await panel.getByLabel("사유").fill("담당 부서의 답을 기다린다");
  await panel.getByRole("button", { name: "보류" }).click();

  await expect(row(page, action.id).getByTestId("status")).toHaveText("보류");
  const history = panel.getByRole("table", { name: "이력" });
  await expect(history.locator("tbody tr")).toHaveCount(1);
  await expect(history.locator("tbody tr").first()).toContainText("대기 → 보류");
  await expect(history.locator("tbody tr").first()).toContainText("담당 부서의 답을 기다린다");
  // 누가 했는지는 서버가 채운 값이다 (로그인 전에는 임시 아이디).
  await expect(history.locator("tbody tr").first()).toContainText(E2E_USER.loginId);
  // 언제 했는지는 서버가 준 시각(협정 세계시)을 설치 설정의 시간대로 바꿔 보인다. 서버가 준 값은 그대로 남아 있다.
  const session = (await (await request.get("/api/v1/session")).json()) as { timeZone: string };
  expect(session.timeZone).toBe("Asia/Seoul");
  const decidedAt = history.locator("tbody tr").first().locator("time");
  const instant = (await decidedAt.getAttribute("datetime")) ?? "";
  expect(instant).toMatch(/^\d{4}-\d{2}-\d{2}T[\d:.]+Z$/);
  // 한국 시간은 협정 세계시보다 아홉 시간 앞선다 (서머타임이 없다). 화면과 따로 셈한다.
  const expectedLocal = new Date(new Date(instant).getTime() + 9 * 60 * 60 * 1000).toISOString().slice(0, 19).replace("T", " ");
  await expect(decidedAt).toHaveText(expectedLocal);

  await panel.getByRole("button", { name: "확정" }).click();

  await expect(row(page, action.id).getByTestId("status")).toHaveText("확정");
  await expect(history.locator("tbody tr")).toHaveCount(2);
  await expect(history.locator("tbody tr").nth(1)).toContainText("보류 → 확정");
  // 확정된 조치는 완료하거나 보류로 돌릴 수 있다 (D2 AD-447). 다시 확정하거나 반려, 철회하는 단추는 없다.
  await expect(panel.getByRole("button", { name: "확정" })).toHaveCount(0);
  await expect(panel.getByRole("button", { name: "완료" })).toHaveCount(1);
  await expect(panel.getByRole("button", { name: "보류" })).toHaveCount(1);
  await expect(panel.getByRole("button", { name: "반려" })).toHaveCount(0);
  await expect(panel.getByRole("button", { name: "철회" })).toHaveCount(0);

  // 서버에 저장된 것이 같다.
  const stored = (await (await request.get("/api/v1/action", { params: { actionId: action.id } })).json()) as {
    action: { status: string };
    history: { toStatus: string }[];
  };
  expect(stored.action.status).toBe("CONFIRMED");
  expect(stored.history.map((entry) => entry.toStatus)).toEqual(["ON_HOLD", "CONFIRMED"]);
});

// B-23 수용 기준: 상태가 대기, 확정, 완료, 보류, 반려, 철회다. 표 밖의 바뀜은 단추가 없다 (서버가 조치마다 알려 준
// 것만 보인다). 모든 바뀜에 누가, 언제, 앞뒤, 사유가 남는다 (D7 7절, D2 AD-447).
test("확정한 조치를 보류로 돌렸다가 다시 확정해 완료하면 이력이 넷 남고 더 바꿀 수 없다", async ({ page, request }) => {
  const action = await freshAction(request);
  await page.goto(`/actions?packId=${WRITE_PACK}&status=ALL&changeEventId=${encodeURIComponent(action.changeEventId)}`);
  await open(page, action.id);
  const panel = detail(page, action.id);
  // 상태를 바꾸는 자리의 단추만 본다 (같은 펼친 곳에 담당자 바꾸기의 단추가 따로 있다).
  const names = () => panel.getByRole("region", { name: "상태 바꾸기" }).getByRole("button").allTextContents();

  // 대기: 서버가 알려 준 일 넷이 그 차례로 보인다.
  expect(await names()).toEqual(["확정", "보류", "반려", "철회"]);
  await panel.getByRole("button", { name: "확정" }).click();
  await expect(row(page, action.id).getByTestId("status")).toHaveText("확정");
  expect(await names()).toEqual(["완료", "보류"]);

  await panel.getByLabel("사유").fill("지금은 할 수 없어 미룬다");
  await panel.getByRole("button", { name: "보류" }).click();
  await expect(row(page, action.id).getByTestId("status")).toHaveText("보류");
  expect(await names()).toEqual(["확정", "반려", "철회"]);

  await panel.getByRole("button", { name: "확정" }).click();
  await expect(row(page, action.id).getByTestId("status")).toHaveText("확정");
  await panel.getByRole("button", { name: "완료" }).click();
  await expect(row(page, action.id).getByTestId("status")).toHaveText("완료");

  const history = panel.getByRole("table", { name: "이력" }).locator("tbody tr");
  await expect(history).toHaveCount(4);
  await expect(history.nth(0)).toContainText("대기 → 확정");
  await expect(history.nth(1)).toContainText("확정 → 보류");
  await expect(history.nth(1)).toContainText("지금은 할 수 없어 미룬다");
  await expect(history.nth(2)).toContainText("보류 → 확정");
  await expect(history.nth(3)).toContainText("확정 → 완료");
  await expect(history.nth(3)).toContainText(E2E_USER.loginId);
  // 끝난 조치에는 단추가 없다.
  await expect(panel.getByTestId("action-final")).toContainText("완료 상태의 조치는 바꿀 수 없습니다");
  await expect(panel.getByRole("region", { name: "상태 바꾸기" }).getByRole("button")).toHaveCount(0);
  const stored = (await (await request.get("/api/v1/action", { params: { actionId: action.id } })).json()) as {
    action: { status: string; allowedDecisions: string[] };
    history: { toStatus: string }[];
  };
  expect(stored.action.status).toBe("DONE");
  expect(stored.action.allowedDecisions).toEqual([]);
  expect(stored.history.map((entry) => entry.toStatus)).toEqual(["CONFIRMED", "ON_HOLD", "CONFIRMED", "DONE"]);
  // 상태로 거르는 목록에 완료가 있다.
  await page.goto(`/actions?packId=${WRITE_PACK}&status=DONE&changeEventId=${encodeURIComponent(action.changeEventId)}`);
  await expect(page.getByLabel("상태")).toHaveValue("DONE");
  await expect(row(page, action.id).getByTestId("status")).toHaveText("완료");
});

test("반려와 철회는 사유를 적어야 하고 하고 나면 바꿀 수 없다", async ({ page, request }) => {
  for (const [name, label, reason] of [
    ["반려", "반려", "이미 처리한 대상이다"],
    ["철회", "철회", "판이 잘못 올라왔다"],
  ] as const) {
    const action = await freshAction(request);
    await page.goto(`/actions?packId=${WRITE_PACK}&status=ALL&changeEventId=${encodeURIComponent(action.changeEventId)}`);
    await open(page, action.id);
    const panel = detail(page, action.id);

    // 사유 없이 누르면 서버가 알리고 아무것도 바뀌지 않는다.
    await panel.getByRole("button", { name }).click();
    await expect(panel.getByRole("alert")).toContainText(`${label}에는 사유가 반드시 있어야 합니다`);
    await expect(row(page, action.id).getByTestId("status")).toHaveText("대기");

    await panel.getByLabel("사유").fill(reason);
    await panel.getByRole("button", { name }).click();

    await expect(row(page, action.id).getByTestId("status")).toHaveText(label);
    const history = panel.getByRole("table", { name: "이력" }).locator("tbody tr");
    await expect(history).toHaveCount(1);
    await expect(history.first()).toContainText(`대기 → ${label}`);
    await expect(history.first()).toContainText(reason);
    await expect(panel.getByTestId("action-final")).toContainText(`${label} 상태의 조치는 바꿀 수 없습니다`);
    await expect(panel.getByRole("region", { name: "상태 바꾸기" }).getByRole("button")).toHaveCount(0);
  }
});

test("대기만 보는 목록에서 확정해도 방금 한 결과가 남고 목록을 다시 받으면 빠진다", async ({ page, request }) => {
  const action = await freshAction(request);
  // 처음 화면 그대로: 상태를 고르지 않으면 대기인 조치만 본다.
  await page.goto(`/actions?packId=${WRITE_PACK}&changeEventId=${encodeURIComponent(action.changeEventId)}`);
  await expect(page.getByLabel("상태")).toHaveValue("PENDING");
  await open(page, action.id);
  const panel = detail(page, action.id);

  await panel.getByRole("button", { name: "확정" }).click();

  // 줄과 펼친 곳이 그대로 남아 방금 한 결과가 보인다. 목록의 상태 칸과 펼친 곳이 같은 상태다.
  await expect(row(page, action.id).getByTestId("status")).toHaveText("확정");
  await expect(panel.getByRole("table", { name: "이력" }).locator("tbody tr")).toHaveCount(1);
  await expect(panel.getByRole("button", { name: "완료" })).toHaveCount(1);
  // 목록이 받았을 때의 것이라고 알린다.
  await expect(page.getByTestId("list-outdated")).toBeVisible();

  await page.getByRole("button", { name: "목록 다시 받기" }).click();

  // 다시 받으면 대기가 아닌 조치는 빠진다.
  await expect(page.getByTestId("list-outdated")).toHaveCount(0);
  await expect(row(page, action.id)).toHaveCount(0);
});

test("다른 사람이 먼저 확정한 조치를 옛 상태를 본 채 바꾸려 하면 알리고 지금의 상태로 고친다", async ({ page, request, baseURL }) => {
  const action = await freshAction(request);
  await page.goto(`/actions?packId=${WRITE_PACK}&status=ALL&changeEventId=${encodeURIComponent(action.changeEventId)}`);
  await open(page, action.id);
  const panel = detail(page, action.id);
  // 화면을 연 뒤에 다른 사람이 먼저 확정한다. 화면과 같은 사람이 다시 보낸 것은 거부가 아니라 성공이다 (D2 AD-325).
  const other = await apiAs(baseURL, E2E_OTHER_USER);
  const elsewhere = await other.post("/api/v1/action-decisions", { data: { actionId: action.id, decision: "CONFIRM", expectedRevision: 0, note: "먼저 확인했다" } });
  expect(elsewhere.ok()).toBe(true);
  await other.dispose();

  // 화면은 아직 한 번도 안 바뀐 대기로 알고 있다. 보류를 누른다: 확정 → 보류는 표에 있는 바뀜이지만, 본 뒤에
  // 조치가 바뀌어 서버가 거부한다 (B-24, D2 AD-449). 남이 한 확정을 모르고 되돌리지 않는다.
  await panel.getByLabel("사유").fill("기다린다");
  await panel.getByRole("button", { name: "보류" }).click();

  // 서버의 문구와 마지막 이력(누가 했는지)을 보여 주고, 화면의 상태와 이력을 지금의 것으로 고친다.
  await expect(panel.getByRole("alert")).toContainText("보신 뒤에 바뀌었습니다");
  await expect(panel.getByRole("alert")).toContainText("지금은 확정");
  await expect(row(page, action.id).getByTestId("status")).toHaveText("확정");
  await expect(panel.getByRole("table", { name: "이력" }).locator("tbody tr")).toHaveCount(1);
  await expect(panel.getByRole("table", { name: "이력" })).toContainText("먼저 확인했다");
  await expect(panel.getByRole("button", { name: "확정" })).toHaveCount(0);

  // 지금의 상태(확정)를 본 뒤에 다시 누르면 보류로 돌릴 수 있다.
  await panel.getByRole("button", { name: "보류" }).click();
  await expect(row(page, action.id).getByTestId("status")).toHaveText("보류");
  await expect(panel.getByRole("table", { name: "이력" }).locator("tbody tr")).toHaveCount(2);
  await expect(panel.getByRole("table", { name: "이력" }).locator("tbody tr").nth(1)).toContainText("확정 → 보류");
});

test("상태로 거르고 고른 것이 주소에 남아 새로 고쳐도 그대로다", async ({ page, request }) => {
  const confirmed = await listActions(request, { packId: READ_PACK, status: "CONFIRMED" });
  await page.goto(`/actions?packId=${READ_PACK}`);
  await expect(page.getByRole("table", { name: "조치 목록" })).toBeVisible();

  await page.getByLabel("상태").selectOption("CONFIRMED");

  await expect(page).toHaveURL(/status=CONFIRMED/);
  // 읽기만 하는 Pack 이라 확정된 조치가 없다. 없으면 없다고 말한다.
  expect(confirmed.total).toBe(0);
  await expect(page.getByText("해당하는 조치가 없습니다")).toBeVisible();
  await page.reload();
  await expect(page.getByLabel("Pack")).toHaveValue(READ_PACK);
  await expect(page.getByLabel("상태")).toHaveValue("CONFIRMED");
});

test("변동 감지 화면의 조치 수를 누르면 그 변동의 조치만 걸러서 연다", async ({ page, request }) => {
  const action = await freshAction(request);
  // 방금 올린 것과 같은 결과를 화면에서 다시 얻기 위해, 한 판을 더 화면으로 올린다.
  await page.goto("/changes");
  await page.getByLabel("Pack").selectOption(WRITE_PACK);
  await page.getByLabel("입력 자료").selectOption("guideline");
  const latest = (await page.getByTestId("latest-effective-date").textContent()) ?? "";
  await page.getByLabel("적용일").fill(nextDay(latest));
  await page.getByLabel("파일").setInputFiles({
    name: "지침.csv",
    mimeType: "text/csv",
    buffer: Buffer.from(`지침번호,제목,점검주기일\nG-01,조치로 가기 ${Date.now()},7\n`, "utf-8"),
  });
  await page.getByRole("button", { name: "올리기" }).click();
  const changed = page.getByRole("table", { name: "바뀐 항목" }).locator('tbody tr[data-item-key="G-01"]');
  await expect(changed).toContainText("처리됨");
  const changeEventId = (await changed.getAttribute("data-change-event-id")) ?? "";
  expect(changeEventId).not.toBe(action.changeEventId);

  await changed.getByRole("link", { name: /건$/ }).click();

  await expect(page).toHaveURL(/\/actions\?/);
  const expected = await listActions(request, { packId: WRITE_PACK, changeEventId });
  expect(await shownActionIds(page)).toEqual(expected.actions.map((candidate) => candidate.id));
  expect(expected.total).toBeGreaterThan(0);
  await expect(page.getByTestId("change-filter")).toContainText("변동 하나의 조치만");
});

// ── 나눠 주기 (D-13, D7 2절) ──────────────────────────────────────────

test("조치 목록에 전체 수와 지금 보는 자리가 나오고 주소의 건너뛸 수로 그 자리부터 열린다", async ({ page, request }) => {
  const expected = await listActions(request, { packId: READ_PACK, status: "PENDING" });
  expect(expected.total).toBeGreaterThan(2);

  await page.goto(`/actions?packId=${READ_PACK}&status=PENDING`);
  await expect(page.getByTestId("pager-position")).toHaveText(`전체 ${expected.total}건 가운데 1~${expected.total}번째`);
  await expect(page.getByRole("button", { name: "이전" })).toBeDisabled();
  await expect(page.getByRole("button", { name: "다음" })).toBeDisabled();

  // 둘째부터 연다. 수는 그대로이고 목록은 서버가 준 순서의 둘째부터다.
  await page.goto(`/actions?packId=${READ_PACK}&status=PENDING&offset=1`);
  await expect(page.getByTestId("pager-position")).toHaveText(`전체 ${expected.total}건 가운데 2~${expected.total}번째`);
  await expect(page.getByTestId("action-total")).toHaveText(`${expected.total}건`);
  expect(await shownActionIds(page)).toEqual(expected.actions.slice(1).map((action) => action.id));

  // 이전으로 돌아가면 처음부터이고 주소에서 건너뛸 수가 빠진다.
  await page.getByRole("button", { name: "이전" }).click();
  await expect(page.getByTestId("pager-position")).toHaveText(`전체 ${expected.total}건 가운데 1~${expected.total}번째`);
  await expect(page).not.toHaveURL(/offset=/);
  expect(await shownActionIds(page)).toEqual(expected.actions.map((action) => action.id));
});

test("전체 수를 넘긴 자리와 틀린 건너뛸 수는 화면이 멈추지 않고 알린다", async ({ page, request }) => {
  const expected = await listActions(request, { packId: READ_PACK, status: "PENDING" });

  await page.goto(`/actions?packId=${READ_PACK}&status=PENDING&offset=${expected.total + 10}`);
  await expect(page.getByText("이 자리에는 조치가 없습니다. 이전으로 돌아가세요.")).toBeVisible();
  await expect(page.getByTestId("action-total")).toHaveText(`${expected.total}건`);
  await expect(page.getByRole("button", { name: "이전" })).toBeEnabled();
  // 이전은 빈 쪽을 여러 번 지나지 않고 마지막 쪽으로 간다 (시험 자료는 한 쪽에 다 든다: 처음부터다).
  await page.getByRole("button", { name: "이전" }).click();
  await expect(page.getByTestId("pager-position")).toHaveText(`전체 ${expected.total}건 가운데 1~${expected.total}번째`);

  // 틀린 값은 서버가 알린다. 거르는 것을 바꾸면 처음부터 다시 본다.
  await page.goto(`/actions?packId=${READ_PACK}&status=PENDING&offset=abc`);
  await expect(page.getByRole("alert")).toContainText("건너뛸 수(offset)의 값이 틀렸습니다");
  await page.getByLabel("상태").selectOption("ALL");
  await expect(page).not.toHaveURL(/offset=/);
  await expect(page.getByRole("table", { name: "조치 목록" })).toBeVisible();
});

test("조치의 근거 경로는 그 조치의 대상 하나만 물어 받는다", async ({ page, request }) => {
  const expected = await listActions(request, { packId: READ_PACK, status: "PENDING" });
  const onImpactTarget = expected.actions.find((action) => action.appliesTo === "IMPACT_TARGET");
  if (!onImpactTarget) {
    throw new Error("시험 자료에 영향 대상에 거는 조치가 없습니다.");
  }
  const asked: string[] = [];
  page.on("request", (sent) => {
    if (sent.url().includes("/api/v1/impact-scopes")) {
      asked.push(sent.url());
    }
  });
  await page.goto(`/actions?packId=${READ_PACK}&status=PENDING`);

  await open(page, onImpactTarget.id);

  const path = detail(page, onImpactTarget.id).locator("ol li");
  await expect(path.first()).toBeVisible();
  expect(asked.length).toBeGreaterThan(0);
  for (const url of asked) {
    expect(new URL(url).searchParams.get("entityId")).toBe(onImpactTarget.target.entityId);
  }
});

// ── 개체의 표시 (D-09, D7 2절 "개체") ───────────────────────────────────

test("조치의 대상과 근거 조항과 근거 경로의 개체를 표시 이름과 유형의 이름표와 키로 보여 준다", async ({ page, request }) => {
  const expected = await listActions(request, { packId: READ_PACK, status: "PENDING" });
  const action = expected.actions.find((candidate) => candidate.appliesTo === "IMPACT_TARGET" && candidate.target.displayName);
  if (!action) {
    throw new Error("시험 자료에 표시 이름이 있는 영향 대상에 거는 조치가 없습니다.");
  }
  await page.goto(`/actions?packId=${READ_PACK}&status=PENDING`);

  // 목록: 대상과 근거 조항. 서버가 준 값 그대로다.
  const line = row(page, action.id);
  const target = line.locator(`[data-entity-id="${action.target.entityId}"]`);
  await expect(target.getByTestId("entity-name")).toHaveText(action.target.displayName ?? action.target.entityKey);
  await expect(target.getByTestId("entity-type")).toHaveText(`(${action.target.entityTypeLabel} ${action.target.entityKey})`);
  const basis = line.locator(`[data-entity-id="${action.basis.entity.entityId}"]`);
  await expect(basis.getByTestId("entity-name")).toHaveText(action.basis.entity.displayName ?? action.basis.entity.entityKey);

  // 근거 경로: 시작한 변동 대상과 단계의 개체.
  await open(page, action.id);
  const scope = (await (
    await request.get("/api/v1/impact-scopes", { params: { changeEventId: action.changeEventId, entityId: action.target.entityId } })
  ).json()) as {
    targets: {
      path: {
        start: { entityId: string; entityKey: string; displayName: string | null };
        steps: { source: { entityId: string; entityKey: string; displayName: string | null } }[];
      };
    }[];
  };
  const reached = scope.targets[0];
  if (!reached) {
    throw new Error("조치의 대상이 그 변동의 영향 범위에 없습니다.");
  }
  const path = detail(page, action.id).getByRole("region", { name: "근거 경로" });
  const start = path.locator("p").locator(`[data-entity-id="${reached.path.start.entityId}"]`);
  await expect(start.getByTestId("entity-name")).toHaveText(reached.path.start.displayName ?? reached.path.start.entityKey);
  const firstStep = reached.path.steps[0];
  if (!firstStep) {
    throw new Error("근거 경로에 단계가 없습니다.");
  }
  await expect(path.locator("ol > li").first().getByTestId("entity-name").first()).toHaveText(
    firstStep.source.displayName ?? firstStep.source.entityKey,
  );
});

// /code-review 121 이 짚은 것 (카드 D-21): 내보낸 파일의 행의 수는 화면의 전체 건수와 같아야 한다.
test("목록을 받은 뒤 상태를 바꿨으면 목록을 다시 받기 전에는 파일로 내보내지 못한다", async ({ page, request }) => {
  const action = await freshAction(request);
  // 대기인 것만 걸러서 연다: 확정하면 서버의 그 조건에서는 빠지지만 화면의 줄과 전체 건수는 받았을 때의 것이다.
  await page.goto(`/actions?packId=${WRITE_PACK}&status=PENDING&changeEventId=${encodeURIComponent(action.changeEventId)}`);
  const exports = page.getByRole("group", { name: "조치 목록 내보내기" });
  await expect(exports.getByRole("button", { name: "CSV" })).toBeEnabled();

  await open(page, action.id);
  await detail(page, action.id).getByRole("button", { name: "확정" }).click();
  await expect(row(page, action.id).getByTestId("status")).toHaveText("확정");

  // 지금 내보내면 파일의 행의 수가 화면의 전체 건수와 다르다: 막고 까닭을 알린다.
  await expect(page.getByTestId("list-outdated")).toContainText("파일로 받으려면");
  await expect(exports.getByRole("button", { name: "CSV" })).toBeDisabled();
  await expect(exports.getByRole("button", { name: "JSON" })).toBeDisabled();

  await page.getByRole("button", { name: "목록 다시 받기" }).click();
  await expect(page.getByTestId("list-outdated")).toHaveCount(0);
});

// B-25 수용 기준: 조치의 목록에 담당자가 보이고 "내 조치"와 "미배정"으로 거른다 (D7 6절, D2 AD-450).
// 거르는 일은 서버가 한다: 화면은 로그인한 사람의 아이디나 unassigned=true 를 보낼 뿐이다.
// 시험용 서버의 Pack 에는 배정 표가 없어 조치가 모두 미배정이다. 표로 담당자를 고르는 것은 서버의 시험
// (ActionAssigneeTest, ActionAssigneeApiTests)이 본다.
test("조치마다 담당자가 보이고 내 조치와 미배정으로 걸러 주소에 남는다", async ({ page, request }) => {
  const all = await listActions(request, { packId: READ_PACK });
  expect(all.total).toBeGreaterThan(0);
  await page.goto(`/actions?packId=${READ_PACK}&status=ALL`);
  const table = page.getByRole("table", { name: "조치 목록" });
  await expect(table).toBeVisible();
  // 가리지 않은 처음: 담당자 칸이 있고 배정 표가 없는 Pack 의 조치는 미배정이다.
  await expect(page.getByLabel("담당자")).toHaveValue("ALL");
  await expect(table.getByRole("columnheader", { name: "담당자" })).toBeVisible();
  await expect(table.locator("tbody tr[data-action-id]").first().getByTestId("assignee")).toHaveText("미배정");

  // 내 조치: 로그인한 사람의 아이디를 서버에 보낸다. 서버가 거른 수 그대로다 (이 Pack 에는 없다).
  const mine = page.waitForRequest((sent) => sent.url().includes("/api/v1/actions?") && sent.url().includes("assignee="));
  await page.getByLabel("담당자").selectOption("ME");
  expect(new URL((await mine).url()).searchParams.get("assignee")).toBe(E2E_USER.loginId);
  await expect(page).toHaveURL(/assignee=ME/);
  const expectedMine = await listActions(request, { packId: READ_PACK, assignee: E2E_USER.loginId });
  expect(expectedMine.total).toBe(0);
  await expect(page.getByText("해당하는 조치가 없습니다")).toBeVisible();

  // 미배정: unassigned=true 를 보낸다. 서버가 센 수가 그대로 보인다.
  const unassigned = page.waitForRequest((sent) => sent.url().includes("/api/v1/actions?") && sent.url().includes("unassigned=true"));
  await page.getByLabel("담당자").selectOption("UNASSIGNED");
  await unassigned;
  await expect(page).toHaveURL(/assignee=UNASSIGNED/);
  const expectedNone = await listActions(request, { packId: READ_PACK, unassigned: "true" });
  expect(expectedNone.total).toBe(all.total);
  await expect(page.getByTestId("pager-position")).toContainText(`전체 ${expectedNone.total}건`);
  // 새로 고쳐도 고른 것이 그대로다.
  await page.reload();
  await expect(page.getByLabel("담당자")).toHaveValue("UNASSIGNED");

  // 담당자가 있는 조치는 그 아이디가 보인다. 서버의 답의 첫 조치에 지어낸 아이디를 끼워 넣어 본다.
  await page.route("**/api/v1/actions?*", async (route) => {
    const response = await route.fetch();
    const body = (await response.json()) as { actions: { assignee: string | null }[] };
    body.actions[0]!.assignee = "지어낸-담당자";
    await route.fulfill({ response, json: body });
  });
  await page.getByLabel("담당자").selectOption("ALL");
  await expect(page).not.toHaveURL(/assignee=/);
  await expect(table.locator("tbody tr[data-action-id]").first().getByTestId("assignee")).toHaveText("지어낸-담당자");
  await page.unrouteAll({ behavior: "ignoreErrors" });
});

// B-26 수용 기준: 손으로 바꾸면 자동 배정의 이력이 남는다. 등록된 사용자로만, 사유를 적고 바꾼다. 끝난 조치는 바꾸지
// 못한다 (D7 7절 "담당자 바꾸기", D2 AD-451). 시험용 서버의 사용자: e2e-officer (담당자), e2e-admin (관리자).
test("담당자를 손으로 바꾸면 목록과 배정 이력에 남고, 본 뒤에 남이 바꿨으면 알리고, 끝난 조치는 바꾸지 못한다", async ({ page, request, baseURL }) => {
  const action = await freshAction(request);
  await page.goto(`/actions?packId=${WRITE_PACK}&status=ALL&changeEventId=${encodeURIComponent(action.changeEventId)}`);
  await open(page, action.id);
  const section = detail(page, action.id).getByRole("region", { name: "담당자" });
  // 배정 표가 없는 Pack 의 조치는 미배정으로 만들어진다. 배정의 이력도 없다.
  await expect(section.getByTestId("current-assignee")).toHaveText("미배정");
  await expect(section.getByRole("table", { name: "배정 이력" })).toHaveCount(0);
  // 고를 사람은 서버가 준 사용자의 목록이다.
  const users = (await (await request.get("/api/v1/assignable-users")).json()) as { users: string[] };
  expect(users.users).toEqual(expect.arrayContaining([E2E_USER.loginId, E2E_OTHER_USER.loginId]));
  const choices = await section.getByLabel("새 담당자").locator("option").allTextContents();
  expect(choices).toEqual(["고르세요", ...users.users]);
  // 고르기 전에는 누를 수 없다.
  await expect(section.getByRole("button", { name: "담당자 바꾸기" })).toBeDisabled();

  // 까닭 없이 바꾸면 서버가 알리고 아무것도 바뀌지 않는다.
  await section.getByLabel("새 담당자").selectOption(E2E_OTHER_USER.loginId);
  await section.getByRole("button", { name: "담당자 바꾸기" }).click();
  await expect(section.getByRole("alert")).toContainText("사유가 반드시 있어야 합니다");
  await expect(section.getByTestId("current-assignee")).toHaveText("미배정");

  await section.getByLabel("바꾸는 까닭").fill("맡을 사람을 정했다");
  await section.getByRole("button", { name: "담당자 바꾸기" }).click();

  await expect(section.getByTestId("current-assignee")).toHaveText(E2E_OTHER_USER.loginId);
  // 목록의 그 줄도 같은 담당자를 보인다.
  await expect(row(page, action.id).getByTestId("assignee")).toHaveText(E2E_OTHER_USER.loginId);
  const history = section.getByRole("table", { name: "배정 이력" }).locator("tbody tr");
  await expect(history).toHaveCount(1);
  await expect(history.first()).toContainText(`미배정 → ${E2E_OTHER_USER.loginId}`);
  await expect(history.first()).toContainText("손으로");
  await expect(history.first()).toContainText(E2E_USER.loginId);
  await expect(history.first()).toContainText("맡을 사람을 정했다");
  // 상태는 그대로다.
  await expect(row(page, action.id).getByTestId("status")).toHaveText("대기");
  // 지금의 담당자는 고를 목록에서 빠진다.
  expect(await section.getByLabel("새 담당자").locator("option").allTextContents()).not.toContain(E2E_OTHER_USER.loginId);

  // 화면을 연 뒤에 다른 사람이 담당자를 바꾼다. 화면은 옛 담당자를 본 채 바꾸려 한다: 서버가 거부하고 지금의 것으로 고친다.
  const other = await apiAs(baseURL, E2E_OTHER_USER);
  const elsewhere = await other.post("/api/v1/action-assignments", {
    data: { actionId: action.id, assignee: E2E_USER.loginId, expectedAssignmentRevision: 1, note: "다시 넘긴다" },
  });
  expect(elsewhere.ok()).toBe(true);
  await other.dispose();
  await section.getByLabel("새 담당자").selectOption(E2E_USER.loginId);
  await section.getByLabel("바꾸는 까닭").fill("내가 맡는다");
  await section.getByRole("button", { name: "담당자 바꾸기" }).click();
  await expect(section.getByRole("alert")).toContainText("보신 뒤에 바뀌었습니다");
  await expect(section.getByTestId("current-assignee")).toHaveText(E2E_USER.loginId);
  await expect(history).toHaveCount(2);
  await expect(history.nth(1)).toContainText(`${E2E_OTHER_USER.loginId} → ${E2E_USER.loginId}`);

  // "내 조치"로 거르면 이 조치가 나온다 (서버가 거른다).
  const mine = await listActions(request, { packId: WRITE_PACK, assignee: E2E_USER.loginId, changeEventId: action.changeEventId });
  expect(mine.actions.map((found) => found.id)).toContain(action.id);

  // 조치를 끝내면 (반려) 담당자를 바꿀 수 없다.
  const panel = detail(page, action.id);
  await panel.getByLabel("사유", { exact: true }).fill("할 필요가 없다");
  await panel.getByRole("button", { name: "반려" }).click();
  await expect(row(page, action.id).getByTestId("status")).toHaveText("반려");
  await expect(section.getByTestId("assignee-final")).toContainText("끝난 조치의 담당자는 바꿀 수 없습니다");
  await expect(section.getByRole("button")).toHaveCount(0);
  await expect(section.getByTestId("current-assignee")).toHaveText(E2E_USER.loginId);
});

// B-28 수용 기준: 조치의 배정, 확정, 완료 때 받는 사람의 수신함에 알림이 생긴다. 내 알림만 보이고, 읽음으로 표시하면
// 위 띠의 안 읽은 수가 준다. 메일은 보내지 않고 보낼 내용만 보인다 (D7 7절 "수신함", D2 AD-455).
// 수는 서버가 센 것과 견준다: 앞의 시험들이 같은 사람에게 알림을 남겨 두었다.
test("조치를 맡기고 확정하면 담당자의 수신함에 알림이 생기고 읽음으로 표시하면 안 읽은 수가 준다", async ({ request, browser, baseURL }) => {
  const action = await freshAction(request);
  // 담당자(e2e-officer)가 관리자(e2e-admin)에게 맡기고 확정한다: 관리자에게 알림 둘이 생긴다. 한 사람 자신에게는 없다.
  const mineBefore = (await (await request.get("/api/v1/notifications", { params: { limit: "1" } })).json()) as { total: number };
  const assigned = await request.post("/api/v1/action-assignments", {
    data: { actionId: action.id, assignee: E2E_OTHER_USER.loginId, expectedAssignmentRevision: 0, note: "맡긴다" },
  });
  expect(assigned.ok()).toBe(true);
  const confirmed = await request.post("/api/v1/action-decisions", {
    data: { actionId: action.id, decision: "CONFIRM", expectedRevision: 0, note: null },
  });
  expect(confirmed.ok()).toBe(true);
  const mineAfter = (await (await request.get("/api/v1/notifications", { params: { limit: "1" } })).json()) as { total: number };
  expect(mineAfter.total).toBe(mineBefore.total);

  // 관리자로 본다.
  const context = await browser.newContext({ baseURL });
  await login(context, E2E_OTHER_USER);
  const admin = await apiAs(baseURL, E2E_OTHER_USER);
  type Inbox = { total: number; unread: number; notifications: { id: number; kind: string; actionId: string; readAt: string | null }[] };
  const before = (await (await admin.get("/api/v1/notifications", { params: { limit: "200" } })).json()) as Inbox;
  const ours = before.notifications.filter((item) => item.actionId === action.id);
  // 가장 최근 것부터: 확정, 배정.
  expect(ours.map((item) => item.kind)).toEqual(["CONFIRMED", "ASSIGNED"]);
  expect(before.unread).toBeGreaterThanOrEqual(2);

  const page = await context.newPage();
  await page.goto("/");
  // 위 띠에 안 읽은 수가 보인다 (서버가 센 수).
  try {
    await expect(page.getByTestId("inbox-badge")).toHaveText(`(${before.unread})`);
  } catch (error) {
    // 수가 다르면 그 사이에 이 사람에게 알림이 더 생긴 것이다 (전체 실행에서 드물게 하나 많았다: 원인을 찾지 못했다).
    // 다시 나면 무엇이 생겼는지 알 수 있게, 수를 읽은 뒤에 생긴 알림을 오류에 싣는다.
    const now = (await (await admin.get("/api/v1/notifications", { params: { limit: "200" } })).json()) as Inbox & {
      notifications: { id: number; kind: string; actionId: string | null; actor?: string | null; createdAt?: string; title?: string }[];
    };
    const known = new Set(before.notifications.map((item) => item.id));
    const added = now.notifications.filter((item) => !known.has(item.id));
    throw new Error(
      `${error instanceof Error ? error.message : String(error)}\n수를 읽은 뒤에 생긴 알림 ${added.length}개 (지금 안 읽은 수 ${now.unread}): ${JSON.stringify(added)}`,
    );
  }
  await page.getByRole("link", { name: /수신함/ }).click();
  await expect(page.getByRole("heading", { name: "수신함" })).toBeVisible();
  await expect(page.getByTestId("inbox-unread")).toHaveText(`안 읽은 알림 ${before.unread}건`);
  const table = page.getByRole("table", { name: "알림" });
  // 서버가 준 차례 그대로다.
  const shown = await table.locator("tbody tr[data-notification-id]").evaluateAll((rows) =>
    rows.map((row) => Number(row.getAttribute("data-notification-id"))),
  );
  expect(shown).toEqual(before.notifications.slice(0, shown.length).map((item) => item.id));
  const confirmRow = table.locator(`tbody tr[data-notification-id="${ours[0]!.id}"]`);
  await expect(confirmRow).toContainText("확정");
  await expect(confirmRow).toContainText("조치가 확정되었습니다");
  await expect(confirmRow).toContainText(E2E_USER.loginId);
  // 내용을 펼치면 메일로 보낼 내용이고 보내지 않았다고 알린다.
  await confirmRow.getByRole("button", { name: "내용 보기" }).click();
  const body = table.locator(`td[data-body-of="${ours[0]!.id}"]`);
  await expect(body).toContainText("할 일:");
  await expect(body).toContainText("기한:");
  await expect(body.getByTestId("mail-status")).toHaveText("메일로 보낼 내용입니다. 메일은 보내지 않았습니다.");
  // 알림에서 그 변동의 조치로 간다.
  await expect(confirmRow.getByRole("link", { name: "그 변동의 조치 보기" })).toHaveAttribute(
    "href",
    `/actions?${new URLSearchParams({ packId: WRITE_PACK, status: "ALL", changeEventId: action.changeEventId })}`,
  );

  // 하나를 읽음으로 표시한다: 그 줄이 읽음이 되고 위 띠의 수가 하나 준다.
  await confirmRow.getByRole("button", { name: "읽음으로 표시" }).click();
  await expect(confirmRow.getByTestId("read-state")).toHaveText("읽음");
  await expect(page.getByTestId("inbox-unread")).toHaveText(`안 읽은 알림 ${before.unread - 1}건`);
  await expect(page.getByTestId("inbox-badge")).toHaveText(`(${before.unread - 1})`);
  // 안 읽은 것만: 방금 읽은 것은 빠진다.
  await page.getByLabel("안 읽은 것만").check();
  await expect(table.locator(`tbody tr[data-notification-id="${ours[0]!.id}"]`)).toHaveCount(0);
  await expect(table.locator(`tbody tr[data-notification-id="${ours[1]!.id}"]`)).toHaveCount(1);
  // 모두 읽음: 안 읽은 것이 없고 위 띠의 수가 사라진다.
  await page.getByRole("button", { name: "모두 읽음으로 표시" }).click();
  await expect(page.getByText("안 읽은 알림이 없습니다.")).toBeVisible();
  await expect(page.getByTestId("inbox-unread")).toHaveText("안 읽은 알림 0건");
  await expect(page.getByTestId("inbox-badge")).toHaveCount(0);
  const after = (await (await admin.get("/api/v1/notifications", { params: { limit: "200" } })).json()) as Inbox;
  expect(after.unread).toBe(0);
  expect(after.total).toBe(before.total);
  await admin.dispose();
  await context.close();
});

// B-29 수용 기준: 같은 변동과 같은 규칙의 조치를 한 줄로 묶어 대상의 수와 함께 보이고, 묶음을 한 번에 확정한다.
type Group = {
  changeEventId: string;
  ruleNo: string;
  actionText: string;
  total: number;
  counts: { status: string; count: number }[];
  earliestDueDate: string;
};

async function listGroups(request: APIRequestContext, params: Record<string, string>) {
  const response = await request.get("/api/v1/action-groups", { params: { limit: "200", ...params } });
  expect(response.ok()).toBe(true);
  return (await response.json()) as { total: number; groups: Group[] };
}

function groupRow(page: Page, ruleNo: string): Locator {
  return page.locator(`tr[data-group-rule="${cssEscape(ruleNo)}"]`);
}

test("묶어 보기를 켜면 변동과 규칙으로 묶은 줄이 서버가 준 순서와 수로 나오고, 묶음을 한 번에 확정하고 완료한다", async ({ page, request }) => {
  const action = await freshAction(request);
  const filter = { packId: WRITE_PACK, changeEventId: action.changeEventId };
  const groups = await listGroups(request, filter);
  const members = await listActions(request, filter);
  // 묶음의 수를 더하면 조치의 수다.
  expect(groups.groups.reduce((sum, group) => sum + group.total, 0)).toBe(members.total);

  // 처음에는 조치 하나하나의 목록이다. 묶어 보기를 켜면 주소에 남는다.
  await page.goto(`/actions?packId=${WRITE_PACK}&status=ALL&changeEventId=${encodeURIComponent(action.changeEventId)}`);
  await expect(page.getByRole("table", { name: "조치 목록" })).toBeVisible();
  // 고른 것은 주소에 있고 화면은 주소를 따라 그린다: 누른 뒤에 주소와 표시를 기다린다.
  await page.getByLabel("묶어 보기").click();
  await expect(page).toHaveURL(/view=groups/);
  await expect(page.getByLabel("묶어 보기")).toBeChecked();
  const table = page.getByRole("table", { name: "조치 묶음 목록" });
  await expect(table).toBeVisible();
  await expect(page.getByRole("table", { name: "조치 목록" })).toHaveCount(0);
  await expect(page.getByTestId("group-total")).toHaveText(`${groups.total}개`);
  // 서버가 준 순서 그대로다.
  expect(await table.locator("tbody tr[data-group-rule]").evaluateAll((rows) => rows.map((r) => r.getAttribute("data-group-rule")))).toEqual(
    groups.groups.map((group) => group.ruleNo),
  );
  const group = groups.groups.find((candidate) => candidate.ruleNo === action.ruleNo);
  if (!group) {
    throw new Error("새 조치의 묶음이 서버의 답에 없습니다.");
  }
  const line = groupRow(page, group.ruleNo);
  await expect(line.getByTestId("group-count")).toHaveText(`${group.total}건`);
  await expect(line.getByTestId("group-statuses")).toHaveText(`대기 ${group.total}`);
  await expect(line).toContainText(group.actionText);
  // 새로 고쳐도 묶어 보기다.
  await page.reload();
  await expect(page.getByLabel("묶어 보기")).toBeChecked();

  // 묶음을 펼치면 그 안의 조치가 서버가 준 순서로 보인다.
  await groupRow(page, group.ruleNo).getByRole("button", { name: "조치 보기" }).click();
  const inside = await listActions(request, { ...filter, ruleNo: group.ruleNo });
  const shown = page.locator(`[data-members-of="${cssEscape(group.ruleNo)}"]`);
  await expect(shown.locator("tr[data-member-id]")).toHaveCount(inside.total);
  expect(await shown.locator("tr[data-member-id]").evaluateAll((rows) => rows.map((r) => r.getAttribute("data-member-id")))).toEqual(
    inside.actions.map((member) => member.id),
  );

  // 한 번에 확정한다. 누르면 한 번 더 묻는다. 그만두면 아무것도 바뀌지 않는다.
  await groupRow(page, group.ruleNo).getByRole("button", { name: `대기 ${group.total}건 확정` }).click();
  await expect(groupRow(page, group.ruleNo).getByTestId("bulk-ask")).toContainText(`${group.total}건을 확정합니다`);
  await groupRow(page, group.ruleNo).getByRole("button", { name: "그만두기" }).click();
  expect((await listActions(request, { ...filter, ruleNo: group.ruleNo, status: "PENDING" })).total).toBe(group.total);
  await groupRow(page, group.ruleNo).getByRole("button", { name: `대기 ${group.total}건 확정` }).click();
  await groupRow(page, group.ruleNo).getByRole("button", { name: "확정하기" }).click();
  await expect(page.getByTestId("bulk-result")).toHaveText(`조치 ${group.total}건을 확정했습니다.`);
  await expect(groupRow(page, group.ruleNo).getByTestId("group-statuses")).toHaveText(`확정 ${group.total}`);
  await expect(shown.getByTestId("member-status").first()).toHaveText("확정");
  // 서버에서도 모두 확정이고 조치마다 이력이 한 줄 남았다.
  const confirmed = await listActions(request, { ...filter, ruleNo: group.ruleNo, status: "CONFIRMED" });
  expect(confirmed.total).toBe(group.total);
  const detail = (await (await request.get("/api/v1/action", { params: { actionId: action.id } })).json()) as {
    history: { toStatus: string; decidedBy: string }[];
  };
  expect(detail.history.map((entry) => [entry.toStatus, entry.decidedBy])).toEqual([["CONFIRMED", E2E_USER.loginId]]);

  // 이어서 한 번에 완료한다. 완료는 되돌릴 수 없다고 알린다.
  await groupRow(page, group.ruleNo).getByRole("button", { name: `확정 ${group.total}건 완료` }).click();
  await expect(groupRow(page, group.ruleNo).getByTestId("bulk-ask")).toContainText("완료는 되돌릴 수 없습니다");
  await groupRow(page, group.ruleNo).getByRole("button", { name: "완료하기" }).click();
  await expect(page.getByTestId("bulk-result")).toHaveText(`조치 ${group.total}건을 완료했습니다.`);
  await expect(groupRow(page, group.ruleNo).getByTestId("group-statuses")).toHaveText(`완료 ${group.total}`);
  // 끝난 묶음에는 한 번에 할 일이 없다.
  await expect(groupRow(page, group.ruleNo).getByRole("button", { name: /건 (확정|완료)$/ })).toHaveCount(0);

  // 묶음에서 조치의 목록으로 건너가면 그 규칙의 조치만 보이고, 파일의 행의 수도 같다.
  await shown.getByRole("link", { name: /조치의 목록에서 보기/ }).click();
  await expect(page.getByTestId("rule-filter")).toContainText(`규칙 ${group.ruleNo}`);
  await expect(page.getByTestId("action-total")).toHaveText(`${inside.total}건`);
  expect(await shownActionIds(page)).toEqual(inside.actions.map((member) => member.id));
});

test("묶음을 한 번에 확정하려는 사이 다른 사람이 하나를 바꿨으면 아무것도 바꾸지 않고 알린다", async ({ page, request, baseURL }) => {
  const action = await freshAction(request);
  const filter = { packId: WRITE_PACK, changeEventId: action.changeEventId, ruleNo: action.ruleNo };
  const before = await listActions(request, filter);
  await page.goto(`/actions?packId=${WRITE_PACK}&status=ALL&view=groups&changeEventId=${encodeURIComponent(action.changeEventId)}`);
  const line = groupRow(page, action.ruleNo);
  await line.getByRole("button", { name: `대기 ${before.total}건 확정` }).click();
  await expect(line.getByTestId("bulk-ask")).toBeVisible();

  // 화면이 조치를 받아 보내는 사이에 다른 사람이 하나를 보류한다: 화면이 받은 것이 옛것이 된다.
  const other = await apiAs(baseURL, E2E_OTHER_USER);
  let held = false;
  await page.route("**/api/v1/action-bulk-decisions", async (route) => {
    if (!held) {
      held = true;
      const response = await other.post("/api/v1/action-decisions", {
        data: { actionId: action.id, decision: "HOLD", expectedRevision: 0, note: "먼저 미뤘다" },
      });
      expect(response.ok()).toBe(true);
    }
    await route.continue();
  });
  await line.getByRole("button", { name: "확정하기" }).click();

  const result = page.getByTestId("bulk-result");
  await expect(result).toHaveRole("alert");
  await expect(result).toContainText("아무것도 바꾸지 않았습니다");
  await expect(result).toContainText("보신 뒤에 바뀌었습니다");
  // 아무것도 확정되지 않았다. 묶음은 지금의 상태로 다시 왔다.
  expect((await listActions(request, { ...filter, status: "CONFIRMED" })).total).toBe(0);
  await expect(groupRow(page, action.ruleNo).getByTestId("group-statuses")).toContainText("보류 1");
  await other.dispose();
});

test("묶음의 수를 본 뒤 누르기 전에 수가 바뀌었으면 보내지 않고 다시 확인하게 한다", async ({ page, request, baseURL }) => {
  const action = await freshAction(request);
  const filter = { packId: WRITE_PACK, changeEventId: action.changeEventId, ruleNo: action.ruleNo };
  const before = await listActions(request, filter);
  await page.goto(`/actions?packId=${WRITE_PACK}&status=ALL&view=groups&changeEventId=${encodeURIComponent(action.changeEventId)}`);
  const line = groupRow(page, action.ruleNo);
  await line.getByRole("button", { name: `대기 ${before.total}건 확정` }).click();
  await expect(line.getByTestId("bulk-ask")).toContainText(`${before.total}건을 확정합니다`);

  // 묻는 말을 보는 사이에 다른 사람이 하나를 확정했다: 대기의 수가 본 것과 달라졌다.
  const other = await apiAs(baseURL, E2E_OTHER_USER);
  const elsewhere = await other.post("/api/v1/action-decisions", {
    data: { actionId: action.id, decision: "CONFIRM", expectedRevision: 0 },
  });
  expect(elsewhere.ok()).toBe(true);
  let sent = false;
  await page.route("**/api/v1/action-bulk-decisions", async (route) => {
    sent = true;
    await route.continue();
  });
  await line.getByRole("button", { name: "확정하기" }).click();

  const result = page.getByTestId("bulk-result");
  await expect(result).toHaveRole("alert");
  await expect(result).toContainText(`${before.total}건에서 ${before.total - 1}건으로 바뀌었습니다`);
  await expect(result).toContainText("아무것도 바꾸지 않았습니다");
  // 한 번에 바꾸는 요청을 보내지 않았다. 확정된 것은 다른 사람이 한 하나뿐이다.
  expect(sent).toBe(false);
  expect((await listActions(request, { ...filter, status: "CONFIRMED" })).total).toBe(1);
  await expect(groupRow(page, action.ruleNo).getByTestId("group-statuses")).toContainText("확정 1");
  await other.dispose();
});

// B-31 수용 기준: 관리자가 변동을 철회하면 그 변동의 대기와 보류인 조치가 한꺼번에 철회되고, 되돌리면 되살아난다
// (D7 5절 "변동 이벤트의 철회", D2 AD-460).
test("관리자가 변동을 철회하면 대기인 조치가 거둬지고, 철회를 되돌리면 되살아난다. 담당자에게는 단추가 없다", async ({ page, request, browser, baseURL }) => {
  const action = await freshAction(request);
  const filter = { packId: WRITE_PACK, changeEventId: action.changeEventId };
  const before = await listActions(request, filter);
  const eventRow = (target: Page) => target.locator(`tr[data-listed-change-event-id="${cssEscape(action.changeEventId)}"]`);

  // 담당자: 철회의 칸을 열어 볼 수는 있지만 철회하는 단추가 없다.
  await page.goto(`/changes?packId=${WRITE_PACK}`);
  await eventRow(page).getByRole("button", { name: "철회", exact: true }).click();
  const officerPanel = page.locator(`[data-withdrawal-of="${cssEscape(action.changeEventId)}"]`);
  await expect(officerPanel.getByTestId("withdrawal-admin-only")).toBeVisible();
  await expect(officerPanel.getByRole("button", { name: "이 변동을 철회하기" })).toHaveCount(0);

  // 관리자.
  const context = await browser.newContext({ baseURL });
  await login(context, E2E_OTHER_USER);
  const admin = await context.newPage();
  await admin.goto(`/changes?packId=${WRITE_PACK}`);
  await eventRow(admin).getByRole("button", { name: "철회", exact: true }).click();
  const panel = admin.locator(`[data-withdrawal-of="${cssEscape(action.changeEventId)}"]`);
  await expect(panel.getByTestId("withdrawal-status")).toHaveText("처리됨");
  // 누르기 전에 그 변동의 조치가 상태마다 몇 건인지 보인다 (서버가 센 수다).
  await expect(panel.getByTestId("withdrawal-counts")).toHaveText(`대기 ${before.total}`);
  // 사유 없이는 누를 수 없다.
  await expect(panel.getByRole("button", { name: "이 변동을 철회하기" })).toBeDisabled();
  await panel.getByLabel("사유").fill("잘못 올린 판이다");
  await panel.getByRole("button", { name: "이 변동을 철회하기" }).click();

  await expect(panel.getByTestId("withdrawal-result")).toHaveText(`변동을 철회했습니다. 조치 ${before.total}건을 거뒀습니다.`);
  await expect(panel.getByTestId("withdrawal-status")).toHaveText("철회됨");
  await expect(panel.getByTestId("withdrawal-counts")).toHaveText(`철회 ${before.total}`);
  // 목록의 그 줄도 철회됨으로 바뀐다. 서버에서도 조치가 모두 철회다.
  await expect(eventRow(admin)).toContainText("철회됨");
  expect((await listActions(request, { ...filter, status: "WITHDRAWN" })).total).toBe(before.total);
  // 철회의 차례에 누가 왜 했는지가 남는다.
  const turns = panel.getByRole("table", { name: "철회의 차례" }).locator("tbody tr");
  await expect(turns).toHaveCount(1);
  await expect(turns.first()).toContainText(E2E_OTHER_USER.loginId);
  await expect(turns.first()).toContainText("잘못 올린 판이다");
  // 조치의 이력에 변동의 철회 때문이라는 것이 보인다.
  await admin.goto(`/actions?packId=${WRITE_PACK}&status=ALL&changeEventId=${encodeURIComponent(action.changeEventId)}`);
  await open(admin, action.id);
  await expect(detail(admin, action.id).getByTestId("history-cause")).toHaveText("(변동의 철회로)");
  await expect(detail(admin, action.id).getByTestId("action-final")).toBeVisible();

  // 되돌린다: 조치가 대기로 되살아난다.
  await admin.goto(`/changes?packId=${WRITE_PACK}`);
  await eventRow(admin).getByRole("button", { name: "철회 보기" }).click();
  await panel.getByLabel("사유").fill("잘못 철회했다");
  await panel.getByRole("button", { name: "철회 되돌리기" }).click();
  await expect(panel.getByTestId("withdrawal-result")).toHaveText(`철회를 되돌렸습니다. 조치 ${before.total}건이 되살아났습니다.`);
  await expect(panel.getByTestId("withdrawal-status")).toHaveText("처리됨");
  await expect(turns).toHaveCount(2);
  expect((await listActions(request, { ...filter, status: "PENDING" })).total).toBe(before.total);
  await context.close();
});
