import type { Page, Route } from "@playwright/test";
import { expect, test } from "./fixtures";

// 카드 M-08: 화면 "문서" (문서 통합의 기능 6-6. D7 10-1절, D2 AD-605).
//
// 문서 통합은 기본이 꺼짐이고 시험용 서버도 꺼진 채로 뜬다: 꺼져 있을 때의 것은 서버의 답 그대로 본다.
// 켜져 있을 때의 것은 서버의 답을 끼워 넣어 본다 (내 정보의 답의 documentsEnabled 와 문서의 주소들): 화면이 서버가 준
// 값을 그대로 보이는지, 무엇을 서버에 보내는지를 본다. 문서의 주소가 실제로 하는 일은 서버의 시험이 본다
// (DocumentsApiTests). 이름과 값은 모두 지어낸 것이다.

const PACK_ID = "e2e-actions";
const DOC = `${PACK_ID}|절차서|PR-01`;

function revision(revisionNo: string, status: string, validFrom: string, title = "지어낸 점검 절차서") {
  return {
    revisionNo,
    title,
    validFrom,
    status,
    storeKind: "VOLUME",
    sha256: "0".repeat(64),
    sizeBytes: 10,
    mediaType: "text/plain",
    fileName: `PR-01-${revisionNo}.txt`,
    registeredAt: "2026-02-01T00:00:00Z",
    registeredBy: "e2e-officer",
    confirmedAt: status === "CONFIRMED" ? "2026-02-02T00:00:00Z" : null,
    confirmedBy: status === "CONFIRMED" ? "e2e-officer" : null,
    editionId: status === "CONFIRMED" ? `${PACK_ID}|procedure-links|1` : null,
    extraction: "DONE",
    extractionReason: null,
    fragmentCount: 2,
    // 목록에서는 서버가 보지 않는다 (null). 상세의 답에서만 참·거짓이다.
    originalMissing: null as boolean | null,
  };
}

function document(documentNo: string, stale: boolean, linkCount: number, effective: boolean) {
  return {
    documentId: `${PACK_ID}|절차서|${documentNo}`,
    packId: PACK_ID,
    documentType: "절차서",
    documentNo,
    title: `지어낸 절차서 ${documentNo}`,
    effectiveRevision: effective ? revision("1", "CONFIRMED", "2026-02-01") : null,
    revisionCount: 2,
    linkCount,
    stale,
  };
}

const DETAIL = {
  asOf: "2026-03-15",
  document: document("PR-01", true, 1, true),
  // 개정 1 은 보관한 원문 파일이 없다.
  revisions: [
    { ...revision("1", "CONFIRMED", "2026-02-01"), originalMissing: true },
    { ...revision("2", "DRAFT", "2026-04-01", "고친 절차서"), originalMissing: false },
  ],
  links: [
    {
      entityId: `${PACK_ID}|의료사업|P-01`,
      entityType: "의료사업",
      entityKey: "P-01",
      method: "IDENTIFIER",
      fragmentSeq: 1,
      start: 3,
      end: 7,
      matchedText: "P-01",
      masked: false,
    },
  ],
  stale: true,
  staleReasonTotal: 1,
  staleReasons: [
    { changedOn: "2026-03-01", entityId: `${PACK_ID}|의료사업|P-01`, kind: "ATTRIBUTE", name: "연간목표인원", change: "STARTED" },
  ],
};

function links(statusOfSecond: string, entityOfSecond: string | null) {
  return {
    documentId: DOC,
    revisionNo: "2",
    revisionStatus: "DRAFT",
    links: [
      {
        proposalNo: 1,
        entityId: `${PACK_ID}|의료사업|P-01`,
        candidates: [],
        fragmentSeq: 1,
        start: 3,
        end: 7,
        matchedText: "P-01",
        masked: false,
        method: "IDENTIFIER",
        matchedAttribute: null,
        confidence: 1,
        modelName: null,
        status: "CONFIRMED",
        decidedAt: "2026-03-20T00:00:00Z",
        decidedBy: null,
        comment: null,
      },
      {
        proposalNo: 2,
        entityId: entityOfSecond,
        candidates: [`${PACK_ID}|의료사업|P-03`, `${PACK_ID}|의료사업|P-08`],
        fragmentSeq: 2,
        start: 0,
        end: 5,
        matchedText: null,
        masked: true,
        method: "NAME",
        matchedAttribute: "사업명",
        confidence: 1,
        modelName: null,
        status: statusOfSecond,
        decidedAt: null,
        decidedBy: statusOfSecond === "PROPOSED" ? null : "e2e-officer",
        comment: null,
      },
    ],
  };
}

// 문서 통합이 켜져 있는 것으로 내 정보의 답을 바꾼다. 권한을 주면 그것으로 바꾼다. model 이 참이면 모델 자리도 켜진 것으로 한다.
async function enabled(page: Page, permissions?: string[], model = false) {
  await page.route("**/api/v1/session", async (route) => {
    if (route.request().method() !== "GET") {
      return route.fallback();
    }
    const response = await route.fetch();
    const body = await response.json();
    await route.fulfill({ response, json: { ...body, documentsEnabled: true, documentModelEnabled: model, ...(permissions ? { permissions } : {}) },
    });
  });
}

type Calls = { list: URL[]; search: URL[]; details: URL[]; fragments: URL[]; decisions: unknown[]; confirmations: unknown[]; withdrawals: unknown[] };

// 문서의 주소들의 답을 끼워 넣고, 화면이 보낸 것을 모은다.
async function documents(page: Page, list: (url: URL) => { status?: number; json: unknown }) {
  const calls: Calls = { list: [], search: [], details: [], fragments: [], decisions: [], confirmations: [], withdrawals: [] };
  // 확정하거나 거둔 뒤에 서버가 답하는 그 개정의 상태.
  let second = "DRAFT";
  await page.route("**/api/v1/documents?*", async (route: Route) => {
    const url = new URL(route.request().url());
    calls.list.push(url);
    const answer = list(url);
    await route.fulfill({ status: answer.status ?? 200, json: answer.json });
  });
  const detail = () => ({ ...DETAIL, revisions: [DETAIL.revisions[0], { ...DETAIL.revisions[1], status: second }] });
  await page.route("**/api/v1/document?*", (route) => {
    calls.details.push(new URL(route.request().url()));
    return route.fulfill({ json: detail() });
  });
  await page.route("**/api/v1/document-links?*", (route) =>
    route.fulfill({ json: { ...links("PROPOSED", null), revisionStatus: second } }),
  );
  await page.route("**/api/v1/document-revision-withdrawals", async (route) => {
    calls.withdrawals.push(route.request().postDataJSON());
    second = "WITHDRAWN";
    await route.fulfill({ json: detail() });
  });
  await page.route("**/api/v1/document-fragments?*", (route) => {
    const url = new URL(route.request().url());
    calls.fragments.push(url);
    return route.fulfill({
      json: {
        documentId: DOC,
        revisionNo: "2",
        total: 45,
        offset: Number(url.searchParams.get("offset")),
        limit: 20,
        fragments: [
          { seq: 1, kind: "TEXT", pageNo: null, locator: "줄 1", text: "사업 P-01 을 다룬다", masked: false },
          { seq: 2, kind: "TEXT", pageNo: 3, locator: "줄 4", text: null, masked: true },
        ],
      },
    });
  });
  await page.route("**/api/v1/document-link-decisions", async (route) => {
    const body = route.request().postDataJSON() as { decision: string; entityId?: string };
    calls.decisions.push(body);
    await route.fulfill({ json: links(body.decision === "CONFIRM" ? "CONFIRMED" : "REJECTED", body.entityId ?? null) });
  });
  await page.route("**/api/v1/document-revision-confirmations", async (route) => {
    calls.confirmations.push(route.request().postDataJSON());
    second = "CONFIRMED";
    await route.fulfill({
      json: {
        asOf: "2026-04-01",
        document: DETAIL.document,
        revisions: DETAIL.revisions,
        editionId: `${PACK_ID}|procedure-links|2`,
        editionCreated: true,
        changeCount: 3,
        noticeCount: 0,
      },
    });
  });
  await page.route("**/api/v1/document-search?*", async (route) => {
    const url = new URL(route.request().url());
    calls.search.push(url);
    if (url.searchParams.get("mode") === "semantic") {
      // 뜻으로 찾기의 답: 가까운 차례, 가까움의 수, 견주지 못한 조각의 수. 맞은 자리는 없다.
      const hit = (documentNo: string, fragmentSeq: number, snippet: string, score: number) => ({
        documentId: `${PACK_ID}|절차서|${documentNo}`,
        documentType: "절차서",
        documentNo,
        title: "지어낸 절차서",
        revisionNo: "1",
        fragmentSeq,
        kind: "TEXT",
        pageNo: null,
        locator: `줄 ${fragmentSeq}`,
        snippet,
        snippetStart: 0,
        matchStart: 0,
        matchEnd: 0,
        score,
      });
      return route.fulfill({
        json: {
          packId: PACK_ID,
          asOf: "2026-03-15",
          q: url.searchParams.get("q"),
          mode: "semantic",
          modelName: "지어낸-임베딩",
          total: 41,
          notEmbeddedCount: 7,
          offset: Number(url.searchParams.get("offset")),
          limit: 20,
          hits: [hit("PR-02", 3, "현장을 돌아보는 일을 다룬다", 0.912345), hit("PR-01", 1, "둘째로 가까운 글", 0.5)],
        },
      });
    }
    await route.fulfill({
      json: {
        packId: PACK_ID,
        asOf: "2026-03-15",
        q: url.searchParams.get("q"),
        mode: "text",
        modelName: null,
        notEmbeddedCount: null,
        total: 1,
        offset: 0,
        limit: 20,
        hits: [
          {
            documentId: DOC,
            documentType: "절차서",
            documentNo: "PR-01",
            title: "지어낸 점검 절차서",
            revisionNo: "1",
            fragmentSeq: 2,
            kind: "TEXT",
            pageNo: 3,
            locator: "줄 4",
            snippet: "앞의 글 점검 뒤의 글",
            snippetStart: 40,
            matchStart: 45,
            matchEnd: 47,
            score: null,
          },
        ],
      },
    });
  });
  return calls;
}

function listOf(documents: unknown[], total = documents.length, offset = 0) {
  return { json: { packId: PACK_ID, asOf: "2026-03-15", total, offset, limit: 20, documents } };
}

async function menu(page: Page) {
  return page.getByRole("navigation").getByRole("link").allInnerTexts();
}

test("문서 통합이 꺼져 있으면 (기본) 메뉴에 문서가 없고, 주소로 열면 꺼져 있다고 알리며 서버를 부르지 않는다", async ({ page }) => {
  let called = false;
  await page.route("**/api/v1/documents?*", (route) => {
    called = true;
    return route.fallback();
  });
  await page.goto("/dashboard");
  await expect(page.getByRole("navigation").getByRole("link", { name: "대시보드" })).toBeVisible();
  await expect(page.getByRole("navigation").getByRole("link", { name: "문서", exact: true })).toHaveCount(0);
  expect(await menu(page)).toContain("데이터 계약");

  await page.goto("/documents");
  await expect(page.getByTestId("documents-disabled")).toContainText("문서 통합을 쓰도록 설정되어 있지 않습니다");
  await expect(page.getByLabel("Pack")).toHaveCount(0);
  expect(called).toBe(false);
});

test("켜져 있으면 메뉴에 문서가 있고, 목록은 서버가 준 조회 시점과 차례와 낡았는가를 그대로 보인다", async ({ page }) => {
  await enabled(page);
  const calls = await documents(page, () => listOf([document("PR-01", true, 1, true), document("PR-02", false, 0, false)], 25));
  await page.goto("/dashboard");
  await page.getByRole("navigation").getByRole("link", { name: "문서" }).click();
  await expect(page.getByRole("heading", { name: "문서", level: 1 })).toBeVisible();
  await page.getByLabel("Pack").selectOption(PACK_ID);

  // 조회 시점은 비워 보냈고 (화면은 오늘을 정하지 않는다) 서버가 답한 날짜를 보인다.
  await expect(page.getByTestId("documents-as-of-answer")).toContainText("2026-03-15");
  expect(calls.list.at(-1)!.searchParams.get("asOf")).toBeNull();
  const rows = page.getByRole("table", { name: "문서" }).locator("tbody tr");
  await expect(rows).toHaveCount(2);
  await expect(rows.nth(0)).toHaveAttribute("data-stale", "true");
  await expect(rows.nth(0).getByTestId("document-stale")).toHaveText("낡음");
  await expect(rows.nth(0).getByTestId("document-link-count")).toHaveText("1");
  await expect(rows.nth(0).getByTestId("document-effective")).toContainText("1 (2026-02-01 부터)");
  await expect(rows.nth(1).getByTestId("document-effective")).toContainText("없음");
  await expect(rows.nth(1).getByTestId("document-stale")).toHaveText("");
  // 전체 수는 서버가 준 것이다.
  await expect(page.getByTestId("pager-position").first()).toContainText("전체 25건 가운데 1~2번째");

  // 거르는 값은 서버에 그대로 보낸다: 조회 시점, 찾을 글자, 낡은 것만.
  await page.getByLabel("조회 시점").fill("2026-03-01");
  await page.getByLabel("번호와 제목에서 찾기").fill(" 점검 ");
  await page.getByLabel("낡은 문서만").check();
  await page.getByRole("button", { name: "보기", exact: true }).click();
  await expect.poll(() => calls.list.at(-1)!.searchParams.get("stale")).toBe("true");
  expect(calls.list.at(-1)!.searchParams.get("asOf")).toBe("2026-03-01");
  expect(calls.list.at(-1)!.searchParams.get("q")).toBe("점검");
  expect(calls.list.at(-1)!.searchParams.get("offset")).toBe("0");
  // 칸에 적다 만 값으로 쪽을 넘기지 않는다: "보기"로 적용한 조건 그대로 다음 쪽을 받는다.
  await page.getByLabel("조회 시점").fill("2025-01-01");
  await page.getByLabel("번호와 제목에서 찾기").fill("다른 글자");
  await page.getByLabel("낡은 문서만").uncheck();
  await page.getByTestId("pager").first().getByRole("button", { name: "다음" }).click();
  await expect.poll(() => calls.list.at(-1)!.searchParams.get("offset")).toBe("20");
  expect(calls.list.at(-1)!.searchParams.get("asOf")).toBe("2026-03-01");
  expect(calls.list.at(-1)!.searchParams.get("q")).toBe("점검");
  expect(calls.list.at(-1)!.searchParams.get("stale")).toBe("true");
  // 조회 시점의 칸은 서버가 받는 범위만 받는다.
  await expect(page.getByLabel("조회 시점")).toHaveAttribute("min", "0001-01-01");
  await expect(page.getByLabel("조회 시점")).toHaveAttribute("max", "9999-12-31");
});

test("문서를 열면 낡았다는 근거와 가리키는 개체와 개정이 보이고, 초안의 연결을 확인하고 개정을 확정한다", async ({ page }) => {
  await enabled(page);
  const calls = await documents(page, () => listOf([document("PR-01", true, 1, true)]));
  await page.goto("/documents");
  await page.getByLabel("Pack").selectOption(PACK_ID);
  await page.getByRole("button", { name: "PR-01 열기" }).click();

  const detail = page.getByRole("region", { name: "문서의 상세" });
  await expect(detail.getByTestId("detail-head")).toContainText("PR-01");
  await expect(detail.getByTestId("detail-stale")).toContainText("낡음");
  await expect(detail.getByTestId("detail-stale")).toContainText("근거 1건");
  const reason = detail.getByRole("table", { name: "낡았다는 근거" }).locator("tbody tr");
  await expect(reason).toContainText(["2026-03-01"]);
  await expect(reason).toContainText(["속성 연간목표인원"]);
  await expect(reason).toContainText(["그 날부터 유효"]);
  await expect(detail.getByRole("table", { name: "가리키는 개체" }).locator("tbody tr")).toContainText(["의료사업 P-01"]);
  const revisions = detail.getByRole("table", { name: "개정" }).locator("tbody tr");
  await expect(revisions).toHaveCount(2);
  await expect(revisions.nth(0)).toContainText("확정");
  await expect(revisions.nth(0)).toContainText(`${PACK_ID}|procedure-links|1`);
  await expect(revisions.nth(1)).toContainText("초안");
  // 보관한 원문 파일이 없는 개정에는 서버가 준 대로 "원문 없음"을 보인다. 있는 개정에는 없다.
  await expect(revisions.nth(0).getByTestId("original-missing")).toHaveText("원문 없음");
  await expect(revisions.nth(1).getByTestId("original-missing")).toHaveCount(0);
  await expect(revisions.nth(1)).toContainText("고친 절차서");
  // 확정한 개정에는 확정과 거두기의 단추가 없다.
  await expect(revisions.nth(0).getByRole("button", { name: /확정|거두기/ })).toHaveCount(0);

  // 상세는 목록이 답한 조회 시점으로 본다. 낡았다는 표시는 오류가 아니다.
  expect(calls.details.at(-1)!.searchParams.get("asOf")).toBe("2026-03-15");
  await expect(detail.getByRole("alert")).toHaveCount(0);
  // 원문을 받지 못하면 서버가 준 까닭을 보인다 (가린 값 보기 권한이 없을 때).
  await page.route("**/api/v1/document-file?*", (route) =>
    route.fulfill({
      status: 403,
      json: {
        type: "about:blank",
        title: "권한 없음",
        status: 403,
        code: "SENSITIVE_READ_REQUIRED",
        detail: "이 문서의 원문은 가린 값 보기 권한이 있어야 받습니다.",
      },
    }),
  );
  await revisions.nth(1).getByRole("button", { name: "PR-01-2.txt 내려받기" }).click();
  await expect(detail.getByRole("alert")).toContainText("가린 값 보기 권한이 있어야 받습니다");

  // 초안의 연결: 같은 값의 개체가 여럿인 제안은 고른 뒤에 확인한다. 가린 글은 가렸다고 보인다.
  await revisions.nth(1).getByRole("button", { name: "개정 2 의 연결과 글" }).click();
  const linkRows = detail.getByRole("table", { name: "연결" }).locator("tbody tr");
  await expect(linkRows).toHaveCount(2);
  // 모델 자리가 꺼져 있으면 (기본) 모델에게 청하는 단추가 없다.
  await expect(detail.getByTestId("links-suggest")).toHaveCount(0);
  await expect(linkRows.nth(0)).toContainText("식별자의 일치");
  await expect(linkRows.nth(1)).toContainText("이름의 일치 (사업명)");
  await expect(linkRows.nth(1).getByTestId("masked-value")).toBeVisible();
  const confirmSecond = linkRows.nth(1).getByRole("button", { name: "제안 2 확인" });
  await expect(confirmSecond).toBeDisabled();
  await linkRows.nth(1).getByLabel("제안 2 의 개체 고르기").selectOption(`${PACK_ID}|의료사업|P-08`);
  await confirmSecond.click();
  await expect(detail.getByTestId("links-outcome")).toContainText("제안 2 을(를) 확인했습니다");
  expect(calls.decisions).toEqual([
    { documentId: DOC, revisionNo: "2", proposalNo: 2, decision: "CONFIRM", entityId: `${PACK_ID}|의료사업|P-08` },
  ]);
  // 서버가 답한 연결로 다시 보인다.
  await expect(linkRows.nth(1)).toHaveAttribute("data-status", "CONFIRMED");
  await expect(linkRows.nth(1)).toContainText(`${PACK_ID}|의료사업|P-08`);
  // 손으로 더한다.
  await detail.getByLabel("손으로 더할 개체의 식별자").fill(` ${PACK_ID}|의료사업|P-02 `);
  await detail.getByRole("button", { name: "연결 더하기" }).click();
  await expect.poll(() => calls.decisions.length).toBe(2);
  expect(calls.decisions[1]).toEqual({ documentId: DOC, revisionNo: "2", decision: "CONFIRM", entityId: `${PACK_ID}|의료사업|P-02` });
  // 조각의 글: 가린 조각은 가렸다고 보인다.
  const fragments = detail.getByRole("list", { name: "조각" }).getByRole("listitem");
  await expect(fragments.nth(0)).toContainText("사업 P-01 을 다룬다");
  await expect(fragments.nth(1)).toContainText("3쪽 줄 4");
  await expect(fragments.nth(1).getByTestId("masked-value")).toBeVisible();
  // 조각의 쪽을 넘기면 서버가 준 자리부터 받는다.
  await detail.getByTestId("pager").getByRole("button", { name: "다음" }).click();
  await expect.poll(() => calls.fragments.at(-1)!.searchParams.get("offset")).toBe("20");
  // 물리친다.
  await linkRows.nth(0).getByRole("button", { name: "제안 1 물리침" }).click();
  await expect.poll(() => calls.decisions.length).toBe(3);
  expect(calls.decisions[2]).toEqual({ documentId: DOC, revisionNo: "2", proposalNo: 1, decision: "REJECT" });

  // 개정을 확정한다: 서버가 답한 판과 변동의 수를 보인다.
  await revisions.nth(1).getByRole("button", { name: "개정 2 확정" }).click();
  await expect(detail.getByTestId("detail-outcome")).toContainText(`판 ${PACK_ID}|procedure-links|2`);
  await expect(detail.getByTestId("detail-outcome")).toContainText("변동은 3건");
  expect(calls.confirmations).toEqual([{ documentId: DOC, revisionNo: "2" }]);
  // 확정한 뒤에는 서버가 답한 상태로 다시 보인다: 그 개정에 확정과 거두기의 단추가 없고, 열어 둔 연결의 칸에도 고치는
  // 단추가 남지 않는다.
  await expect(revisions.nth(1)).toHaveAttribute("data-status", "CONFIRMED");
  await expect(revisions.nth(1).getByRole("button", { name: /확정|거두기/ })).toHaveCount(0);
  await expect(detail.getByRole("table", { name: "연결" }).locator("tbody tr")).toHaveCount(2);
  await expect(detail.getByRole("button", { name: /제안 \d 확인|제안 \d 물리침|연결 더하기/ })).toHaveCount(0);
  await expect(detail.getByText("이 개정은 초안이 아니어서 연결을 고치지 못합니다.")).toBeVisible();
});

test("모델 자리가 켜져 있으면 초안의 개정에서 모델에게 연결을 제안받고, 서버가 센 수와 모델의 이름과 신뢰도를 그대로 보인다", async ({ page }) => {
  await enabled(page, undefined, true);
  await documents(page, () => listOf([document("PR-01", true, 1, true)]));
  const asked: unknown[] = [];
  let fail = true;
  await page.route("**/api/v1/document-link-suggestions", async (route) => {
    asked.push(route.request().postDataJSON());
    if (fail) {
      // 처음에는 모델이 답하지 않는다: 서버가 준 까닭을 그대로 보인다.
      fail = false;
      return route.fulfill({
        status: 502,
        json: { status: 502, title: "모델이 답하지 않음", code: "DOCUMENT_MODEL_UNAVAILABLE", detail: "모델이 답하지 않았습니다. 아무것도 바뀌지 않았습니다." },
      });
    }
    const base = links("PROPOSED", null);
    return route.fulfill({
      json: {
        ...base,
        modelName: "지어낸-모델",
        requestCount: 2,
        acceptedCount: 1,
        discardedUnknownEntity: 1,
        discardedMissingEvidence: 0,
        discardedExisting: 2,
        discardedMalformed: 0,
        links: [
          ...base.links,
          {
            ...base.links[0],
            proposalNo: 3,
            entityId: `${PACK_ID}|의료사업|P-05`,
            fragmentSeq: 2,
            start: 0,
            end: 8,
            matchedText: "검진을 돕는 일",
            method: "MODEL",
            confidence: 0.813,
            modelName: "지어낸-모델",
            status: "PROPOSED",
            decidedAt: null,
          },
        ],
      },
    });
  });
  await page.goto("/documents");
  await page.getByLabel("Pack").selectOption(PACK_ID);
  await page.getByRole("button", { name: "PR-01 열기" }).click();
  await page.getByRole("button", { name: "개정 2 의 연결과 글" }).click();
  const section = page.getByRole("region", { name: "개정 2 의 연결" });
  const button = section.getByRole("button", { name: "모델에게 연결 제안 받기" });
  await expect(button).toBeVisible();
  await expect(section).toContainText("AI 모델에 보냅니다");

  await button.click();
  await expect(section.getByRole("alert")).toContainText("모델이 답하지 않았습니다");
  await expect(section.locator("tbody tr[data-proposal-no]")).toHaveCount(2);

  await button.click();
  expect(asked).toEqual([
    { documentId: DOC, revisionNo: "2" },
    { documentId: DOC, revisionNo: "2" },
  ]);
  // 수는 서버가 센 것이다. 0 인 까닭은 적지 않는다.
  const outcome = section.getByTestId("links-outcome");
  await expect(outcome).toContainText("모델 지어낸-모델 에게 2번 물어 제안 1개를 받았습니다");
  await expect(outcome).toContainText("이미 있는 개체 2, 후보에 없는 개체 1.");
  await expect(outcome).not.toContainText("글에 없는 근거");
  await expect(outcome).toContainText("확인하기 전에는 확정되지 않습니다");
  const row = section.locator('tbody tr[data-proposal-no="3"]');
  await expect(row).toHaveAttribute("data-status", "PROPOSED");
  await expect(row).toContainText("모델의 제안");
  await expect(row.getByTestId("link-model")).toHaveText("(모델 지어낸-모델, 신뢰도 0.813)");
  await expect(row).toContainText("조각 2: 검진을 돕는 일");
  await expect(row).toContainText("확인을 기다림");
  // 모델의 제안도 사람이 확인하거나 물리친다.
  await expect(row.getByRole("button", { name: "제안 3 확인" })).toBeVisible();
  await expect(row.getByRole("button", { name: "제안 3 물리침" })).toBeVisible();
});

test("초안인 개정을 거두면 서버가 답한 상태로 다시 보인다", async ({ page }) => {
  await enabled(page);
  const calls = await documents(page, () => listOf([document("PR-01", true, 1, true)]));
  await page.goto("/documents");
  await page.getByLabel("Pack").selectOption(PACK_ID);
  await page.getByRole("button", { name: "PR-01 열기" }).click();
  const detail = page.getByRole("region", { name: "문서의 상세" });
  const revisions = detail.getByRole("table", { name: "개정" }).locator("tbody tr");
  const listed = calls.list.length;
  await revisions.nth(1).getByRole("button", { name: "개정 2 거두기" }).click();
  await expect(detail.getByTestId("detail-outcome")).toContainText("개정 2 을(를) 거뒀습니다");
  expect(calls.withdrawals).toEqual([{ documentId: DOC, revisionNo: "2" }]);
  await expect(revisions.nth(1)).toHaveAttribute("data-status", "WITHDRAWN");
  await expect(revisions.nth(1)).toContainText("거둠");
  // 목록도 다시 읽는다.
  await expect.poll(() => calls.list.length).toBeGreaterThan(listed);
});

test("글에서 찾으면 서버가 준 앞뒤 글과 맞은 자리를 보이고, 찾은 문서를 연다", async ({ page }) => {
  await enabled(page);
  const calls = await documents(page, () => listOf([document("PR-01", false, 1, true)]));
  await page.goto("/documents");
  await page.getByLabel("Pack").selectOption(PACK_ID);
  await expect(page.getByRole("button", { name: "글에서 찾기" })).toBeDisabled();
  // 모델 자리가 꺼져 있으면 (기본) 찾는 방식을 고르는 칸과 벡터를 만드는 단추가 없다.
  await expect(page.getByLabel("찾는 방식")).toHaveCount(0);
  await expect(page.getByTestId("documents-embed")).toHaveCount(0);
  await page.getByLabel("찾을 글자").fill("점검");
  await page.getByRole("button", { name: "글에서 찾기" }).click();

  const found = page.getByRole("region", { name: "찾은 글" });
  const hit = found.getByRole("list", { name: "맞은 조각" }).getByRole("listitem");
  await expect(hit).toHaveCount(1);
  await expect(hit.getByTestId("search-score")).toHaveCount(0);
  expect(calls.search.at(-1)!.searchParams.has("mode")).toBe(false);
  await expect(hit).toContainText("개정 1, 3쪽 줄 4");
  // 맞은 자리 (조각의 글의 45~47)는 앞뒤 글 (40 부터)의 5~7 이다: 그 글자를 굵게 보인다.
  await expect(hit.getByTestId("search-snippet").locator("mark")).toHaveText("점검");
  await expect(hit.getByTestId("search-snippet")).toHaveText("…앞의 글 점검 뒤의 글");
  expect(calls.search.at(-1)!.searchParams.get("q")).toBe("점검");
  expect(calls.search.at(-1)!.searchParams.get("packId")).toBe(PACK_ID);
  // 목록이 답한 조회 시점으로 찾고, 찾은 글에도 그 날짜를 보인다.
  expect(calls.search.at(-1)!.searchParams.get("asOf")).toBe("2026-03-15");
  await expect(found.getByTestId("search-as-of")).toContainText("2026-03-15");
  await hit.getByRole("button", { name: "PR-01 지어낸 점검 절차서" }).click();
  await expect(page.getByRole("region", { name: "문서의 상세" }).getByTestId("detail-head")).toContainText("PR-01");
});

test("모델 자리가 켜져 있으면 뜻으로 찾아 서버가 준 가까운 차례와 가까움을 그대로 보이고, 벡터를 만든다", async ({ page }) => {
  await enabled(page, undefined, true);
  const calls = await documents(page, () => listOf([document("PR-01", false, 1, true)]));
  const embedded: unknown[] = [];
  let remaining = 300;
  await page.route("**/api/v1/document-embeddings", async (route) => {
    embedded.push(route.request().postDataJSON());
    remaining = Math.max(0, remaining - 256);
    await route.fulfill({
      json: { packId: PACK_ID, modelName: "지어낸-임베딩", embeddedCount: remaining === 0 ? 44 : 256, remainingCount: remaining, dimensions: 4 },
    });
  });
  await page.goto("/documents");
  await page.getByLabel("Pack").selectOption(PACK_ID);

  // 벡터 만들기: 서버가 센 만든 수와 남은 수를 그대로 알린다.
  const embed = page.getByRole("button", { name: "벡터 만들기" });
  await embed.click();
  await expect(page.getByTestId("documents-embed-outcome")).toHaveText(
    "모델 지어낸-임베딩 (으)로 조각 256개의 벡터를 만들었습니다. 아직 44개가 남았습니다: 한 번 더 누르세요.",
  );
  await embed.click();
  await expect(page.getByTestId("documents-embed-outcome")).toHaveText(
    "모델 지어낸-임베딩 (으)로 조각 44개의 벡터를 만들었습니다. 남은 조각이 없습니다.",
  );
  expect(embedded).toEqual([{ packId: PACK_ID }, { packId: PACK_ID }]);

  // 뜻으로 찾기: 서버가 준 차례 그대로다 (화면이 가까움으로 다시 줄 세우지 않는다).
  await page.getByLabel("찾는 방식").selectOption("semantic");
  await page.getByLabel("찾을 글자").fill("순회 점검");
  await page.getByRole("button", { name: "글에서 찾기" }).click();
  const found = page.getByRole("region", { name: "찾은 글" });
  const hits = found.getByRole("list", { name: "맞은 조각" }).getByRole("listitem");
  await expect(hits).toHaveCount(2);
  expect(calls.search.at(-1)!.searchParams.get("mode")).toBe("semantic");
  expect(calls.search.at(-1)!.searchParams.get("asOf")).toBe("2026-03-15");
  await expect(found.getByTestId("search-as-of")).toContainText("모델 지어낸-임베딩 의 벡터로 견줘, 뜻이 가까운 차례입니다");
  await expect(found.getByTestId("search-not-embedded")).toContainText("견주지 못한 조각이 7개");
  await expect(hits.nth(0)).toContainText("PR-02");
  await expect(hits.nth(0).getByTestId("search-score")).toHaveText("가까움 0.912345");
  await expect(hits.nth(0).getByTestId("search-snippet")).toHaveText("현장을 돌아보는 일을 다룬다");
  // 맞은 글자가 없다: 굵게 보이는 자리가 없다.
  await expect(hits.nth(0).getByTestId("search-snippet").locator("mark")).toHaveCount(0);
  await expect(hits.nth(1)).toContainText("PR-01");
  await expect(hits.nth(1).getByTestId("search-score")).toHaveText("가까움 0.5");
  // 다음 쪽도 뜻으로 찾는다 (칸의 방식을 그 사이에 바꿔도 그 결과를 찾은 방식으로 옮긴다).
  await page.getByLabel("찾는 방식").selectOption("text");
  await page.getByLabel("찾을 글자").fill("고쳐 적은 글");
  await found.getByRole("button", { name: "다음" }).click();
  await expect.poll(() => calls.search.at(-1)!.searchParams.get("offset")).toBe("20");
  expect(calls.search.at(-1)!.searchParams.get("mode")).toBe("semantic");
  expect(calls.search.at(-1)!.searchParams.get("q")).toBe("순회 점검");
});

test("판 올리기 권한이 없으면 올리는 칸과 확정의 단추가 없고 까닭을 알리며, 목록과 글은 그대로 본다", async ({ page }) => {
  await enabled(page, ["READ"]);
  await documents(page, () => listOf([document("PR-01", true, 1, true)]));
  await page.goto("/documents");
  await page.getByLabel("Pack").selectOption(PACK_ID);
  await expect(page.getByTestId("documents-read-only")).toContainText("판 올리기 권한");
  await expect(page.getByRole("region", { name: "문서 올리기" })).toHaveCount(0);
  await page.getByRole("button", { name: "PR-01 열기" }).click();
  const detail = page.getByRole("region", { name: "문서의 상세" });
  await expect(detail.getByRole("table", { name: "개정" }).locator("tbody tr")).toHaveCount(2);
  await expect(detail.getByRole("button", { name: /확정|거두기/ })).toHaveCount(0);
  await detail.getByRole("button", { name: "개정 2 의 연결과 글" }).click();
  await expect(detail.getByRole("table", { name: "연결" }).locator("tbody tr")).toHaveCount(2);
  await expect(detail.getByRole("button", { name: /확인|물리침|연결 더하기/ })).toHaveCount(0);
});

test("판 올리기 권한이 있으면 문서를 올리는 칸이 있고, 다 채워야 올릴 수 있다", async ({ page }) => {
  await enabled(page);
  await documents(page, () => listOf([]));
  let uploaded: string | null = null;
  let sent = "";
  await page.route("**/api/v1/documents", async (route) => {
    if (route.request().method() !== "POST") {
      return route.fallback();
    }
    uploaded = route.request().headers()["content-type"] ?? "";
    sent = route.request().postDataBuffer()?.toString("utf-8") ?? "";
    await route.fulfill({ status: 201, json: DETAIL });
  });
  await page.goto("/documents");
  await page.getByLabel("Pack").selectOption(PACK_ID);
  // 결과가 없으면 없다고 말한다.
  await expect(page.getByTestId("documents-none")).toHaveText("맞는 문서가 없습니다.");
  const upload = page.getByRole("region", { name: "문서 올리기" });
  const send = upload.getByRole("button", { name: "문서 올리기" });
  await expect(send).toBeDisabled();
  await upload.getByLabel("문서 유형").fill("절차서");
  await upload.getByLabel("문서 번호").fill(" PR-01 ");
  await upload.getByLabel("제목").fill("지어낸 점검 절차서");
  await upload.getByLabel("개정 번호").fill("1");
  await upload.getByLabel("유효 시작일").fill("2026-02-01");
  await expect(send).toBeDisabled();
  await upload.getByLabel("원문").setInputFiles({ name: "PR-01.txt", mimeType: "text/plain", buffer: Buffer.from("지어낸 글") });
  await send.click();
  await expect(upload.getByTestId("upload-done")).toBeVisible();
  // 파일은 여러 조각의 요청 (multipart)으로 보낸다. 올린 문서의 상세가 열린다.
  expect(uploaded).toContain("multipart/form-data");
  // 적은 값이 그 이름으로 실린다. 앞뒤 빈칸은 뗀다.
  for (const [name, value] of [
    ["packId", PACK_ID],
    ["documentType", "절차서"],
    ["documentNo", "PR-01"],
    ["title", "지어낸 점검 절차서"],
    ["revisionNo", "1"],
    ["validFrom", "2026-02-01"],
  ]) {
    expect(sent).toContain(`name="${name}"\r\n\r\n${value}\r\n`);
  }
  expect(sent).toContain('filename="PR-01.txt"');
  expect(sent).toContain("지어낸 글");
  // 올린 뒤에는 개정 번호와 날짜와 파일을 비운다: 그대로 한 번 더 누를 수 없다.
  await expect(upload.getByLabel("개정 번호")).toHaveValue("");
  await expect(send).toBeDisabled();
  await expect(page.getByRole("region", { name: "문서의 상세" }).getByTestId("detail-head")).toContainText("PR-01");
});

test("서버가 거부하면 그 까닭을 보이고, 꺼진 서버에 물으면 꺼져 있다는 답을 그대로 보인다", async ({ page }) => {
  await enabled(page);
  await documents(page, () => ({
    status: 404,
    json: {
      type: "about:blank",
      title: "찾을 수 없음",
      status: 404,
      code: "DOCUMENTS_DISABLED",
      detail: "이 서버는 문서 통합을 쓰도록 설정되어 있지 않습니다. 쓰려면 서버를 운영하는 사람이 설치 설정에서 켜야 합니다.",
    },
  }));
  await page.goto("/documents");
  await page.getByLabel("Pack").selectOption(PACK_ID);
  await expect(page.getByRole("alert")).toContainText("문서 통합을 쓰도록 설정되어 있지 않습니다");
  await expect(page.getByRole("table", { name: "문서" })).toHaveCount(0);
});

test("서버에 닿지 못하면 그렇다고 알리고 화면이 비지 않는다", async ({ page }) => {
  await enabled(page);
  await page.route("**/api/v1/documents?*", (route) => route.abort());
  await page.goto("/documents");
  await page.getByLabel("Pack").selectOption(PACK_ID);
  await expect(page.getByRole("alert")).toContainText("서버에 연결하지 못했습니다");
  await expect(page.getByLabel("Pack")).toBeVisible();
});

test("백업 화면은 문서 통합을 켠 설치에서만 원문의 묶음을 함께 만든다고 알린다", async ({ page }) => {
  // 꺼져 있으면 (기본) 백업 화면은 지금과 같다.
  await page.goto("/backups");
  await expect(page.getByRole("heading", { name: "백업", level: 1 })).toBeVisible();
  await expect(page.getByTestId("backups-documents-note")).toHaveCount(0);

  await enabled(page);
  await page.goto("/backups");
  await expect(page.getByTestId("backups-documents-note")).toContainText("문서의 원문을 묶은 파일을 백업 폴더에 함께 만듭니다");
  await expect(page.getByTestId("backups-documents-note")).toContainText("내려받기와 올리기에 들어 있지 않습니다");
});
