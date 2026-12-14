import type { Page } from "@playwright/test";
import { expect, test } from "./fixtures";

// N-06 수용 기준 (AI 기능의 7-5 "관계의 제안", D7 10-3절): 관계 지도 화면의 한 칸에서 제안을 청하고, 근거와 함께 보고,
// 확인하거나 물리친다. 모델 자리가 꺼져 있으면 (기본) 칸이 보이지 않는다.
//
// 시험용 서버는 모델 자리가 꺼져 있다 (모델이 없다). 그래서 내 정보의 답에서 모델 자리를 켠 것으로 바꾸고, 제안의 주소
// 셋의 답을 지어낸 값으로 끼워 넣는다: 화면이 서버가 준 것을 그대로 보이고 적힌 대로 보내는지를 본다. 서버의 규칙 (무엇을
// 받고 버리는가, 확인이 관계의 등록이 되는가)은 서버의 시험 (RelationSuggestionsApiTests)이 본다.
// Pack 과 그 정의는 시험용 서버의 것이다 (E2eSeedData). 제안의 값은 모두 지어낸 것이다.

const PACK = "e2e-actions";

type Suggestion = Record<string, unknown> & { id: string; status: string };

function entity(key: string, name: string) {
  return { entityId: `${PACK}|지어낸유형|${key}`, entityType: "지어낸유형", entityTypeLabel: "지어낸 유형", entityKey: key, displayName: name };
}

function suggestion(id: string, status: string, more: Record<string, unknown> = {}): Suggestion {
  return {
    id,
    relationType: "지어낸관계",
    relationTypeLabel: "지어낸 관계",
    from: entity(`A-${id}`, `가 ${id}`),
    to: entity(`B-${id}`, `나 ${id}`),
    asOf: "2026-03-01",
    evidence: {
      entityId: `${PACK}|지어낸유형|A-${id}`,
      attribute: "메모",
      attributeLabel: "메모의 이름표",
      text: `나 ${id} 와 함께 한다`,
      masked: false,
    },
    confidence: 0.812,
    modelName: "made-up-chat",
    status,
    requestedBy: "asker",
    requestedAt: "2026-03-02T01:02:03Z",
    decidedBy: null,
    decidedAt: null,
    decisionNote: null,
    editionId: null,
    ...more,
  };
}

// 내 정보의 답에서 모델 자리를 켠 것으로 (또는 끈 것으로) 바꾼다. 권한을 주면 그것으로 바꾼다.
async function session(page: Page, modelEnabled: boolean, permissions?: string[]) {
  await page.route("**/api/v1/session", async (route) => {
    if (route.request().method() !== "GET") {
      return route.fallback();
    }
    const response = await route.fetch();
    const body = await response.json();
    await route.fulfill({ response, json: { ...body, documentModelEnabled: modelEnabled, ...(permissions ? { permissions } : {}) } });
  });
}

type Calls = { lists: URL[]; suggests: Record<string, unknown>[]; decisions: Record<string, unknown>[] };

// 제안의 주소 셋의 답을 끼워 넣고, 화면이 보낸 것을 모은다. 서버가 가진 제안을 흉내 낸다.
async function suggestions(page: Page, stored: Suggestion[], suggestStatus = 200) {
  const calls: Calls = { lists: [], suggests: [], decisions: [] };
  await page.route("**/api/v1/relation-suggestions**", async (route) => {
    if (route.request().method() === "GET") {
      calls.lists.push(new URL(route.request().url()));
      return route.fulfill({ json: { packId: PACK, suggestions: stored } });
    }
    const body = route.request().postDataJSON() as Record<string, unknown>;
    calls.suggests.push(body);
    if (suggestStatus !== 200) {
      return route.fulfill({
        status: suggestStatus,
        contentType: "application/problem+json",
        json: { status: suggestStatus, code: "DOCUMENT_MODEL_UNAVAILABLE", detail: "모델이 답하지 않았습니다. 아무것도 바뀌지 않았습니다." },
      });
    }
    stored.push(suggestion("9", "PENDING"));
    return route.fulfill({
      json: {
        packId: PACK,
        relationType: body.relationType,
        asOf: body.asOf ?? "2026-12-31",
        modelName: "made-up-chat",
        requestCount: 2,
        acceptedCount: 1,
        discardedUnknownEntity: 3,
        discardedMissingEvidence: 4,
        discardedExisting: 5,
        discardedMalformed: 6,
        suggestions: stored,
      },
    });
  });
  await page.route("**/api/v1/relation-suggestion-decisions", async (route) => {
    const body = route.request().postDataJSON() as Record<string, unknown>;
    calls.decisions.push(body);
    const index = stored.findIndex((one) => one.id === body.suggestionId);
    const confirmed = body.decision === "CONFIRM";
    stored[index] = {
      ...stored[index]!,
      status: confirmed ? "CONFIRMED" : "REJECTED",
      decidedBy: "decider",
      decidedAt: "2026-03-03T04:05:06Z",
      decisionNote: body.note ?? null,
      editionId: confirmed ? "edition-1" : null,
    };
    return route.fulfill({
      json: {
        suggestion: stored[index],
        relation: confirmed
          ? {
              relationType: "지어낸관계",
              from: stored[index]!.from,
              to: stored[index]!.to,
              validFrom: body.effectiveDate ?? "2026-12-31",
              endedRelations: [],
              basis: { inputSourceId: "direct-relation:지어낸관계", inputSourceLabel: "직접 등록 (지어낸 관계)", editionNo: 7, effectiveDate: "2026-03-01" },
              editionId: "edition-1",
              changeEventId: "event-1",
              processing: { status: "PROCESSED", failedStage: null, failureCode: null, actionCount: 0 },
            }
          : null,
        processingNotStarted: false,
      },
    });
  });
  return calls;
}

async function open(page: Page) {
  await page.goto("/relations");
  const panel = page.getByRole("region", { name: "관계의 제안" });
  await expect(panel).toBeVisible();
  await panel.getByLabel("제안의 Pack").selectOption(PACK);
  return panel;
}

test("모델 자리가 꺼져 있으면 관계의 제안의 칸이 보이지 않고 그 주소를 부르지 않는다", async ({ page }) => {
  await session(page, false);
  const calls = await suggestions(page, [suggestion("1", "PENDING")]);

  await page.goto("/relations");

  await expect(page.getByRole("heading", { level: 1, name: "관계 지도" })).toBeVisible();
  await expect(page.getByRole("region", { name: "관계의 제안" })).toHaveCount(0);
  expect(calls.lists).toHaveLength(0);
});

test("제안을 서버가 준 차례대로 근거와 함께 보이고, 청하면 서버가 준 수를 그대로 알린다", async ({ page, request }) => {
  const definition = (await (await request.get("/api/v1/pack-definition", { params: { packId: PACK } })).json()) as {
    relationTypes: { name: string; label: string }[];
  };
  const relationType = definition.relationTypes[0]!;
  await session(page, true);
  // 넣은 차례가 이름의 순과 다르다: 화면이 다시 정렬하지 않는지 본다.
  const calls = await suggestions(page, [
    suggestion("7", "PENDING"),
    suggestion("2", "REJECTED", { decidedBy: "decider", decidedAt: "2026-03-03T04:05:06Z", decisionNote: "이름만 같다" }),
    suggestion("5", "PENDING", { evidence: { entityId: `${PACK}|지어낸유형|B-5`, attribute: "메모", attributeLabel: "메모의 이름표", text: null, masked: true } }),
  ]);
  const panel = await open(page);
  const rows = panel.getByRole("table", { name: "관계의 제안" }).locator("tbody tr");

  await expect(rows).toHaveCount(3);
  expect(await rows.evaluateAll((all) => all.map((row) => row.getAttribute("data-suggestion-id")))).toEqual(["7", "2", "5"]);
  expect(calls.lists[0]!.searchParams.get("packId")).toBe(PACK);
  const first = rows.nth(0);
  await expect(first).toContainText("지어낸 관계");
  await expect(first.getByTestId("entity-name").nth(0)).toHaveText("가 7");
  await expect(first.getByTestId("entity-name").nth(1)).toHaveText("나 7");
  // 근거: 글과, 어느 쪽 개체의 어느 속성의 언제의 값인지.
  await expect(first.getByTestId("suggestion-evidence")).toContainText("나 7 와 함께 한다");
  await expect(first.getByTestId("suggestion-evidence")).toContainText("출발 개체의 메모의 이름표 (2026-03-01 의 값)");
  await expect(first).toContainText("0.812");
  await expect(first.getByTestId("suggestion-status")).toHaveText("확인을 기다림");
  // 물리친 것은 누가 언제 왜 했는지가 보이고 정하는 단추가 없다.
  await expect(rows.nth(1).getByTestId("suggestion-status")).toContainText("물리침");
  await expect(rows.nth(1).getByTestId("suggestion-status")).toContainText("decider");
  await expect(rows.nth(1).getByTestId("suggestion-status")).toContainText("이름만 같다");
  await expect(rows.nth(1).getByRole("button")).toHaveCount(0);
  // 가린 근거는 글을 보이지 않는다. 도착 쪽의 글이다.
  await expect(rows.nth(2).getByTestId("suggestion-evidence")).toContainText("가릴 속성의 글이라 보이지 않습니다");
  await expect(rows.nth(2).getByTestId("suggestion-evidence")).toContainText("도착 개체의");

  // 청한다: 관계 유형을 골라 제안 받기. 조회 시점을 비웠으면 보내지 않는다 (서버가 오늘로 정한다).
  await expect(panel.getByRole("button", { name: "제안 받기" })).toBeDisabled();
  await panel.getByLabel("제안받을 관계 유형").selectOption(relationType.name);
  await panel.getByRole("button", { name: "제안 받기" }).click();
  await expect(panel.getByTestId("suggestion-outcome")).toContainText("2번 물어 1건을 제안으로 넣었습니다");
  await expect(panel.getByTestId("suggestion-outcome")).toContainText("조회 시점 2026-12-31");
  await expect(panel.getByTestId("suggestion-outcome")).toContainText(
    "이미 있는 쌍 5건, 근거가 글에 없는 것 4건, 보낸 것에 없는 개체 3건, 꼴이 틀린 것 6건",
  );
  expect(calls.suggests).toEqual([{ packId: PACK, relationType: relationType.name }]);
  await expect(rows).toHaveCount(4);
  expect(await rows.evaluateAll((all) => all.map((row) => row.getAttribute("data-suggestion-id")))).toEqual(["7", "2", "5", "9"]);
});

test("확인하면 등록한 관계를 알리고, 물리치면 사유를 보내며, 정한 제안에는 단추가 없다", async ({ page }) => {
  await session(page, true);
  const calls = await suggestions(page, [suggestion("3", "PENDING"), suggestion("4", "PENDING")]);
  const panel = await open(page);
  const row = (id: string) => panel.locator(`tr[data-suggestion-id="${id}"]`);

  await row("3").getByRole("button", { name: "확인" }).click();
  await expect(panel.getByTestId("suggestion-outcome")).toContainText("확인했습니다");
  await expect(panel.getByTestId("suggestion-outcome")).toContainText("직접 등록 (지어낸 관계) 7판");
  await expect(row("3")).toHaveAttribute("data-status", "CONFIRMED");
  await expect(row("3").getByTestId("suggestion-status")).toContainText("확인함");
  await expect(row("3").getByRole("button")).toHaveCount(0);

  await row("4").getByLabel("사유").fill("  이름만 같다  ");
  await row("4").getByRole("button", { name: "물리치기" }).click();
  await expect(panel.getByTestId("suggestion-outcome")).toContainText("물리쳤습니다");
  await expect(row("4")).toHaveAttribute("data-status", "REJECTED");
  await expect(row("4").getByRole("button")).toHaveCount(0);

  // 조회 시점을 비웠으므로 적용일을 보내지 않는다. 사유는 앞뒤의 빈칸을 떼고, 없으면 보내지 않는다.
  expect(calls.decisions).toEqual([
    { suggestionId: "3", decision: "CONFIRM" },
    { suggestionId: "4", decision: "REJECT", note: "이름만 같다" },
  ]);
});

test("판을 올리는 권한이 없으면 제안을 보기만 한다", async ({ page }) => {
  await session(page, true, ["READ"]);
  await suggestions(page, [suggestion("1", "PENDING")]);
  const panel = await open(page);

  await expect(panel.getByRole("table", { name: "관계의 제안" }).locator("tbody tr")).toHaveCount(1);
  await expect(panel.getByRole("button")).toHaveCount(0);
  await expect(panel.getByLabel("제안받을 관계 유형")).toHaveCount(0);
  await expect(panel.getByRole("columnheader", { name: "정하기" })).toHaveCount(0);
});

test("제안이 없으면 없다고 말하고, 모델이 답하지 않으면 서버의 문구를 보이며 목록은 그대로다", async ({ page, request }) => {
  const definition = (await (await request.get("/api/v1/pack-definition", { params: { packId: PACK } })).json()) as {
    relationTypes: { name: string }[];
  };
  await session(page, true);
  const calls = await suggestions(page, [], 502);
  const panel = await open(page);

  await expect(panel).toContainText("이 Pack 에는 제안이 없습니다");
  await expect(panel.getByRole("table", { name: "관계의 제안" })).toHaveCount(0);
  await panel.getByLabel("제안받을 관계 유형").selectOption(definition.relationTypes[0]!.name);
  await panel.getByRole("button", { name: "제안 받기" }).click();
  await expect(panel.getByRole("alert")).toContainText("모델이 답하지 않았습니다");
  await expect(panel).toContainText("이 Pack 에는 제안이 없습니다");
  expect(calls.suggests).toHaveLength(1);
});
