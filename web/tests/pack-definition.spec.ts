import type { Page } from "@playwright/test";
import { expect, test } from "./fixtures";

// B-19 수용 기준: 적재된 Pack 의 유형, 속성, 관계 유형과 영향 방향, 제약, 입력 자료와 매핑, 규칙을 화면으로 본다.
// 고치는 단추가 없다 (D7 8절 "Pack 의 정의", D2 AD-415).
//
// 화면은 서버(getPackDefinition)가 준 정의를 그 순서 그대로 보여 준다. 다시 세거나 정렬하지 않는다.
// 자료는 서버의 시험용 실행이 적재해 둔 Pack 이다 (E2eSeedData): 시험용 Pack 의 사본과 두 예시 Pack.

type Definition = {
  label: string;
  entityTypes: { name: string; label: string; parents: string[] }[];
  attributes: { name: string }[];
  relationTypes: { name: string; impactDirection: string }[];
  inputSources: { inputSourceId: string; requiredColumns: string[] }[];
  rules: { ruleNo: string; actionText: string; dueInDays: number }[];
  constraints: string;
};

async function open(page: Page, packId: string) {
  await page.goto("/pack-definition");
  await page.getByLabel("Pack", { exact: true }).selectOption(packId);
  await expect(page.getByTestId("definition")).toHaveAttribute("data-pack-id", packId);
}

async function names(page: Page, table: string, attribute: string) {
  return page
    .getByRole("table", { name: table })
    .locator("tbody tr")
    .evaluateAll((rows, name) => rows.map((row) => row.getAttribute(name)), attribute);
}

for (const packId of ["e2e-actions", "manufacturing-safety", "retirement-pension"]) {
  test(`${packId}: 정의의 항목이 서버가 준 수와 순서 그대로 보인다`, async ({ page, request }) => {
    const answer = (await (await request.get("/api/v1/pack-definition", { params: { packId } })).json()) as Definition;
    expect(answer.entityTypes.length).toBeGreaterThan(3);

    await open(page, packId);

    expect(await names(page, "개체 유형", "data-name")).toEqual(answer.entityTypes.map((type) => type.name));
    expect(await names(page, "속성", "data-name")).toEqual(answer.attributes.map((attribute) => attribute.name));
    expect(await names(page, "관계 유형", "data-name")).toEqual(answer.relationTypes.map((type) => type.name));
    expect(await names(page, "입력 자료와 매핑", "data-input-source-id")).toEqual(
      answer.inputSources.map((source) => source.inputSourceId),
    );
    expect(await names(page, "규칙", "data-rule-no")).toEqual(answer.rules.map((rule) => rule.ruleNo));
    // 수는 서버가 준 목록의 길이를 그대로 적은 것이다.
    await expect(page.getByTestId("count-entity-types")).toHaveText(String(answer.entityTypes.length));
    await expect(page.getByTestId("count-relation-types")).toHaveText(String(answer.relationTypes.length));
    await expect(page.getByTestId("count-rules")).toHaveText(String(answer.rules.length));
  });
}

test("유형의 이름표와 상위 유형, 관계 유형의 영향 방향, 규칙의 할 일과 기한이 보인다", async ({ page, request }) => {
  const packId = "e2e-actions";
  const answer = (await (await request.get("/api/v1/pack-definition", { params: { packId } })).json()) as Definition;
  await open(page, packId);

  const child = answer.entityTypes.find((type) => type.parents.length > 0)!;
  expect(child, "상위 유형이 있는 유형이 시험 자료에 있어야 한다").toBeTruthy();
  const typeRow = page.getByRole("table", { name: "개체 유형" }).locator(`tbody tr[data-name="${child.name}"]`);
  await expect(typeRow).toContainText(child.label);
  await expect(typeRow).toContainText(child.parents[0]!);

  // 영향 방향은 한국어로 풀어 적는다.
  const relationRows = page.getByRole("table", { name: "관계 유형" }).locator("tbody tr");
  await expect(relationRows.first()).toContainText(/출발에서 도착으로|도착에서 출발로|양쪽|퍼지지 않음/);

  const rule = answer.rules[0]!;
  const ruleRow = page.getByRole("table", { name: "규칙" }).locator(`tbody tr[data-rule-no="${rule.ruleNo}"]`);
  await expect(ruleRow).toContainText(rule.actionText);
  await expect(ruleRow).toContainText(`${rule.dueInDays}일`);

  const source = answer.inputSources[0]!;
  const sourceRow = page
    .getByRole("table", { name: "입력 자료와 매핑" })
    .locator(`tbody tr[data-input-source-id="${source.inputSourceId}"]`);
  await expect(sourceRow).toContainText(source.requiredColumns[0]!);

  // 제약은 파일의 글 그대로다.
  await expect(page.getByTestId("constraints")).toHaveText(answer.constraints.trim() === "" ? "" : answer.constraints, {
    useInnerText: false,
  });
});

test("고치는 단추가 없고 Pack 을 고르기 전에는 정의가 없다", async ({ page }) => {
  await page.goto("/pack-definition");
  await expect(page.getByTestId("definition")).toHaveCount(0);
  await expect(page.getByText("Pack 을 고르면 그 정의가 나옵니다")).toBeVisible();

  await page.getByLabel("Pack", { exact: true }).selectOption("e2e-actions");
  await expect(page.getByTestId("definition")).toBeVisible();
  // 적재 이력이 다 뜬 뒤에 본다: 뜨기 전에 보면 그 안의 단추를 놓친다. 이 Pack 은 한 번 적재되어 바뀐 것이 없다.
  await expect(page.getByRole("region", { name: "적재 이력" }).locator("tr[data-load-seq]")).toHaveCount(1);
  // 이 화면의 단추는 없다 (위 띠의 로그아웃은 화면의 것이 아니다).
  await expect(page.getByRole("main").getByRole("button")).toHaveCount(0);
  await expect(page.getByRole("main").getByRole("textbox")).toHaveCount(0);
});

test("담당자에게도 메뉴가 보이고 정의를 받지 못하면 까닭을 알린다", async ({ page }) => {
  await page.goto("/");
  await page.getByRole("navigation", { name: "화면" }).getByRole("link", { name: "Pack 정의" }).click();
  await expect(page.getByRole("heading", { name: "Pack 정의" })).toBeVisible();

  await page.route("**/api/v1/pack-definition?*", (route) => route.abort());
  await page.getByLabel("Pack", { exact: true }).selectOption("e2e-actions");
  await expect(page.getByRole("alert")).toBeVisible();
  await expect(page.getByTestId("definition")).toHaveCount(0);
});

// ── 코드 검토(/code-review 124)가 짚은 것 ─────────────────────────────────────

test("판의 적용일과 견주는 조건은 무엇과 견주는지 적고, 언제 적재한 정의인지 보인다", async ({ page, request }) => {
  const packId = "e2e-actions";
  const answer = (await (await request.get("/api/v1/pack-definition", { params: { packId } })).json()) as Definition & {
    loadedAt: string;
  };
  // 시험용 Pack 에는 판의 적용일과 견주는 조건이 없다. 서버의 답에 그런 조건 하나를 끼워 넣는다.
  await page.route("**/api/v1/pack-definition?*", async (route) => {
    const response = await route.fetch();
    const body = (await response.json()) as { rules: { conditions: unknown[] }[] };
    body.rules[0]!.conditions = [
      {
        subject: "CHANGE_TARGET",
        linkedBy: null,
        typeIs: null,
        attributeName: "지어낸날짜",
        operator: "LESS_THAN_OR_EQUAL",
        compareTo: "EFFECTIVE_DATE",
        compareSubject: null,
        compareAttributeName: null,
        values: [],
      },
    ];
    await route.fulfill({ response, json: body });
  });
  await open(page, packId);

  const rule = page.getByRole("table", { name: "규칙" }).locator("tbody tr").first();
  await expect(rule).toContainText("지어낸날짜 LESS_THAN_OR_EQUAL 판의 적용일");

  // 적재한 때: 서버가 준 시각 그대로를 담고, 설치 설정의 시간대로 바꿔 보인다.
  const loaded = page.getByTestId("definition-loaded-at");
  await expect(loaded).toHaveAttribute("datetime", answer.loadedAt);
  await expect(loaded).toHaveText(/^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}$/);
});

test("표시 이름의 속성을 적지 않은 유형에 상위 유형의 것을 받는다고 단정하지 않는다", async ({ page, request }) => {
  const packId = "e2e-actions";
  const answer = (await (await request.get("/api/v1/pack-definition", { params: { packId } })).json()) as {
    entityTypes: { name: string; parents: string[]; displayNameAttribute: string | null }[];
  };
  const child = answer.entityTypes.find((type) => type.parents.length > 0 && type.displayNameAttribute === null)!;
  expect(child, "상위 유형이 있고 표시 이름의 속성을 적지 않은 유형이 시험 자료에 있어야 한다").toBeTruthy();
  await open(page, packId);

  const row = page.getByRole("table", { name: "개체 유형" }).locator(`tbody tr[data-name="${child.name}"]`);
  // 상위 유형에도 없을 수 있다: 화면은 그것을 알지 못한다.
  await expect(row).toContainText("이 유형에는 적지 않았습니다");
  await expect(row).not.toContainText("받습니다");
});

// ── B-20: 기한을 대상의 날짜 속성에서 세는 규칙 (D2 AD-437) ─────────────────────────

test("기한을 날짜 속성에서 세는 규칙은 어디에서 며칠 앞이나 뒤인지 적고, 아닌 규칙은 지금처럼 일수만 적는다", async ({ page }) => {
  const packId = "e2e-actions";
  // 시험용 Pack 에는 날짜 속성에서 세는 규칙이 없다. 서버의 답의 규칙 셋을 그런 규칙으로 바꾼다 (속성의 이름은 지어낸 것이다).
  let plainDays = 0;
  await page.route("**/api/v1/pack-definition?*", async (route) => {
    const response = await route.fetch();
    const body = (await response.json()) as {
      rules: { dueInDays: number; dueFromSubject: string | null; dueFromProperty: string | null }[];
    };
    expect(body.rules.length).toBeGreaterThanOrEqual(3);
    // 서버는 세는 곳이 없는 규칙에 두 항목을 null 로 준다.
    expect(body.rules.every((rule) => rule.dueFromSubject === null && rule.dueFromProperty === null)).toBe(true);
    Object.assign(body.rules[0]!, { dueInDays: -45, dueFromSubject: "CHANGE_TARGET", dueFromProperty: "지어낸시행일" });
    Object.assign(body.rules[1]!, { dueInDays: 0, dueFromSubject: "IMPACT_TARGET", dueFromProperty: "지어낸점검일" });
    if (body.rules.length > 3) {
      Object.assign(body.rules[3]!, { dueInDays: 30, dueFromSubject: "IMPACT_TARGET", dueFromProperty: "지어낸점검일" });
    }
    plainDays = body.rules[2]!.dueInDays;
    await route.fulfill({ response, json: body });
  });
  await open(page, packId);

  const rows = page.getByRole("table", { name: "규칙" }).locator("tbody tr");
  await expect(rows.nth(0).getByTestId("rule-due")).toHaveText("변동 대상의 지어낸시행일 45일 전");
  await expect(rows.nth(1).getByTestId("rule-due")).toHaveText("영향 대상의 지어낸점검일 그날");
  // 세는 곳이 없는 규칙은 판의 적용일에서 센다: 지금까지의 표시 그대로다.
  await expect(rows.nth(2).getByTestId("rule-due")).toHaveText(`${plainDays}일`);
  if ((await rows.count()) > 3) {
    await expect(rows.nth(3).getByTestId("rule-due")).toHaveText("영향 대상의 지어낸점검일 30일 뒤");
  }
});

// ── B-22: 규칙을 켜고 끈다 (D2 AD-443) ────────────────────────────────────────

test("꺼 둔 규칙은 꺼짐으로, 그 밖의 규칙은 켜짐으로 보인다", async ({ page }) => {
  const packId = "e2e-actions";
  // 시험용 Pack 에는 꺼 둔 규칙이 없다. 서버의 답의 첫 규칙을 꺼 둔 것으로 바꾼다.
  await page.route("**/api/v1/pack-definition?*", async (route) => {
    const response = await route.fetch();
    const body = (await response.json()) as { rules: { enabled: boolean }[] };
    // 서버는 규칙마다 켜져 있는지를 준다.
    expect(body.rules.every((rule) => rule.enabled === true)).toBe(true);
    body.rules[0]!.enabled = false;
    await route.fulfill({ response, json: body });
  });
  await open(page, packId);

  const rows = page.getByRole("table", { name: "규칙" }).locator("tbody tr");
  await expect(rows.nth(0).getByTestId("rule-enabled")).toHaveText("꺼짐");
  await expect(rows.nth(1).getByTestId("rule-enabled")).toHaveText("켜짐");
});

// ── B-25: 담당자 배정 (D2 AD-450) ─────────────────────────────────────────────

test("배정 표가 없는 Pack 은 그렇게 알리고, 있으면 규칙의 역할과 표가 서버가 준 차례대로 보인다", async ({ page }) => {
  const packId = "e2e-actions";
  await page.goto("/pack-definition");
  await page.getByLabel("Pack", { exact: true }).selectOption(packId);
  await expect(page.getByTestId("definition")).toBeVisible();
  // 시험용 Pack 에는 배정 표가 없다.
  await expect(page.getByTestId("assignments-empty")).toContainText("모두 미배정");
  await expect(page.getByTestId("rule-assignee-role")).toHaveCount(0);

  // 서버의 답에 역할과 표를 끼워 넣는다 (이름은 지어낸 것이다). 서버가 읽고 저장하는 것은 서버의 시험이 본다.
  await page.route("**/api/v1/pack-definition?*", async (route) => {
    const response = await route.fetch();
    const body = (await response.json()) as {
      rules: { assigneeRole: string | null; assigneeScopeProperty: string | null }[];
      assignments: { role: string; scopeValue: string | null; assignee: string }[];
    };
    body.rules[0]!.assigneeRole = "지어낸 역할";
    body.rules[0]!.assigneeScopeProperty = "지어낸속성";
    body.rules[1]!.assigneeRole = "다른 역할";
    body.assignments = [
      { role: "다른 역할", scopeValue: null, assignee: "user-b" },
      { role: "지어낸 역할", scopeValue: null, assignee: "user-rest" },
      { role: "지어낸 역할", scopeValue: "가", assignee: "user-a" },
    ];
    await route.fulfill({ response, json: body });
  });
  await page.goto("/pack-definition");
  await page.getByLabel("Pack", { exact: true }).selectOption(packId);
  await expect(page.getByTestId("definition")).toBeVisible();

  const roles = page.getByTestId("rule-assignee-role");
  await expect(roles).toHaveCount(2);
  await expect(roles.nth(0)).toHaveText("담당 역할: 지어낸 역할 (지어낸속성 의 값으로 가름)");
  await expect(roles.nth(1)).toHaveText("담당 역할: 다른 역할");
  const rows = page.getByRole("table", { name: "담당자 배정 표" }).locator("tbody tr");
  await expect(rows).toHaveCount(3);
  await expect(rows.nth(0)).toHaveText("다른 역할(그 밖)user-b");
  await expect(rows.nth(1)).toHaveText("지어낸 역할(그 밖)user-rest");
  await expect(rows.nth(2)).toHaveText("지어낸 역할가user-a");
  await expect(page.getByTestId("assignments-empty")).toHaveCount(0);
  await page.unrouteAll({ behavior: "ignoreErrors" });
});

// B-30 수용 기준: Pack 이 자기 버전과 형식의 버전을 적는다. 적재할 때마다 무엇이 바뀌었는지 남는다 (D2 AD-458).
// 자료: e2e-history 는 처음 적재한 뒤 이름표와 규칙 하나의 기한을 고쳐 버전을 올려 다시 적재해 둔 Pack 이다.
test("Pack 의 버전이 보이고, 적재 이력에 누가 어느 버전으로 무엇을 무엇에서 무엇으로 바꿨는지가 서버가 준 대로 보인다", async ({ page, request }) => {
  const packId = "e2e-history";
  const definition = (await (await request.get("/api/v1/pack-definition", { params: { packId } })).json()) as {
    packVersion: string;
    formatVersion: number;
  };
  const history = (await (await request.get("/api/v1/pack-loads", { params: { packId } })).json()) as {
    total: number;
    loads: { seq: number; outcome: string; packVersion: string; previousVersion: string | null; loadedBy: string | null; changeCount: number }[];
  };
  expect(history.total).toBe(2);
  const changed = history.loads[0];
  const initial = history.loads[1];
  if (!changed || !initial) {
    throw new Error("적재 이력이 둘이어야 합니다. 시험용 서버의 자료(E2eSeedData)를 확인하세요.");
  }
  const changes = (await (await request.get("/api/v1/pack-load-changes", { params: { packId, seq: String(changed.seq) } })).json()) as {
    total: number;
    changes: { position: number; kind: string; name: string; change: string; field: string | null; before: string | null; after: string | null }[];
  };
  expect(changes.total).toBe(changed.changeCount);
  expect(changes.total).toBeGreaterThan(0);

  await open(page, packId);
  await expect(page.getByTestId("pack-version")).toHaveText(definition.packVersion);
  await expect(page.getByTestId("pack-format-version")).toHaveText(String(definition.formatVersion));

  const section = page.getByRole("region", { name: "적재 이력" });
  const rows = section.locator("tr[data-load-seq]");
  // 줄이 다 그려진 뒤에 읽는다: 아래의 읽기는 기다리지 않는다 (그려지기 전에 읽으면 빈 목록이다).
  await expect(rows).toHaveCount(history.loads.length);
  // 새것부터, 서버가 준 순서 그대로다.
  expect(await rows.evaluateAll((found) => found.map((row) => row.getAttribute("data-load-seq")))).toEqual(
    history.loads.map((load) => String(load.seq)),
  );
  const latest = section.locator(`tr[data-load-seq="${changed.seq}"]`);
  await expect(latest.getByTestId("load-outcome")).toHaveText("고쳐 적재");
  await expect(latest.getByTestId("load-version")).toContainText(`${changed.previousVersion} → ${changed.packVersion}`);
  await expect(latest.getByTestId("load-by")).toHaveText(changed.loadedBy ?? "");
  const first = section.locator(`tr[data-load-seq="${initial.seq}"]`);
  await expect(first.getByTestId("load-outcome")).toHaveText("처음 적재");
  await expect(first.getByTestId("load-no-changes")).toHaveText("정의 전체를 처음 넣었습니다");
  await expect(first.getByRole("button")).toHaveCount(0);

  // 펼치면 바뀐 것이 앞의 값과 뒤의 값과 함께, 서버가 준 순서로 나온다.
  await latest.getByRole("button", { name: `바뀐 것 ${changed.changeCount}줄 보기` }).click();
  const shown = section.locator(`[data-changes-of="${changed.seq}"] tr[data-change-position]`);
  await expect(shown).toHaveCount(changes.total);
  for (const [index, change] of changes.changes.entries()) {
    const line = shown.nth(index);
    await expect(line).toHaveAttribute("data-change-position", String(change.position));
    await expect(line.getByTestId("change-before")).toHaveText(change.before ?? "(없음)");
    await expect(line.getByTestId("change-after")).toHaveText(change.after ?? "(없음)");
    if (change.field) {
      await expect(line.getByTestId("change-field")).toContainText(change.field);
    }
  }
  // 규칙의 기한이 14 에서 21 로 바뀐 줄이 사람이 읽는 말과 함께 보인다.
  const due = shown.filter({ hasText: "dueInDays" });
  await expect(due.getByTestId("change-field")).toContainText("기한의 일수");
  await expect(due.getByTestId("change-kind")).toHaveText("바꿈");
  await expect(due.getByTestId("change-before")).toHaveText("14");
  await expect(due.getByTestId("change-after")).toHaveText("21");
});
