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
      basis: "ENTITY_TEXT",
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
async function session(page: Page, modelEnabled: boolean, permissions?: string[], documentsEnabled = false) {
  await page.route("**/api/v1/session", async (route) => {
    if (route.request().method() !== "GET") {
      return route.fallback();
    }
    const response = await route.fetch();
    const body = await response.json();
    await route.fulfill({ response, json: { ...body, documentModelEnabled: modelEnabled, documentsEnabled, ...(permissions ? { permissions } : {}) } });
  });
}

type Calls = { lists: URL[]; suggests: Record<string, unknown>[]; decisions: Record<string, unknown>[] };

// 제안의 주소 셋의 답을 끼워 넣고, 화면이 보낸 것을 모은다. 서버가 가진 제안을 흉내 낸다.
async function suggestions(page: Page, stored: Suggestion[], suggestStatus = 200, pageSize = 50) {
  const calls: Calls = { lists: [], suggests: [], decisions: [] };
  await page.route("**/api/v1/relation-suggestions**", async (route) => {
    if (route.request().method() === "GET") {
      calls.lists.push(new URL(route.request().url()));
      const offset = Number(new URL(route.request().url()).searchParams.get("offset") ?? "0");
      return route.fulfill({
        json: { packId: PACK, total: stored.length, offset, limit: pageSize, suggestions: stored.slice(offset, offset + pageSize) },
      });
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
    // 같은 쌍은 한 번만 제안된다: 다시 청해도 쌓이지 않는다 (그때 넣은 수는 0 이다).
    const added = !stored.some((one) => one.id === "9");
    if (added) {
      stored.push(suggestion("9", "PENDING"));
    }
    return route.fulfill({
      json: {
        packId: PACK,
        relationType: body.relationType,
        asOf: body.asOf ?? "2026-12-31",
        modelName: "made-up-chat",
        requestCount: 2,
        acceptedCount: added ? 1 : 0,
        discardedUnknownEntity: 3,
        discardedMissingEvidence: 4,
        discardedExisting: 5,
        discardedMalformed: 6,
        total: stored.length,
        offset: 0,
        limit: pageSize,
        suggestions: stored.slice(0, pageSize),
      },
    });
  });
  await page.route("**/api/v1/relation-suggestion-decisions", async (route) => {
    const body = route.request().postDataJSON() as Record<string, unknown>;
    calls.decisions.push(body);
    const index = stored.findIndex((one) => one.id === body.suggestionId);
    const confirmed = body.decision === "CONFIRM";
    // 사유에 "이미" 를 적은 확인은 그 관계가 직접 등록으로 이미 있던 것으로 답한다.
    const already = confirmed && body.note === "이미";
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
        alreadyRegistered: already,
        relation: confirmed && !already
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
    suggestion("5", "PENDING", { evidence: { basis: "ENTITY_TEXT", entityId: `${PACK}|지어낸유형|B-5`, attribute: "메모", attributeLabel: "메모의 이름표", text: null, masked: true } }),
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

// ── 남은 조각: 붙여 넣은 글 (셋째 바탕)과 문서의 글 (첫째 바탕) ─────────────────────────

test("붙여 넣은 글을 고르면 그 글을 적은 그대로 실어 청하고, 그 제안의 근거는 구절뿐이다", async ({ page, request }) => {
  const definition = (await (await request.get("/api/v1/pack-definition", { params: { packId: PACK } })).json()) as {
    relationTypes: { name: string }[];
  };
  const relationType = definition.relationTypes[0]!.name;
  await session(page, true);
  const calls = await suggestions(page, [
    suggestion("6", "PENDING", {
      evidence: { basis: "PASTED_TEXT", entityId: null, attribute: null, attributeLabel: null, text: "A-6 은 나 6 과 함께 한다", masked: false },
    }),
  ]);
  const panel = await open(page);

  // 붙여 넣은 글에서 나온 제안: 구절과 그 바탕이 보인다. 개체의 속성은 적지 않는다.
  const evidence = panel.locator('tr[data-suggestion-id="6"]').getByTestId("suggestion-evidence");
  await expect(evidence).toContainText("A-6 은 나 6 과 함께 한다");
  await expect(evidence).toContainText("붙여 넣은 글의 구절");
  await expect(evidence).not.toContainText("개체의");

  // 문서 통합이 꺼져 있으면 문서의 글은 고를 수 없다. 처음에는 개체의 글이고 붙여 넣는 칸이 없다.
  await expect(panel.getByRole("radio", { name: "개체의 글" })).toBeChecked();
  await expect(panel.getByRole("radio", { name: "문서의 글" })).toHaveCount(0);
  await expect(panel.getByRole("textbox", { name: "붙여 넣은 글" })).toHaveCount(0);

  await panel.getByRole("radio", { name: "붙여 넣은 글" }).check();
  await panel.getByLabel("제안받을 관계 유형").selectOption(relationType);
  // 글이 비었으면 청하지 못한다.
  await expect(panel.getByRole("button", { name: "제안 받기" })).toBeDisabled();
  await expect(panel).toContainText("저장하지 않습니다");
  // 빈칸뿐인 글이 빈 글인지는 서버가 정한다 (화면과 서버가 빈칸을 다르게 보지 않게): 화면은 아무것도 없는 글만 막는다.
  await panel.getByRole("textbox", { name: "붙여 넣은 글" }).fill("\u00a0 ");
  await expect(panel.getByRole("button", { name: "제안 받기" })).toBeEnabled();
  await panel.getByRole("textbox", { name: "붙여 넣은 글" }).fill("");
  await expect(panel.getByRole("button", { name: "제안 받기" })).toBeDisabled();
  await panel.getByRole("textbox", { name: "붙여 넣은 글" }).fill("모임에서 정한 것.\n A-9 는 나 9 와 함께 한다. ");
  await panel.getByRole("button", { name: "제안 받기" }).click();

  await expect(panel.getByTestId("suggestion-outcome")).toContainText("2번 물어 1건을 제안으로 넣었습니다");
  // 글은 앞뒤의 빈칸까지 적은 그대로 간다 (서버가 근거의 구절을 그 글에서 글자 그대로 찾는다).
  expect(calls.suggests).toEqual([{ packId: PACK, relationType, text: "모임에서 정한 것.\n A-9 는 나 9 와 함께 한다. " }]);

  // 긴 글은 자르지 않고 글자 수를 보인다. 한도는 설치 설정이라 화면이 정하지 않는다: 넘는지는 서버가 정해 알린다.
  await panel.getByRole("textbox", { name: "붙여 넣은 글" }).fill("가".repeat(20001));
  await expect(panel.getByTestId("suggestion-pasted-count")).toHaveText("20,001자");
  await expect(panel.getByRole("textbox", { name: "붙여 넣은 글" })).toHaveValue("가".repeat(20001));
  await expect(panel.getByRole("button", { name: "제안 받기" })).toBeEnabled();

  // 개체의 글로 되돌리면 글을 싣지 않는다.
  await panel.getByRole("radio", { name: "개체의 글" }).check();
  await panel.getByRole("button", { name: "제안 받기" }).click();
  await expect.poll(() => calls.suggests.length).toBe(2);
  expect(calls.suggests[1]).toEqual({ packId: PACK, relationType });
});

type DocumentCalls = { lists: URL[]; details: URL[]; links: URL[]; suggests: Record<string, unknown>[]; decisions: Record<string, unknown>[] };

type DocumentLink = Record<string, unknown> & { proposalNo: number; status: string };

function link(proposalNo: number, status: string, more: Record<string, unknown> = {}): DocumentLink {
  return {
    proposalNo,
    entityId: `${PACK}|지어낸유형|B-${proposalNo}`,
    candidates: [],
    fragmentSeq: proposalNo,
    start: 0,
    end: 4,
    matchedText: `나 ${proposalNo} 의 일`,
    masked: false,
    method: "MODEL",
    matchedAttribute: null,
    confidence: 0.7,
    modelName: "made-up-chat",
    status,
    decidedAt: null,
    decidedBy: null,
    comment: null,
    ...more,
  };
}

function revision(revisionNo: string, status: string) {
  return {
    revisionNo,
    title: "지어낸 절차",
    validFrom: "2026-04-01",
    status,
    sha256: "0".repeat(64),
    sizeBytes: 10,
    fileName: "지어낸.txt",
    registeredAt: "2026-03-02T01:02:03Z",
    registeredBy: "asker",
    extraction: "DONE",
    fragmentCount: 3,
  };
}

const DOC = `${PACK}|지어낸문서|D-1`;

// 문서 통합의 주소 다섯의 답을 끼워 넣고, 화면이 보낸 것을 모은다. 시험용 서버는 문서 통합이 꺼져 있다.
async function documents(page: Page, stored: DocumentLink[], suggestStatus = 200) {
  const calls: DocumentCalls = { lists: [], details: [], links: [], suggests: [], decisions: [] };
  const doc = (no: string, title: string) => ({
    documentId: `${PACK}|지어낸문서|${no}`,
    packId: PACK,
    documentType: "지어낸문서",
    documentNo: no,
    title,
    effectiveRevision: null,
    revisionCount: 2,
    linkCount: 0,
    stale: false,
  });
  await page.route(/\/api\/v1\/documents\?/, async (route) => {
    const url = new URL(route.request().url());
    calls.lists.push(url);
    const offset = Number(url.searchParams.get("offset") ?? "0");
    // "줄어든" 으로 찾으면 다음 쪽으로 넘기는 사이 문서가 줄어든 것처럼 답한다 (둘째 쪽이 비어 있다).
    const shrunk = url.searchParams.get("q") === "줄어든" && offset > 0;
    const all =
      url.searchParams.get("q") === "없는것" || shrunk ? [] : [doc("D-1", "지어낸 절차"), doc("D-2", "초안이 없는 문서"), doc("D-3", "다음 쪽의 문서")];
    if (shrunk) {
      return route.fulfill({ json: { packId: PACK, asOf: "2026-12-31", total: 2, offset, limit: 2, documents: [] } });
    }
    return route.fulfill({
      json: { packId: PACK, asOf: "2026-12-31", total: all.length, offset, limit: 2, documents: all.slice(offset, offset + 2) },
    });
  });
  await page.route(/\/api\/v1\/document\?/, async (route) => {
    const url = new URL(route.request().url());
    calls.details.push(url);
    const first = url.searchParams.get("documentId") === DOC;
    return route.fulfill({
      json: {
        asOf: "2026-12-31",
        document: doc(first ? "D-1" : "D-2", "지어낸 절차"),
        revisions: first ? [revision("1", "CONFIRMED"), revision("2", "DRAFT")] : [revision("1", "CONFIRMED")],
        links: [],
        stale: false,
        staleReasonTotal: 0,
        staleReasons: [],
      },
    });
  });
  await page.route(/\/api\/v1\/document-links\?/, async (route) => {
    calls.links.push(new URL(route.request().url()));
    return route.fulfill({ json: { documentId: DOC, revisionNo: "2", revisionStatus: "DRAFT", links: stored } });
  });
  await page.route("**/api/v1/document-link-suggestions", async (route) => {
    calls.suggests.push(route.request().postDataJSON() as Record<string, unknown>);
    if (suggestStatus !== 200) {
      return route.fulfill({
        status: suggestStatus,
        contentType: "application/problem+json",
        json: { status: suggestStatus, code: "DOCUMENT_MODEL_UNAVAILABLE", detail: "모델이 답하지 않았습니다. 아무것도 바뀌지 않았습니다." },
      });
    }
    stored.push(link(8, "PROPOSED"));
    return route.fulfill({
      json: {
        documentId: DOC,
        revisionNo: "2",
        revisionStatus: "DRAFT",
        modelName: "made-up-chat",
        requestCount: 2,
        acceptedCount: 1,
        discardedUnknownEntity: 3,
        discardedMissingEvidence: 4,
        discardedExisting: 5,
        discardedMalformed: 6,
        links: stored,
      },
    });
  });
  await page.route("**/api/v1/document-link-decisions", async (route) => {
    const body = route.request().postDataJSON() as Record<string, unknown>;
    calls.decisions.push(body);
    const index = stored.findIndex((one) => one.proposalNo === body.proposalNo);
    stored[index] = { ...stored[index]!, status: body.decision === "CONFIRM" ? "CONFIRMED" : "REJECTED", decidedBy: "decider" };
    return route.fulfill({ json: { documentId: DOC, revisionNo: "2", revisionStatus: "DRAFT", links: stored } });
  });
  return calls;
}

test("문서의 글을 고르면 초안인 개정의 연결의 제안을 받고 확인하거나 물리친다", async ({ page }) => {
  await session(page, true, undefined, true);
  await suggestions(page, []);
  // 차례가 번호의 순과 다르다: 화면이 다시 정렬하지 않는지 본다.
  const calls = await documents(page, [link(5, "PROPOSED"), link(2, "CONFIRMED", { method: "IDENTIFIER", modelName: null, confidence: 1 })]);
  const panel = await open(page);

  await panel.getByRole("radio", { name: "문서의 글" }).check();
  const inner = panel.getByRole("region", { name: "문서의 글에서 찾기" });
  await expect(inner).toContainText("문서와 개체의 연결");
  // 관계의 제안이 없다는 말은 남되, 고를 수 없는 관계 유형을 고르라고 하지 않는다. 다른 바탕으로 돌아가면 다시 말한다.
  await expect(panel.getByTestId("suggestions-none")).toHaveText("이 Pack 에는 관계의 제안이 없습니다.");
  await panel.getByRole("radio", { name: "개체의 글" }).check();
  await expect(panel.getByTestId("suggestions-none")).toHaveText("이 Pack 에는 제안이 없습니다. 관계 유형을 골라 제안을 받으세요.");
  await panel.getByRole("radio", { name: "문서의 글" }).check();
  // 관계 유형은 고르지 않는다 (문서의 연결에는 관계 유형이 없다).
  await expect(panel.getByLabel("제안받을 관계 유형")).toHaveCount(0);
  expect(calls.lists[0]!.searchParams.get("packId")).toBe(PACK);
  // 서버가 나눠 준 목록을 쪽으로 넘긴다 (서버가 준 수와 자리 그대로). 넘기는 것은 서버에 묻는다.
  await expect(inner.getByTestId("suggestion-documents-range")).toHaveText("문서 3건 가운데 1~2번째");
  await expect(inner.getByRole("button", { name: "이전 문서" })).toBeDisabled();
  await inner.getByRole("button", { name: "다음 문서" }).click();
  await expect(inner.getByTestId("suggestion-documents-range")).toHaveText("문서 3건 가운데 3~3번째");
  await expect(inner.getByLabel("문서", { exact: true }).locator("option")).toHaveText(["문서를 고르세요", "D-3 다음 쪽의 문서"]);
  expect(calls.lists.at(-1)!.searchParams.get("offset")).toBe("2");
  await expect(inner.getByRole("button", { name: "다음 문서" })).toBeDisabled();
  await inner.getByRole("button", { name: "이전 문서" }).click();
  await expect(inner.getByTestId("suggestion-documents-range")).toHaveText("문서 3건 가운데 1~2번째");

  // 초안인 개정이 없는 문서는 그렇다고 말한다.
  await inner.getByLabel("문서", { exact: true }).selectOption(`${PACK}|지어낸문서|D-2`);
  await expect(inner.getByTestId("suggestion-drafts-none")).toBeVisible();
  await expect(inner.getByRole("button", { name: "연결의 제안 받기" })).toHaveCount(0);

  // 고르는 목록에는 초안인 개정만 있다.
  await inner.getByLabel("문서", { exact: true }).selectOption(DOC);
  await expect(inner.getByLabel("초안인 개정").locator("option")).toHaveText(["개정을 고르세요", "2 (2026-04-01 부터)"]);
  await inner.getByLabel("초안인 개정").selectOption("2");
  const rows = inner.getByRole("table", { name: "문서의 연결의 제안" }).locator("tbody tr");
  await expect(rows).toHaveCount(2);
  expect(await rows.evaluateAll((all) => all.map((row) => row.getAttribute("data-proposal-no")))).toEqual(["5", "2"]);
  await expect(rows.nth(0)).toContainText("모델의 제안");
  await expect(rows.nth(0)).toContainText("조각 5: 나 5 의 일");
  // 확정된 연결에는 단추가 없다.
  await expect(rows.nth(1).getByRole("button")).toHaveCount(0);

  await inner.getByRole("button", { name: "연결의 제안 받기" }).click();
  await expect(inner.getByTestId("document-suggestion-outcome")).toContainText("2번 물어 1건을 연결의 제안으로 넣었습니다");
  await expect(inner.getByTestId("document-suggestion-outcome")).toContainText(
    "이미 그 개정에 있는 개체 5건, 근거가 글에 없는 것 4건, 후보에 없는 개체 3건, 꼴이 틀린 것 6건",
  );
  expect(calls.suggests).toEqual([{ documentId: DOC, revisionNo: "2" }]);
  await expect(rows).toHaveCount(3);

  await inner.locator('tr[data-proposal-no="5"]').getByRole("button", { name: "확인" }).click();
  await expect(inner.getByTestId("document-suggestion-outcome")).toContainText("제안 5 을(를) 확인했습니다");
  await expect(inner.locator('tr[data-proposal-no="5"]')).toHaveAttribute("data-status", "CONFIRMED");
  await inner.locator('tr[data-proposal-no="8"]').getByRole("button", { name: "물리치기" }).click();
  await expect(inner.locator('tr[data-proposal-no="8"]')).toHaveAttribute("data-status", "REJECTED");
  expect(calls.decisions).toEqual([
    { documentId: DOC, revisionNo: "2", proposalNo: 5, decision: "CONFIRM" },
    { documentId: DOC, revisionNo: "2", proposalNo: 8, decision: "REJECT" },
  ]);

  // 찾는 글자는 서버에 보낸다. 맞는 문서가 없으면 없다고 말한다. 앞에 고른 문서의 연결과 단추는 남지 않는다.
  await inner.getByLabel("문서 번호나 제목에서 찾기").fill(" 없는것 ");
  await inner.getByRole("button", { name: "문서 찾기" }).click();
  await expect(inner.getByTestId("suggestion-documents-none")).toContainText("찾는 글자에 맞는 문서가 없습니다");
  expect(calls.lists.at(-1)!.searchParams.get("q")).toBe("없는것");
  await expect(inner.getByRole("table", { name: "문서의 연결의 제안" })).toHaveCount(0);
  await expect(inner.getByRole("button", { name: "연결의 제안 받기" })).toHaveCount(0);
});

test("문서의 글에서 모델이 답하지 않으면 서버의 문구를 보이고 연결은 그대로다", async ({ page }) => {
  await session(page, true, undefined, true);
  await suggestions(page, []);
  await documents(page, [], 502);
  const panel = await open(page);

  await panel.getByRole("radio", { name: "문서의 글" }).check();
  const inner = panel.getByRole("region", { name: "문서의 글에서 찾기" });
  await inner.getByLabel("문서", { exact: true }).selectOption(DOC);
  await inner.getByLabel("초안인 개정").selectOption("2");
  await expect(inner.getByTestId("suggestion-links-none")).toContainText("이 개정에는 연결이 없습니다");
  await inner.getByRole("button", { name: "연결의 제안 받기" }).click();

  await expect(inner.getByRole("alert")).toContainText("모델이 답하지 않았습니다");
  await expect(inner.getByTestId("suggestion-links-none")).toBeVisible();
});

test("같은 값의 개체가 여럿인 연결의 제안은 그 칸에서 개체를 골라 확인한다", async ({ page }) => {
  await session(page, true, undefined, true);
  await suggestions(page, []);
  const first = `${PACK}|지어낸유형|B-61`;
  const second = `${PACK}|지어낸유형|B-62`;
  const calls = await documents(page, [
    link(6, "PROPOSED", { entityId: null, candidates: [first, second], method: "NAME", modelName: null, confidence: 1 }),
    // 개체도 후보도 없는 제안 (후보이던 개체가 없어졌다): 확인하지 못한다.
    link(7, "PROPOSED", { entityId: null, candidates: [], method: "NAME", modelName: null, confidence: 1 }),
  ]);
  const panel = await open(page);

  await panel.getByRole("radio", { name: "문서의 글" }).check();
  const inner = panel.getByRole("region", { name: "문서의 글에서 찾기" });
  await inner.getByLabel("문서", { exact: true }).selectOption(DOC);
  await inner.getByLabel("초안인 개정").selectOption("2");
  const row = inner.locator('tr[data-proposal-no="6"]');

  // 후보는 서버가 준 차례다. 고르기 전에는 확인하지 못한다. 물리치는 것은 고르지 않아도 된다.
  await expect(row.getByLabel("제안 6 의 개체 고르기").locator("option")).toHaveText(["고르세요", first, second]);
  await expect(row.getByRole("button", { name: "확인" })).toBeDisabled();
  await expect(row.getByRole("button", { name: "물리치기" })).toBeEnabled();
  await expect(inner.locator('tr[data-proposal-no="7"]').getByRole("button", { name: "확인" })).toBeDisabled();
  await expect(inner.locator('tr[data-proposal-no="7"]').getByRole("button", { name: "물리치기" })).toBeEnabled();
  // 고른 뒤에 서버가 연결을 다시 주면 (제안을 다시 받았다) 고른 것을 비운다: 앞의 목록에서 고른 개체를 보내지 않는다.
  await row.getByLabel("제안 6 의 개체 고르기").selectOption(first);
  await expect(row.getByRole("button", { name: "확인" })).toBeEnabled();
  await inner.getByRole("button", { name: "연결의 제안 받기" }).click();
  await expect(inner.getByTestId("document-suggestion-outcome")).toContainText("연결의 제안으로 넣었습니다");
  await expect(row.getByLabel("제안 6 의 개체 고르기")).toHaveValue("");
  await expect(row.getByRole("button", { name: "확인" })).toBeDisabled();
  await row.getByLabel("제안 6 의 개체 고르기").selectOption(second);
  await row.getByRole("button", { name: "확인" }).click();

  await expect(inner.getByTestId("document-suggestion-outcome")).toContainText("제안 6 을(를) 확인했습니다");
  expect(calls.decisions).toEqual([{ documentId: DOC, revisionNo: "2", proposalNo: 6, decision: "CONFIRM", entityId: second }]);
});

test("제안의 목록을 서버가 나눠 준 대로 넘기고, 청한 뒤에는 새 제안이 든 마지막 쪽을 보인다", async ({ page, request }) => {
  const definition = (await (await request.get("/api/v1/pack-definition", { params: { packId: PACK } })).json()) as {
    relationTypes: { name: string }[];
  };
  await session(page, true);
  const calls = await suggestions(page, [suggestion("1", "PENDING"), suggestion("2", "PENDING"), suggestion("3", "PENDING")], 200, 2);
  const panel = await open(page);
  const rows = panel.getByRole("table", { name: "관계의 제안" }).locator("tbody tr");
  const ids = () => rows.evaluateAll((all) => all.map((row) => row.getAttribute("data-suggestion-id")));

  // 첫 쪽: 서버가 준 전체 수와 자리 그대로.
  await expect(panel.getByTestId("suggestions-range")).toHaveText("제안 3건 가운데 1~2번째");
  expect(await ids()).toEqual(["1", "2"]);
  await expect(panel.getByRole("button", { name: "이전 제안" })).toBeDisabled();
  await panel.getByRole("button", { name: "다음 제안" }).click();
  await expect(panel.getByTestId("suggestions-range")).toHaveText("제안 3건 가운데 3~3번째");
  expect(await ids()).toEqual(["3"]);
  expect(calls.lists.at(-1)!.searchParams.get("offset")).toBe("2");
  await expect(panel.getByRole("button", { name: "다음 제안" })).toBeDisabled();
  await panel.getByRole("button", { name: "이전 제안" }).click();
  await expect(panel.getByTestId("suggestions-range")).toHaveText("제안 3건 가운데 1~2번째");
  expect(await ids()).toEqual(["1", "2"]);

  // 청하면 새 제안은 목록의 끝에 든다: 마지막 쪽을 다시 받아 보인다.
  await panel.getByLabel("제안받을 관계 유형").selectOption(definition.relationTypes[0]!.name);
  await panel.getByRole("button", { name: "제안 받기" }).click();
  await expect(panel.getByTestId("suggestion-outcome")).toContainText("1건을 제안으로 넣었습니다");
  await expect(panel.getByTestId("suggestions-range")).toHaveText("제안 4건 가운데 3~4번째");
  expect(await ids()).toEqual(["3", "9"]);

  // 다시 청해 넣은 것이 없으면 보던 쪽을 옮기지 않는다 (첫 쪽으로 돌아가 청해도 첫 쪽 그대로다).
  await panel.getByRole("button", { name: "이전 제안" }).click();
  await expect(panel.getByTestId("suggestions-range")).toHaveText("제안 4건 가운데 1~2번째");
  await panel.getByRole("button", { name: "제안 받기" }).click();
  await expect(panel.getByTestId("suggestion-outcome")).toContainText("0건을 제안으로 넣었습니다");
  await expect(panel.getByTestId("suggestions-range")).toHaveText("제안 4건 가운데 1~2번째");
  expect(await ids()).toEqual(["1", "2"]);
  await panel.getByRole("button", { name: "다음 제안" }).click();
  await expect(panel.getByTestId("suggestions-range")).toHaveText("제안 4건 가운데 3~4번째");

  // 정한 뒤에는 보던 쪽을 다시 받는다.
  await panel.locator('tr[data-suggestion-id="9"]').getByRole("button", { name: "물리치기" }).click();
  await expect(panel.locator('tr[data-suggestion-id="9"]')).toHaveAttribute("data-status", "REJECTED");
  await expect(panel.getByTestId("suggestions-range")).toHaveText("제안 4건 가운데 3~4번째");
  expect(calls.lists.at(-1)!.searchParams.get("offset")).toBe("2");

  // 보던 자리 뒤로 제안이 줄어 빈 쪽이 오면 없다고 말하지 않고 돌아갈 길을 준다 (이 Pack 에 제안이 없는 것이 아니다).
  await page.route("**/api/v1/relation-suggestions?*offset=2*", (route) =>
    route.fulfill({ json: { packId: PACK, total: 2, offset: 2, limit: 2, suggestions: [] } }),
  );
  await panel.getByRole("button", { name: "이전 제안" }).click();
  await panel.getByRole("button", { name: "다음 제안" }).click();
  await expect(panel.getByTestId("suggestions-past-end")).toContainText("이 자리에는 제안이 없습니다 (제안 2건)");
  await expect(panel.getByTestId("suggestions-none")).toHaveCount(0);
  await expect(panel.getByTestId("suggestions-range")).toHaveCount(0);
  await panel.getByTestId("suggestions-past-end").getByRole("button", { name: "이전 제안" }).click();
  await expect(panel.getByTestId("suggestions-range")).toHaveText("제안 4건 가운데 1~2번째");
});

test("확인한 관계가 직접 등록으로 이미 있었으면 다시 등록하지 않았다고 알린다", async ({ page }) => {
  await session(page, true);
  await suggestions(page, [suggestion("3", "PENDING")]);
  const panel = await open(page);
  const row = panel.locator('tr[data-suggestion-id="3"]');

  await row.getByLabel("사유").fill("이미");
  await row.getByRole("button", { name: "확인" }).click();

  await expect(panel.getByTestId("suggestion-outcome")).toContainText("이미 등록되어 있어 다시 등록하지 않았습니다");
  await expect(row).toHaveAttribute("data-status", "CONFIRMED");
});

test("쪽을 넘기지 못하면 보던 제안과 앞의 알림을 그대로 두고 까닭을 따로 알리며, 문서의 빈 쪽에서도 돌아갈 길이 있다", async ({ page }) => {
  await session(page, true, undefined, true);
  await suggestions(page, [suggestion("1", "PENDING"), suggestion("2", "PENDING"), suggestion("3", "PENDING")], 200, 2);
  await documents(page, []);
  const panel = await open(page);
  const rows = panel.getByRole("table", { name: "관계의 제안" }).locator("tbody tr");

  // 정한 결과의 알림이 보이는 채로 다음 쪽을 받지 못한다: 알림과 보던 쪽은 그대로이고 까닭이 따로 보인다.
  await panel.locator('tr[data-suggestion-id="1"]').getByRole("button", { name: "물리치기" }).click();
  await expect(panel.getByTestId("suggestion-outcome")).toContainText("물리쳤습니다");
  await page.route("**/api/v1/relation-suggestions?*offset=2*", (route) =>
    route.fulfill({ status: 500, contentType: "application/problem+json", json: { status: 500, code: "INTERNAL", detail: "지어낸 장애입니다." } }),
  );
  await panel.getByRole("button", { name: "다음 제안" }).click();
  await expect(panel.getByTestId("suggestions-turn-failed")).toContainText("지어낸 장애입니다");
  await expect(panel.getByTestId("suggestion-outcome")).toContainText("물리쳤습니다");
  await expect(rows).toHaveCount(2);
  await expect(panel.getByTestId("suggestions-range")).toHaveText("제안 3건 가운데 1~2번째");

  // 문서의 글: 다음 쪽으로 넘기는 사이 문서가 줄어 빈 쪽이 와도 없다고 말하지 않고 돌아갈 길을 준다.
  await panel.getByRole("radio", { name: "문서의 글" }).check();
  const inner = panel.getByRole("region", { name: "문서의 글에서 찾기" });
  await inner.getByLabel("문서 번호나 제목에서 찾기").fill("줄어든");
  await inner.getByRole("button", { name: "문서 찾기" }).click();
  await inner.getByRole("button", { name: "다음 문서" }).click();
  await expect(inner.getByTestId("suggestion-documents-past-end")).toContainText("이 자리에는 문서가 없습니다 (문서 2건)");
  await expect(inner.getByTestId("suggestion-documents-none")).toHaveCount(0);
  await inner.getByTestId("suggestion-documents-past-end").getByRole("button", { name: "이전 문서" }).click();
  await expect(inner.getByTestId("suggestion-documents-range")).toHaveText("문서 3건 가운데 1~2번째");
});
