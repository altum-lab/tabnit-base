import { E2E_OTHER_USER, apiAs, expect, login, test } from "./fixtures";

// B-38 수용 기준: 규칙 워크벤치에서 작업 사본을 만들어 규칙을 고치고, 사전 점검을 보고, 검토를 청한다. 쓴 사람은 스스로
// 승인하지 못한다 (D7 10절 "규칙 워크벤치", D2 AD-566). 다른 사람이 승인해 배포하는 길은 서버의 시험
// (RuleDraftsApiTests, RuleDraftsTest)이 본다: 화면 시험의 계정 가운데 Pack 관리 권한이 있는 사람은 하나다.
//
// 서버의 시험용 실행이 적재해 둔 Pack (e2e-compare)에 한다. 작업 사본은 엔진이 보지 않으므로 다른 시험에 닿지 않는다.
// 끝에 작업 사본을 버린다. 띄워 둔 서버에 앞의 실행이 남긴 작업 사본이 있으면 먼저 버린다.

const PACK_ID = "e2e-compare";

test("작업 사본을 만들어 규칙을 끄고 더하고, 사전 점검을 보고, 검토를 청하면 쓴 사람은 승인하지 못한다", async ({ page, context, baseURL }) => {
  const admin = await apiAs(baseURL, E2E_OTHER_USER);
  await admin.post("/api/v1/rule-draft-discards", { data: { packId: PACK_ID } });
  const definition = await (await admin.get("/api/v1/pack-definition", { params: { packId: PACK_ID } })).json();
  const first = definition.rules[0] as { ruleNo: string; enabled: boolean };

  await login(context, E2E_OTHER_USER);
  await page.goto("/rule-workbench");
  const screen = page.getByRole("region", { name: "규칙 워크벤치" });
  await screen.getByRole("combobox", { name: "Pack", exact: true }).selectOption(PACK_ID);
  await expect(screen.getByTestId("workbench-version")).toHaveText(definition.packVersion);
  await expect(screen.getByTestId("workbench-none")).toBeVisible();

  await screen.getByRole("button", { name: "작업 사본 만들기" }).click();
  await expect(screen.getByTestId("workbench-status")).toHaveText("초안");
  const rules = screen.getByRole("table", { name: "작업 사본의 규칙" });
  await expect(rules.locator("tbody tr")).toHaveCount(definition.rules.length);
  await expect(screen.getByTestId("workbench-no-changes")).toBeVisible();

  // 끄기: 서버가 준 상태가 "고침"이 되고 기록에 남는다.
  const row = rules.locator(`tr[data-rule-no="${first.ruleNo}"]`);
  await row.getByRole("button", { name: first.enabled ? "끄기" : "켜기" }).click();
  await expect(row).toHaveAttribute("data-state", "CHANGED");
  await expect(row.getByTestId("rule-enabled")).toHaveText(first.enabled ? "꺼짐" : "켜짐");
  await expect(screen.getByRole("list", { name: "바꾼 것의 기록" }).locator("li")).toHaveCount(1);

  // 더하기: 틀린 규칙 (자릿수가 다른 번호)은 서버가 준 문제를 보이고 넣지 않는다.
  await screen.getByRole("button", { name: "규칙 더하기" }).click();
  const form = screen.getByRole("form", { name: "규칙 고치기" });
  await form.getByRole("textbox", { name: "규칙 번호", exact: true }).fill("9");
  await form.getByRole("textbox", { name: "이름", exact: true }).fill("지어낸 새 규칙");
  await form.getByRole("textbox", { name: "해야 할 일", exact: true }).fill("지어낸 할 일을 한다");
  await form.getByRole("button", { name: "작업 사본에 저장" }).click();
  await expect(screen.getByTestId("workbench-problems").locator("li").first()).toBeVisible();
  await expect(rules.locator("tbody tr")).toHaveCount(definition.rules.length);
  // 번호를 고치면 들어간다.
  await form.getByRole("textbox", { name: "규칙 번호", exact: true }).fill("9".repeat(first.ruleNo.length));
  await form.getByRole("button", { name: "작업 사본에 저장" }).click();
  await expect(rules.locator(`tr[data-rule-no="${"9".repeat(first.ruleNo.length)}"]`)).toHaveAttribute("data-state", "ADDED");

  // B-39: 규칙을 한국어 DSL 로 고친다. 서버가 옮긴 글에서 우선순위의 줄을 고쳐 반영하면 폼과 저장된 규칙이 바뀐다.
  // 틀린 글은 서버가 준 줄과 까닭을 보인다.
  await row.getByRole("button", { name: "고치기" }).click();
  await form.getByRole("button", { name: "한국어 DSL 로 쓰기" }).click();
  const text = form.getByRole("textbox", { name: /규칙의 글/ });
  await expect(text).toHaveValue(new RegExp(`^규칙 ${first.ruleNo} `));
  const written = await text.inputValue();
  await text.fill(written.replace(/^우선순위 .*$/m, "우선순위 높음"));
  await form.getByRole("button", { name: "글을 읽어 폼에 반영" }).click();
  await expect(form.getByTestId("dsl-problem").locator("li[data-line]").first()).toContainText("우선순위");
  await text.fill(written.replace(/^우선순위 .*$/m, "우선순위 7"));
  await form.getByRole("button", { name: "글을 읽어 폼에 반영" }).click();
  await expect(form.getByRole("spinbutton", { name: "우선순위" })).toHaveValue("7");
  await form.getByRole("button", { name: "작업 사본에 저장" }).click();
  await expect(row.locator("td").nth(3)).toHaveText("7");

  // DRL 로 받기: 서버가 준 이름의 파일이다.
  const [received] = await Promise.all([page.waitForEvent("download"), screen.getByRole("button", { name: "작업 사본을 DRL 로 받기" }).click()]);
  expect(received.suggestedFilename()).toBe(`${PACK_ID}-draft.drl`);

  // B-40: 결정표를 격자로 더한다. 행은 규칙 하나다: 저장하면 서버가 행을 규칙으로 풀어 작업 사본에 넣는다.
  // 조건이 같은 두 행은 서버가 거부하고, 고치면 들어간다. 지우면 행의 규칙도 함께 없어진다.
  const tables = screen.getByTestId("decision-tables");
  await expect(tables.getByTestId("decision-tables-empty")).toBeVisible();
  await tables.getByRole("button", { name: "결정표 더하기" }).click();
  const grid = tables.getByRole("form", { name: "결정표 고치기" });
  const rowNo = (n: number) => `${n}`.repeat(first.ruleNo.length);
  await grid.getByRole("textbox", { name: "표의 번호" }).fill("T01");
  await grid.getByRole("textbox", { name: "표의 이름" }).fill("지어낸 표");
  await grid.getByRole("button", { name: "행 더하기" }).click();
  for (const [index, no] of [rowNo(7), rowNo(8)].entries()) {
    await grid.getByRole("textbox", { name: `행 ${index + 1} 의 규칙 번호` }).fill(no);
    await grid.getByRole("textbox", { name: `행 ${index + 1} 의 이름` }).fill(`지어낸 행 ${index + 1}`);
    await grid.getByRole("textbox", { name: `행 ${index + 1} 의 열 1 의 값` }).fill("같은 값");
    await grid.getByRole("textbox", { name: `행 ${index + 1} 의 해야 할 일` }).fill("지어낸 할 일");
  }
  await grid.getByRole("button", { name: "결정표를 작업 사본에 저장" }).click();
  await expect(screen.getByTestId("workbench-problems")).toContainText("조건이 같은 행");
  await grid.getByRole("textbox", { name: "행 2 의 열 1 의 값" }).fill("다른 값");
  await grid.getByRole("button", { name: "결정표를 작업 사본에 저장" }).click();
  const shown = tables.getByRole("table", { name: "결정표 T01" });
  await expect(shown.locator("tbody tr")).toHaveCount(2);
  await expect(shown.locator(`tr[data-rule-no="${rowNo(8)}"]`)).toContainText("다른 값");
  await expect(rules.locator(`tr[data-rule-no="${rowNo(7)}"]`)).toHaveAttribute("data-state", "ADDED");
  await tables.getByRole("button", { name: "결정표 T01 지우기" }).click();
  await expect(tables.getByTestId("decision-tables-empty")).toBeVisible();
  await expect(rules.locator(`tr[data-rule-no="${rowNo(7)}"]`)).toHaveCount(0);

  // 사전 점검: 점검 셋이 서버가 준 차례로 보인다.
  await screen.getByRole("button", { name: "사전 점검" }).click();
  const checks = screen.getByTestId("workbench-checks");
  await expect(checks.locator("li[data-check]")).toHaveCount(3);
  await expect(checks.locator('li[data-check="LOADABLE"]')).toHaveAttribute("data-ok", "true");

  // 검토를 청하면 고치는 단추가 없어지고, 쓴 사람에게는 승인의 단추가 없다. 반려 (거두기)는 할 수 있다.
  await screen.getByRole("button", { name: "검토 요청" }).click();
  await expect(screen.getByTestId("workbench-status")).toHaveText("검토를 기다림");
  await expect(rules.getByRole("button", { name: "고치기" })).toHaveCount(0);
  await expect(screen.getByRole("button", { name: "승인" })).toHaveCount(0);
  await expect(screen.getByTestId("workbench-own")).toBeVisible();
  await screen.getByRole("button", { name: "반려" }).click();
  await expect(screen.getByTestId("workbench-status")).toHaveText("반려됨");

  // 버린다: 적재된 것은 그대로다.
  page.once("dialog", (dialog) => dialog.accept());
  await screen.getByRole("button", { name: "작업 사본 버리기" }).click();
  await expect(screen.getByTestId("workbench-none")).toBeVisible();
  await expect(screen.getByTestId("workbench-version")).toHaveText(definition.packVersion);
  await admin.dispose();
});

// B-47 수용 기준 (D2 AD-582): 작업 사본에서 속성을 더하고, 이름표를 고치고, 가릴 속성의 표시를 켠다. 상태와 기록은 서버가
// 준 것이다. 승인과 배포는 서버의 시험이 본다. 같은 Pack 을 쓰므로 끝에 작업 사본을 버린다.
test("작업 사본의 정의에서 속성을 더하고 이름표를 고치고 가릴 속성으로 켜면 서버가 준 상태와 기록이 보인다", async ({ page, context, baseURL }) => {
  const admin = await apiAs(baseURL, E2E_OTHER_USER);
  await admin.post("/api/v1/rule-draft-discards", { data: { packId: PACK_ID } });
  const definition = (await (await admin.get("/api/v1/pack-definition", { params: { packId: PACK_ID } })).json()) as {
    attributes: { name: string; label: string; entityType: string }[];
    entityTypes: { name: string; label: string; displayNameAttribute: string | null }[];
  };
  // 표시 이름으로 쓰지 않는 속성 하나와 표시 이름으로 쓰는 속성 하나를 서버의 답에서 고른다.
  const displays = new Set(definition.entityTypes.map((type) => type.displayNameAttribute));
  const plain = definition.attributes.find((attribute) => !displays.has(attribute.name))!;
  const display = definition.attributes.find((attribute) => displays.has(attribute.name))!;
  const type = definition.entityTypes[0]!;

  await login(context, E2E_OTHER_USER);
  await page.goto("/rule-workbench");
  const screen = page.getByRole("region", { name: "규칙 워크벤치" });
  await screen.getByRole("combobox", { name: "Pack", exact: true }).selectOption(PACK_ID);
  await screen.getByRole("button", { name: "작업 사본 만들기" }).click();
  const ontology = screen.getByRole("region", { name: "작업 사본의 정의" });
  await expect(ontology).toHaveAttribute("data-changed", "false");
  const attributes = ontology.getByRole("table", { name: "작업 사본의 속성" });
  await expect(attributes.locator("tbody tr")).toHaveCount(definition.attributes.length);

  // 속성을 더한다.
  const add = ontology.getByRole("form", { name: "속성 더하기" });
  await add.getByLabel("새 속성의 이름").fill("화면에서더한속성");
  await add.getByLabel("이름표").fill("화면에서 더한 속성");
  await add.getByLabel("개체 유형").selectOption(type.name);
  await add.getByLabel("값의 형식").selectOption("DATE");
  await add.getByRole("button", { name: "속성 더하기" }).click();
  await expect(ontology).toHaveAttribute("data-changed", "true");
  await expect(attributes.locator('tr[data-name="화면에서더한속성"]')).toHaveAttribute("data-state", "ADDED");
  await expect(attributes.locator("tbody tr")).toHaveCount(definition.attributes.length + 1);

  // 있는 속성의 이름표를 고치고 가릴 속성으로 켠다.
  const row = attributes.locator(`tr[data-name="${plain.name}"]`);
  await row.getByLabel(`${plain.name} 의 이름표`).fill(`${plain.label} (고침)`);
  await row.getByLabel(`${plain.name} 을(를) 가릴 속성으로`).check();
  await row.getByRole("button", { name: "넣기" }).click();
  const changed = attributes.locator(`tr[data-name="${plain.name}"]`);
  await expect(changed).toHaveAttribute("data-state", "CHANGED");
  await expect(changed.getByLabel(`${plain.name} 을(를) 가릴 속성으로`)).toBeChecked();

  // 표시 이름으로 쓰는 속성은 가릴 수 없다: 서버가 준 까닭이 보이고 작업 사본은 그대로다.
  const refused = attributes.locator(`tr[data-name="${display.name}"]`);
  await refused.getByLabel(`${display.name} 을(를) 가릴 속성으로`).check();
  await refused.getByRole("button", { name: "넣기" }).click();
  await expect(screen.getByRole("alert")).toContainText("표시 이름");
  await expect(attributes.locator(`tr[data-name="${display.name}"]`)).toHaveAttribute("data-state", "SAME");

  // 개체 유형의 이름표를 고친다.
  await ontology.getByText("개체 유형의 이름표").click();
  const types = ontology.getByRole("table", { name: "개체 유형의 이름표" });
  await types.getByLabel(`${type.name} 의 이름표`).fill(`${type.label} (고침)`);
  await types.locator(`tr[data-name="${type.name}"]`).getByRole("button", { name: "넣기" }).click();
  await expect(types.locator(`tr[data-name="${type.name}"]`)).toHaveAttribute("data-state", "CHANGED");

  // 바꾼 것의 기록: 속성 둘과 이름표 하나.
  const changes = screen.getByRole("list", { name: "바꾼 것의 기록" }).locator("li");
  await expect(changes).toHaveCount(3);
  await expect(changes.nth(0)).toContainText("속성을 넣음");
  await expect(changes.nth(2)).toContainText("이름표를 고침");

  // 적재된 정의는 그대로다. 작업 사본을 버린다.
  const after = (await (await admin.get("/api/v1/pack-definition", { params: { packId: PACK_ID } })).json()) as typeof definition;
  expect(after.attributes.map((attribute) => attribute.name)).not.toContain("화면에서더한속성");
  page.once("dialog", (dialog) => dialog.accept());
  await screen.getByRole("button", { name: "작업 사본 버리기" }).click();
  await expect(screen.getByTestId("workbench-none")).toBeVisible();
  await admin.dispose();
});

test("Pack 관리 권한이 없는 사람에게는 규칙 워크벤치의 메뉴가 보이지 않고 주소로 열어도 쓰지 못한다", async ({ page }) => {
  await page.goto("/pack-definition");
  await expect(page.getByRole("link", { name: "규칙 워크벤치" })).toHaveCount(0);
  await page.goto("/rule-workbench");
  await expect(page.getByRole("button", { name: "작업 사본 만들기" })).toHaveCount(0);
});

// 카드 B-48 (D2 AD-584): 작업 사본을 만든 뒤에 Pack 이 다시 적재됐으면 서버는 조회에 409 RULE_DRAFT_PACK_CHANGED 를 준다.
// 화면은 그 까닭과 "작업 사본 버리기" 단추를 보이고, 버리면 다시 읽는다. 낡은 작업 사본을 실제로 만드는 길 (폴더로 다시
// 적재)은 서버의 시험 (RuleDraftsApiTests)이 본다: 여기서는 서버의 답만 꾸민다.
test("낡은 작업 사본은 서버가 준 까닭과 버리기 단추를 보이고, 버리면 다시 읽는다", async ({ page, context, baseURL }) => {
  const admin = await apiAs(baseURL, E2E_OTHER_USER);
  await admin.post("/api/v1/rule-draft-discards", { data: { packId: PACK_ID } });
  // 버릴 작업 사본은 실제로 있다 (버리기는 서버가 한다). 조회의 답만 낡은 것으로 꾸민다.
  expect((await admin.post("/api/v1/rule-drafts", { data: { packId: PACK_ID } })).ok()).toBeTruthy();
  const detail = "작업 사본을 만든 뒤에 Pack 이 다시 적재됐습니다. 이 작업 사본은 배포하지 않습니다: 버리고 지금의 규칙에서 새로 만드세요.";
  let stale = true;
  let discarded = 0;
  await page.route("**/api/v1/rule-draft?*", (route) =>
    stale
      ? route.fulfill({
          status: 409,
          contentType: "application/problem+json",
          body: JSON.stringify({ status: 409, title: "거부", code: "RULE_DRAFT_PACK_CHANGED", detail }),
        })
      : route.continue(),
  );
  await page.route("**/api/v1/rule-draft-discards", (route) => {
    discarded += 1;
    stale = false;
    return route.continue();
  });

  await login(context, E2E_OTHER_USER);
  await page.goto("/rule-workbench");
  const screen = page.getByRole("region", { name: "규칙 워크벤치" });
  await screen.getByRole("combobox", { name: "Pack", exact: true }).selectOption(PACK_ID);
  const notice = screen.getByTestId("workbench-stale");
  await expect(notice).toContainText("다시 적재됐습니다");
  page.once("dialog", (dialog) => dialog.accept());
  await notice.getByRole("button", { name: "작업 사본 버리기" }).click();
  await expect(notice).toHaveCount(0);
  await expect(screen.getByTestId("workbench-none")).toBeVisible();
  expect(discarded).toBe(1);
});

// 카드 B-50 (D2 AD-587): 더하기는 있는 이름을 거부하고, 이 작업 사본에서 더한 속성은 지울 수 있다. 가림이 풀리는 속성은
// 서버가 준 표시 (sensitiveChange)대로 눈에 띄게 보인다. 가림이 풀리는 작업 사본을 실제로 만들어 승인하는 길은 서버의 시험
// (RuleDraftsApiTests)이 본다: 이 Pack 에는 가릴 속성이 없어, 그 표시는 서버의 답에 얹어 화면만 본다.
test("속성 더하기는 있는 이름을 거부하고, 더한 속성은 지우며, 가림이 풀리는 속성은 눈에 띄게 보인다", async ({ page, context, baseURL }) => {
  const admin = await apiAs(baseURL, E2E_OTHER_USER);
  await admin.post("/api/v1/rule-draft-discards", { data: { packId: PACK_ID } });
  const definition = (await (await admin.get("/api/v1/pack-definition", { params: { packId: PACK_ID } })).json()) as {
    attributes: { name: string; label: string; entityType: string }[];
    entityTypes: { name: string }[];
  };
  const existing = definition.attributes[0]!;

  await login(context, E2E_OTHER_USER);
  await page.goto("/rule-workbench");
  const screen = page.getByRole("region", { name: "규칙 워크벤치" });
  await screen.getByRole("combobox", { name: "Pack", exact: true }).selectOption(PACK_ID);
  await screen.getByRole("button", { name: "작업 사본 만들기" }).click();
  const ontology = screen.getByRole("region", { name: "작업 사본의 정의" });
  const attributes = ontology.getByRole("table", { name: "작업 사본의 속성" });
  const add = ontology.getByRole("form", { name: "속성 더하기" });

  // 있는 속성의 이름으로 더하려 하면 서버가 거부한다: 그 속성은 그대로다.
  await add.getByLabel("새 속성의 이름").fill(existing.name);
  await add.getByLabel("이름표").fill("덮어쓰려는 이름표");
  await add.getByLabel("개체 유형").selectOption(existing.entityType);
  await add.getByRole("button", { name: "속성 더하기" }).click();
  await expect(screen.getByRole("alert")).toContainText("이미 있습니다");
  await expect(attributes.locator(`tr[data-name="${existing.name}"]`)).toHaveAttribute("data-state", "SAME");
  await expect(ontology).toHaveAttribute("data-changed", "false");

  // 더한 속성은 지울 수 있다. 지우면 고치지 않은 정의다. 적재된 속성에는 지우기 단추가 없다.
  await add.getByLabel("새 속성의 이름").fill("지울속성");
  await add.getByLabel("이름표").fill("지울 속성");
  await add.getByRole("button", { name: "속성 더하기" }).click();
  const added = attributes.locator('tr[data-name="지울속성"]');
  await expect(added).toHaveAttribute("data-state", "ADDED");
  await expect(attributes.locator(`tr[data-name="${existing.name}"]`).getByRole("button", { name: /지우기/ })).toHaveCount(0);
  page.once("dialog", (dialog) => dialog.accept());
  await added.getByRole("button", { name: "지울속성 지우기" }).click();
  await expect(added).toHaveCount(0);
  await expect(ontology).toHaveAttribute("data-changed", "false");
  await expect(screen.getByRole("list", { name: "바꾼 것의 기록" }).locator("li").last()).toContainText("속성 지울속성");

  // 서버가 가림이 풀린다고 준 속성: 줄의 표시와 맨 위의 알림.
  await page.route("**/api/v1/rule-draft?*", async (route) => {
    const response = await route.fetch();
    const body = await response.json();
    body.draft.ontology.attributes[0].sensitiveChange = "OFF";
    await route.fulfill({ response, json: body });
  });
  await page.reload();
  await screen.getByRole("combobox", { name: "Pack", exact: true }).selectOption(PACK_ID);
  await expect(ontology.getByTestId("ontology-unmasked")).toContainText("가림이 풀리는 속성");
  await expect(attributes.locator("tbody tr").first().getByTestId("unmasked")).toHaveText("가림 풀림");

  await page.unroute("**/api/v1/rule-draft?*");
  await admin.post("/api/v1/rule-draft-discards", { data: { packId: PACK_ID } });
});

// 카드 N-07: 작업 사본에서 개체 유형과 관계 유형을 더하고, 이 작업 사본에서 더한 것을 지운다. 받을 수 없는 것은 서버가
// 거부하고 화면은 그 까닭을 보인다. 꼴 (상위 유형, 출발과 도착, 영향의 방향)과 상태는 서버가 준 것 그대로다.
test("작업 사본의 정의에 개체 유형과 관계 유형을 더하고, 쓰는 것부터 지운다", async ({ page, context, baseURL }) => {
  const admin = await apiAs(baseURL, E2E_OTHER_USER);
  await admin.post("/api/v1/rule-draft-discards", { data: { packId: PACK_ID } });
  const definition = (await (await admin.get("/api/v1/pack-definition", { params: { packId: PACK_ID } })).json()) as {
    entityTypes: { name: string }[];
  };
  const loaded = definition.entityTypes[0]!;

  await login(context, E2E_OTHER_USER);
  await page.goto("/rule-workbench");
  const screen = page.getByRole("region", { name: "규칙 워크벤치" });
  await screen.getByRole("combobox", { name: "Pack", exact: true }).selectOption(PACK_ID);
  await screen.getByRole("button", { name: "작업 사본 만들기" }).click();
  const ontology = screen.getByRole("region", { name: "작업 사본의 정의" });
  await expect(ontology).toHaveAttribute("data-changed", "false");
  await ontology.getByText("개체 유형의 이름표").click();
  await ontology.getByText("관계 유형의 이름표").click();
  const types = ontology.getByRole("table", { name: "개체 유형의 이름표" });
  const relations = ontology.getByRole("table", { name: "관계 유형의 이름표" });

  // 있는 이름으로는 더하지 못한다.
  const addType = ontology.getByRole("form", { name: "개체 유형 더하기" });
  await addType.getByLabel("새 개체 유형의 이름").fill(loaded.name);
  await addType.getByLabel("이름표").fill("겹치는 이름");
  await addType.getByRole("button", { name: "개체 유형 더하기" }).click();
  await expect(screen.getByRole("alert")).toContainText("이미");
  await expect(ontology).toHaveAttribute("data-changed", "false");

  // 개체 유형을 더한다: 적재된 유형을 상위 유형으로.
  await addType.getByLabel("새 개체 유형의 이름").fill("화면에서더한유형");
  await addType.getByLabel("이름표").fill("화면에서 더한 유형");
  await addType.getByLabel("상위 유형").selectOption(loaded.name);
  await addType.getByRole("button", { name: "개체 유형 더하기" }).click();
  const addedType = types.locator('tr[data-name="화면에서더한유형"]');
  await expect(addedType).toHaveAttribute("data-state", "ADDED");
  await expect(addedType).toContainText(`상위 유형: ${loaded.name}`);
  await expect(types.locator(`tr[data-name="${loaded.name}"]`).getByRole("button", { name: /지우기/ })).toHaveCount(0);

  // 관계 유형을 더한다: 더한 유형에서 적재된 유형으로.
  const addRelation = ontology.getByRole("form", { name: "관계 유형 더하기" });
  await addRelation.getByLabel("새 관계 유형의 이름").fill("화면에서더한관계");
  await addRelation.getByLabel("이름표").fill("화면에서 더한 관계");
  await addRelation.getByLabel("출발 유형").selectOption("화면에서더한유형");
  await addRelation.getByLabel("도착 유형").selectOption(loaded.name);
  await addRelation.getByLabel("영향의 방향").selectOption("BOTH");
  await addRelation.getByRole("button", { name: "관계 유형 더하기" }).click();
  const addedRelation = relations.locator('tr[data-name="화면에서더한관계"]');
  await expect(addedRelation).toHaveAttribute("data-state", "ADDED");
  await expect(addedRelation).toContainText(`화면에서더한유형 → ${loaded.name} (영향: 양쪽)`);
  await expect(screen.getByRole("list", { name: "바꾼 것의 기록" }).locator("li").last()).toContainText("화면에서더한관계");
  await expect(screen.getByRole("list", { name: "바꾼 것의 기록" }).locator("li").last()).toContainText("관계 유형을 더함");

  // 관계 유형이 쓰는 유형은 지우지 못한다: 서버가 무엇이 쓰는지 알린다.
  page.once("dialog", (dialog) => dialog.accept());
  await addedType.getByRole("button", { name: "화면에서더한유형 지우기" }).click();
  await expect(screen.getByRole("alert")).toContainText("화면에서더한관계");
  await expect(addedType).toHaveCount(1);

  // 쓰는 것부터 지우면 고치지 않은 정의로 돌아간다.
  page.once("dialog", (dialog) => dialog.accept());
  await addedRelation.getByRole("button", { name: "화면에서더한관계 지우기" }).click();
  await expect(addedRelation).toHaveCount(0);
  page.once("dialog", (dialog) => dialog.accept());
  await addedType.getByRole("button", { name: "화면에서더한유형 지우기" }).click();
  await expect(addedType).toHaveCount(0);
  await expect(ontology).toHaveAttribute("data-changed", "false");

  await admin.post("/api/v1/rule-draft-discards", { data: { packId: PACK_ID } });
});

// 카드 N-07 (둘째 조각, 기능 7-6): AI 의 초안. 모델 자리가 꺼진 설치 (기본)에는 칸이 없다. 켠 설치에서는 서버가 준 초안과
// 거른 줄을 그대로 보이고, 사람이 이름표를 고쳐 넣은 줄만 손으로 더하는 길로 작업 사본에 들어간다. 시험용 서버에는 모델이
// 없어, 켜진 것과 초안의 답은 서버의 답에 끼워 넣는다 (초안을 만드는 것은 서버의 시험 RuleDraftSuggestionsApiTests 가 본다).
test("AI 의 초안은 켠 설치에서만 보이고, 고쳐서 넣은 줄만 작업 사본에 들어간다", async ({ page, context, baseURL }) => {
  const admin = await apiAs(baseURL, E2E_OTHER_USER);
  await admin.post("/api/v1/rule-draft-discards", { data: { packId: PACK_ID } });
  const definition = (await (await admin.get("/api/v1/pack-definition", { params: { packId: PACK_ID } })).json()) as {
    entityTypes: { name: string }[];
  };
  const loaded = definition.entityTypes[0]!;

  await login(context, E2E_OTHER_USER);
  await page.goto("/rule-workbench");
  const screen = page.getByRole("region", { name: "규칙 워크벤치" });
  await screen.getByRole("combobox", { name: "Pack", exact: true }).selectOption(PACK_ID);
  await screen.getByRole("button", { name: "작업 사본 만들기" }).click();
  const ontology = screen.getByRole("region", { name: "작업 사본의 정의" });
  await expect(ontology).toHaveAttribute("data-changed", "false");
  // 기본 설정: 모델 자리가 꺼져 있어 칸이 없다.
  await expect(screen.getByTestId("ontology-suggestions")).toHaveCount(0);

  // 모델 자리를 켠 설치.
  await page.route("**/api/v1/session", async (route) => {
    if (route.request().method() !== "GET") {
      return route.fallback();
    }
    const response = await route.fetch();
    await route.fulfill({ response, json: { ...(await response.json()), documentModelEnabled: true } });
  });
  let asked: { packId: string; text: string } | null = null;
  await page.route("**/api/v1/rule-draft-ontology-suggestions", async (route) => {
    asked = route.request().postDataJSON();
    await route.fulfill({
      json: {
        entityTypes: [{ name: "제안된유형", label: "제안된 유형", parents: [loaded.name] }],
        relationTypes: [],
        attributes: [{ name: "제안된속성", label: "제안된 속성", entityType: "제안된유형", valueFormat: "DATE" }],
        skipped: [{ kind: "RELATION_TYPE", name: "틀린관계", reason: "출발이나 도착의 유형이 없습니다." }],
      },
    });
  });
  await page.reload();
  await screen.getByRole("combobox", { name: "Pack", exact: true }).selectOption(PACK_ID);
  const suggestions = screen.getByTestId("ontology-suggestions");
  await suggestions.getByText("AI 에게 초안 청하기").click();
  await suggestions.getByLabel("업무 자료의 글").fill("지어낸 업무의 글");
  await suggestions.getByRole("button", { name: "초안 청하기" }).click();

  const proposedTypes = suggestions.getByRole("table", { name: "제안된 개체 유형" });
  await expect(proposedTypes.locator('tr[data-name="제안된유형"]')).toContainText(loaded.name);
  await expect(suggestions.getByRole("list", { name: "거른 줄" })).toContainText("틀린관계");
  await expect(suggestions.getByRole("list", { name: "거른 줄" })).toContainText("출발이나 도착의 유형이 없습니다.");
  expect(asked).toEqual({ packId: PACK_ID, text: "지어낸 업무의 글" });
  // 초안은 아직 작업 사본에 없다.
  await expect(ontology).toHaveAttribute("data-changed", "false");

  // 이름표를 고쳐 넣는다: 손으로 더하는 길로 들어가 서버가 준 상태가 보인다.
  await suggestions.getByLabel("제안된 제안된유형 의 이름표").fill("사람이 고친 이름표");
  await suggestions.getByRole("button", { name: "제안된유형 넣기" }).click();
  await expect(proposedTypes.locator('tr[data-name="제안된유형"]').getByTestId("suggestion-added")).toHaveText("넣음");
  await expect(ontology).toHaveAttribute("data-changed", "true");
  await ontology.getByText("개체 유형의 이름표").click();
  const added = ontology.getByRole("table", { name: "개체 유형의 이름표" }).locator('tr[data-name="제안된유형"]');
  await expect(added).toHaveAttribute("data-state", "ADDED");
  await expect(added.getByLabel("제안된유형 의 이름표")).toHaveValue("사람이 고친 이름표");
  // 넣지 않은 속성은 작업 사본에 없다.
  await expect(ontology.getByRole("table", { name: "작업 사본의 속성" }).locator('tr[data-name="제안된속성"]')).toHaveCount(0);

  await page.unroute("**/api/v1/session");
  await page.unroute("**/api/v1/rule-draft-ontology-suggestions");
  await admin.post("/api/v1/rule-draft-discards", { data: { packId: PACK_ID } });
});
