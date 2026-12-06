import type { Page } from "@playwright/test";
import { expect, test } from "./fixtures";

// D-24 수용 기준: 적재된 Pack 의 유형, 속성, 관계 유형의 이름과 이름표와 뜻을 한 화면에서 모아 보고 글자로 찾는다.
// 고치는 단추가 없다 (D2 AD-479, AD-491).
//
// 화면은 서버(getPackDefinition)가 준 정의를 그 순서 그대로 보여 준다: 개체 유형, 속성, 관계 유형의 차례다.
// 뜻은 사람이 쓴 설명글이 아니다 (Pack 의 형식에 그런 항목이 없다): 정의에 적힌 것을 문장으로 옮긴 것이다 (AD-491).
// 자료는 서버의 시험용 실행이 적재해 둔 Pack 이다 (E2eSeedData): 시험용 Pack 의 사본과 두 예시 Pack.

type Definition = {
  entityTypes: { name: string; label: string; parents: string[]; displayNameAttribute: string | null }[];
  attributes: { name: string; label: string; entityType: string; valueFormat: string }[];
  relationTypes: { name: string; label: string; sourceType: string; targetType: string; impactDirection: string }[];
};

async function definitionOf(request: { get: (url: string, options: object) => Promise<{ json: () => Promise<unknown> }> }, packId: string) {
  return (await (await request.get("/api/v1/pack-definition", { params: { packId } })).json()) as Definition;
}

async function open(page: Page, packId: string) {
  await page.goto("/glossary");
  await page.getByLabel("Pack", { exact: true }).selectOption(packId);
  await expect(page.getByTestId("glossary")).toHaveAttribute("data-pack-id", packId);
}

function rows(page: Page) {
  return page.getByRole("table", { name: "용어" }).locator("tbody tr");
}

/** 표의 줄을 "종류 이름"으로 읽는다. */
async function keys(page: Page) {
  return rows(page).evaluateAll((all) => all.map((row) => `${row.getAttribute("data-kind")} ${row.getAttribute("data-name")}`));
}

for (const packId of ["e2e-actions", "manufacturing-safety", "retirement-pension"]) {
  test(`${packId}: 유형, 속성, 관계 유형이 서버가 준 순서 그대로 한 표에 모여 보인다`, async ({ page, request }) => {
    const answer = await definitionOf(request, packId);
    expect(answer.entityTypes.length + answer.attributes.length + answer.relationTypes.length).toBeGreaterThan(0);

    await open(page, packId);

    expect(await keys(page)).toEqual([
      ...answer.entityTypes.map((type) => `ENTITY_TYPE ${type.name}`),
      ...answer.attributes.map((attribute) => `ATTRIBUTE ${attribute.name}`),
      ...answer.relationTypes.map((type) => `RELATION_TYPE ${type.name}`),
    ]);
    // 수는 서버가 준 목록의 길이를 그대로 적은 것이다.
    await expect(page.getByTestId("glossary-total")).toHaveText(
      String(answer.entityTypes.length + answer.attributes.length + answer.relationTypes.length),
    );
    // 고치는 단추가 없다.
    const screen = page.locator("section[aria-labelledby=glossary-title]");
    await expect(screen.getByRole("button")).toHaveCount(0);
    // 칸은 Pack 을 고르는 것과 찾을 글자, 둘뿐이다.
    await expect(screen.locator("input, textarea, select")).toHaveCount(2);
    await expect(screen.locator("input:not([type=search]), textarea")).toHaveCount(0);
  });
}

test("줄마다 종류와 이름과 이름표와, 정의에서 옮긴 뜻이 보인다", async ({ page, request }) => {
  const packId = "e2e-actions";
  const answer = await definitionOf(request, packId);
  const typeLabel = (name: string) => answer.entityTypes.find((type) => type.name === name)?.label ?? name;
  await open(page, packId);

  const child = answer.entityTypes.find((type) => type.parents.length > 0)!;
  expect(child, "상위 유형이 있는 유형이 시험 자료에 있어야 한다").toBeTruthy();
  const typeRow = page.locator(`tr[data-kind="ENTITY_TYPE"][data-name="${child.name}"]`);
  await expect(typeRow.getByRole("cell").nth(0)).toHaveText("개체 유형");
  await expect(typeRow.getByRole("cell").nth(1)).toHaveText(child.label);
  await expect(typeRow.getByRole("cell").nth(2)).toHaveText(child.name);
  await expect(typeRow.getByRole("cell").nth(3)).toContainText(typeLabel(child.parents[0]!));
  await expect(typeRow.getByRole("cell").nth(3)).toContainText("하위 유형");

  const attribute = answer.attributes[0]!;
  const attributeRow = page.locator(`tr[data-kind="ATTRIBUTE"][data-name="${attribute.name}"]`);
  await expect(attributeRow.getByRole("cell").nth(0)).toHaveText("속성");
  await expect(attributeRow.getByRole("cell").nth(1)).toHaveText(attribute.label);
  await expect(attributeRow.getByRole("cell").nth(3)).toContainText(typeLabel(attribute.entityType));
  await expect(attributeRow.getByRole("cell").nth(3)).toContainText(/글자|정수|소수|날짜|참·거짓/);

  const relation = answer.relationTypes[0]!;
  const relationRow = page.locator(`tr[data-kind="RELATION_TYPE"][data-name="${relation.name}"]`);
  await expect(relationRow.getByRole("cell").nth(0)).toHaveText("관계 유형");
  await expect(relationRow.getByRole("cell").nth(1)).toHaveText(relation.label);
  await expect(relationRow.getByRole("cell").nth(3)).toContainText(typeLabel(relation.sourceType));
  await expect(relationRow.getByRole("cell").nth(3)).toContainText(typeLabel(relation.targetType));
  await expect(relationRow.getByRole("cell").nth(3)).toContainText(/출발에서 도착으로|도착에서 출발로|양쪽으로|퍼지지 않습니다/);

  // 언제의 정의인지가 보인다 (정의에는 조회 시점이 없다: 적재한 때가 그 자리다).
  await expect(page.getByTestId("glossary-loaded-at")).toHaveAttribute("datetime", /\d{4}-\d{2}-\d{2}T/);
});

test("글자로 찾으면 그 글자가 든 줄만, 차례는 그대로 남는다", async ({ page, request }) => {
  const packId = "e2e-actions";
  const answer = await definitionOf(request, packId);
  await open(page, packId);
  const all = await keys(page);
  // 찾기 전의 화면에서, 줄마다의 글 (종류, 이름표, 이름, 뜻)을 읽어 둔다.
  const texts = await rows(page).evaluateAll((every) =>
    every.map((row) => Array.from(row.querySelectorAll("td")).map((cell) => cell.textContent ?? "").join("\n")),
  );

  // 이름표의 한 조각으로 찾는다. 대문자와 소문자를 가리지 않는다.
  const label = answer.attributes[0]!.label;
  for (const query of [label, answer.relationTypes[0]!.name.toUpperCase(), "  " + answer.entityTypes[0]!.name + "  "]) {
    await page.getByLabel("찾을 글자").fill(query);
    const wanted = all.filter((_, index) => texts[index]!.toLowerCase().includes(query.trim().toLowerCase()));
    expect(wanted.length, `"${query}" 가 든 줄이 있어야 한다`).toBeGreaterThan(0);
    expect(wanted.length).toBeLessThan(all.length);
    await expect(rows(page)).toHaveCount(wanted.length);
    expect(await keys(page)).toEqual(wanted);
    await expect(page.getByTestId("glossary-shown")).toHaveText(String(wanted.length));
    // 전체 수는 그대로다.
    await expect(page.getByTestId("glossary-total")).toHaveText(String(all.length));
  }

  // 풀어 적은 한글 (NFD)로 찾아도 같은 줄이 남는다.
  const composed = label.normalize("NFC");
  if (composed.normalize("NFD") !== composed) {
    await page.getByLabel("찾을 글자").fill(composed.normalize("NFD"));
    expect(await keys(page)).toEqual(all.filter((_, index) => texts[index]!.normalize("NFC").toLowerCase().includes(composed.toLowerCase())));
  }

  // 없는 글자: 없다고 말한다. 빈 표로 두지 않는다.
  await page.getByLabel("찾을 글자").fill("이런-용어는-없다-zzz");
  await expect(page.getByRole("table", { name: "용어" })).toHaveCount(0);
  await expect(page.getByTestId("glossary")).toContainText("찾는 글자가 든 용어가 없습니다");

  // 지우면 모두 다시 보인다.
  await page.getByLabel("찾을 글자").fill("");
  expect(await keys(page)).toEqual(all);
});

test("메뉴에 용어 사전이 있고, Pack 을 바꾸면 찾던 글자는 그대로 두고 그 Pack 의 용어를 보인다", async ({ page, request }) => {
  await page.goto("/changes");
  await page.getByRole("navigation").getByRole("link", { name: "용어 사전" }).click();
  await expect(page.getByRole("heading", { level: 1, name: "용어 사전" })).toBeVisible();
  await expect(page.getByText("Pack 을 고르면 그 Pack 의 용어가 나옵니다")).toBeVisible();

  const other = await definitionOf(request, "retirement-pension");
  await page.getByLabel("Pack", { exact: true }).selectOption("e2e-actions");
  await expect(page.getByTestId("glossary")).toHaveAttribute("data-pack-id", "e2e-actions");
  // 어느 Pack 에서나 관계 유형의 줄의 종류 칸에 드는 글자로 찾아 둔다: 관계 유형의 줄이 남는다.
  await page.getByLabel("찾을 글자").fill("관계 유형");
  await page.getByLabel("Pack", { exact: true }).selectOption("retirement-pension");
  await expect(page.getByTestId("glossary")).toHaveAttribute("data-pack-id", "retirement-pension");
  await expect(page.getByTestId("glossary-total")).toHaveText(
    String(other.entityTypes.length + other.attributes.length + other.relationTypes.length),
  );
  // 찾던 글자는 그대로이고, 새 Pack 의 줄이 그 글자로 걸러져 있다.
  await expect(page.getByLabel("찾을 글자")).toHaveValue("관계 유형");
  const shown = Number(await page.getByTestId("glossary-shown").textContent());
  expect(shown).toBeGreaterThanOrEqual(other.relationTypes.length);
  // 걸러져 있다: 모든 줄이 남은 것이 아니고, 남은 줄에는 모두 그 글자가 있다.
  expect(shown).toBeLessThan(other.entityTypes.length + other.attributes.length + other.relationTypes.length);
  await expect(rows(page)).toHaveCount(shown);
  for (const text of await rows(page).allTextContents()) {
    expect(text).toContain("관계 유형");
  }
  expect((await keys(page)).filter((key) => key.startsWith("RELATION_TYPE "))).toEqual(
    other.relationTypes.map((type) => `RELATION_TYPE ${type.name}`),
  );
});

// ── Pack 과 무관한 일반 시험: 지어낸 작은 정의를 서버의 답 자리에 끼워 넣는다 ─────────────────────

const MADE_UP_PACK = { packId: "made-up", label: "지어낸 Pack", packVersion: "1", inputSources: [] };

function madeUpDefinition(parts: Partial<Definition>) {
  return {
    packId: "made-up",
    label: "지어낸 Pack",
    defaultMaxDepth: 1,
    loadedAt: "2026-01-02T03:04:05Z",
    packVersion: "1",
    formatVersion: 1,
    entityTypes: [],
    attributes: [],
    relationTypes: [],
    inputSources: [],
    rules: [],
    constraints: "",
    assignments: [],
    decisionTables: [],
    ...parts,
  };
}

async function openMadeUp(page: Page, definition: object) {
  await page.route("**/api/v1/packs", (route) =>
    route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({ packs: [MADE_UP_PACK] }) }),
  );
  await page.route("**/api/v1/pack-definition?**", (route) =>
    route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify(definition) }),
  );
  await page.goto("/glossary");
  await page.getByLabel("Pack", { exact: true }).selectOption("made-up");
  await expect(page.getByTestId("glossary")).toHaveAttribute("data-pack-id", "made-up");
}

test("용어가 하나도 없는 Pack 은 없다고 말하고 빈 표를 두지 않는다", async ({ page }) => {
  await openMadeUp(page, madeUpDefinition({}));

  await expect(page.getByTestId("glossary-total")).toHaveText("0");
  await expect(page.getByTestId("glossary")).toContainText("이 Pack 에는 용어가 없습니다");
  await expect(page.getByRole("table", { name: "용어" })).toHaveCount(0);
  // 찾을 글자를 적어도 "찾는 글자가 든 용어가 없다"가 아니라 용어가 없다고 말한다.
  await page.getByLabel("찾을 글자").fill("가");
  await expect(page.getByTestId("glossary")).not.toContainText("찾는 글자가 든 용어가 없습니다");
});

test("처음 보는 모양의 정의도 그대로 옮긴다: 상위 유형 둘, 표시 이름이 없는 유형, 모르는 형식과 방향, 정의에 없는 유형", async ({ page }) => {
  await openMadeUp(
    page,
    madeUpDefinition({
      entityTypes: [
        { name: "Zeta", label: "지타", parents: [], displayNameAttribute: null },
        { name: "Alpha", label: "알파", parents: ["Zeta", "Missing"], displayNameAttribute: null },
        { name: "Solo", label: "솔로", parents: [], displayNameAttribute: "gone" },
      ],
      attributes: [{ name: "weight", label: "무게", entityType: "Nowhere", valueFormat: "XYZ" }],
      relationTypes: [{ name: "joins", label: "잇는다", sourceType: "Alpha", targetType: "Nowhere", impactDirection: "FOO" }],
    }),
  );

  // 서버가 준 차례 그대로다: 이름의 순서로 다시 놓지 않는다.
  expect(await keys(page)).toEqual(["ENTITY_TYPE Zeta", "ENTITY_TYPE Alpha", "ENTITY_TYPE Solo", "ATTRIBUTE weight", "RELATION_TYPE joins"]);
  const meaning = (kind: string, name: string) => page.locator(`tr[data-kind="${kind}"][data-name="${name}"]`).getByRole("cell").nth(3);
  await expect(meaning("ENTITY_TYPE", "Zeta")).toHaveText("개체 유형입니다.");
  // 상위 유형을 모두 적는다. 정의에 없는 이름은 이름 그대로 적는다.
  await expect(meaning("ENTITY_TYPE", "Alpha")).toHaveText(
    "'지타', 'Missing'의 하위 유형입니다. 표시 이름의 속성은 이 유형에 적지 않았습니다. 상위 유형에 있으면 그것을 씁니다.",
  );
  await expect(meaning("ENTITY_TYPE", "Solo")).toHaveText("개체 유형입니다. 표시 이름은 속성 'gone'입니다.");
  // 모르는 값은 지어내지 않고 온 그대로 적는다.
  await expect(meaning("ATTRIBUTE", "weight")).toHaveText("개체 유형 'Nowhere'의 속성입니다. 값의 형식은 XYZ입니다.");
  await expect(meaning("RELATION_TYPE", "joins")).toHaveText("출발 '알파', 도착 'Nowhere'인 관계입니다. FOO");
  await expect(page.getByTestId("glossary-total")).toHaveText("5");
});

test("값의 형식 다섯과 영향 방향 넷을 맞는 낱말로 옮기고, 표시 이름의 속성은 이름표로 적는다", async ({ page }) => {
  const formats = { STRING: "글자", INTEGER: "정수", DECIMAL: "소수", DATE: "날짜", BOOLEAN: "참·거짓" };
  const directions = {
    SOURCE_TO_TARGET: "영향은 출발에서 도착으로 퍼집니다.",
    TARGET_TO_SOURCE: "영향은 도착에서 출발로 퍼집니다.",
    BOTH: "영향은 양쪽으로 퍼집니다.",
    NONE: "영향은 이 관계로 퍼지지 않습니다.",
  };
  await openMadeUp(
    page,
    madeUpDefinition({
      entityTypes: [
        { name: "Top", label: "위", parents: [], displayNameAttribute: "a-STRING" },
        // 상위 유형이 있고 표시 이름도 스스로 적은 유형.
        { name: "Sub", label: "아래", parents: ["Top"], displayNameAttribute: "a-DATE" },
      ],
      attributes: Object.keys(formats).map((format) => ({
        name: `a-${format}`,
        label: `이름표 ${format}`,
        entityType: "Top",
        valueFormat: format,
      })),
      relationTypes: Object.keys(directions).map((direction) => ({
        name: `r-${direction}`,
        label: `관계 ${direction}`,
        sourceType: "Top",
        targetType: "Sub",
        impactDirection: direction,
      })),
    }),
  );

  const meaning = (kind: string, name: string) => page.locator(`tr[data-kind="${kind}"][data-name="${name}"]`).getByRole("cell").nth(3);
  for (const [format, word] of Object.entries(formats)) {
    await expect(meaning("ATTRIBUTE", `a-${format}`)).toHaveText(`개체 유형 '위'의 속성입니다. 값의 형식은 ${word}입니다.`);
  }
  for (const [direction, sentence] of Object.entries(directions)) {
    await expect(meaning("RELATION_TYPE", `r-${direction}`)).toHaveText(`출발 '위', 도착 '아래'인 관계입니다. ${sentence}`);
  }
  await expect(meaning("ENTITY_TYPE", "Top")).toHaveText("개체 유형입니다. 표시 이름은 속성 '이름표 STRING'입니다.");
  await expect(meaning("ENTITY_TYPE", "Sub")).toHaveText("'위'의 하위 유형입니다. 표시 이름은 속성 '이름표 DATE'입니다.");
});

test("적재된 Pack 이 없으면 그렇다고 말한다", async ({ page }) => {
  await page.route("**/api/v1/packs", (route) =>
    route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({ packs: [] }) }),
  );
  await page.goto("/glossary");
  await expect(page.getByText("적재된 Pack 이 없습니다")).toBeVisible();
  await expect(page.getByLabel("찾을 글자")).toHaveCount(0);
});

test("정의를 받지 못하면 서버의 문구를 보이고 표를 남기지 않는다", async ({ page }) => {
  await page.goto("/glossary");
  await page.route("**/api/v1/pack-definition?**", (route) =>
    route.fulfill({
      status: 404,
      contentType: "application/problem+json",
      body: JSON.stringify({ status: 404, code: "PACK_NOT_FOUND", detail: "Pack 이 적재되어 있지 않습니다. Pack 의 식별자를 확인하세요." }),
    }),
  );
  await page.getByLabel("Pack", { exact: true }).selectOption("e2e-actions");
  await expect(page.getByRole("alert")).toContainText("적재되어 있지 않습니다");
  await expect(page.getByTestId("glossary")).toHaveCount(0);
});
