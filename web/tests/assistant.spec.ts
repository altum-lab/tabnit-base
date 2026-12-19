import type { Page } from "@playwright/test";
import { E2E_OTHER_USER, apiAs, expect, login, test } from "./fixtures";

// N-03 수용 기준 (D2 AD-618, AD-622, AD-623): AI 도우미의 칸.
//
// 화면 시험의 서버는 AI 도우미를 켜지 않았다 (기본): 꺼져 있을 때 단추가 없는 것은 서버의 실제 답으로 본다. 켜져 있을 때의
// 것은 내 정보의 답과 AI 도우미의 답을 지어낸 것으로 바꿔 본다 (실제 모델을 부르지 않는다). 서버가 모델에 무엇을 건네고
// 무엇을 읽는지는 서버의 시험 (AssistantApiTests)이 본다. 여기서는 화면이 무엇을 보내고 답을 어떻게 그리는지만 본다.

const PACK = "e2e-actions";

async function enabled(page: Page) {
  await page.route("**/api/v1/session", async (route) => {
    if (route.request().method() !== "GET") {
      return route.fallback();
    }
    const response = await route.fetch();
    await route.fulfill({ response, json: { ...(await response.json()), assistantEnabled: true } });
  });
}

function lines(...events: unknown[]) {
  return events.map((event) => JSON.stringify(event)).join("\n") + "\n";
}

test("AI 도우미를 켜지 않은 서버에서는 (기본) 단추와 칸이 없다", async ({ context, page }) => {
  await login(context);
  await page.goto(`/actions?packId=${PACK}`);
  await expect(page.getByRole("heading", { name: "조치", exact: true })).toBeVisible();
  await expect(page.getByTestId("assistant-toggle")).toHaveCount(0);
  await expect(page.getByTestId("assistant")).toHaveCount(0);
});

test("조치 화면에서 물음의 보기를 누르면 화면과 Pack 과 열어 둔 조치를 보내고, 읽는 중과 답과 읽은 것을 서버가 준 그대로 보인다", async ({ context, page }) => {
  await enabled(page);
  const sent: Record<string, unknown>[] = [];
  await page.route("**/api/v1/assistant-answers", async (route) => {
    sent.push(route.request().postDataJSON());
    if (sent.length === 2) {
      // 둘째 물음: 모델이 답하지 않았다. 마지막 줄로 까닭이 온다.
      return route.fulfill({
        contentType: "application/x-ndjson",
        body: lines({ type: "reading", tool: "list_actions", label: "조치의 목록을 읽는 중" }, { type: "failed", code: "ASSISTANT_MODEL_UNAVAILABLE", message: "모델이 답하지 않았습니다 (지어낸 문구)." }),
      });
    }
    await route.fulfill({
      contentType: "application/x-ndjson",
      body: lines(
        { type: "reading", tool: "get_action", label: "조치를 읽는 중" },
        { type: "reading", tool: "get_rule", label: "규칙을 읽는 중" },
        {
          type: "answer",
          facts: [
            {
              kind: "action",
              id: "지어낸-조치",
              packId: PACK,
              title: "조치: 지어낸 할 일",
              refused: false,
              fields: [
                { label: "기한", value: "2026-03-08" },
                { label: "우선순위", value: "1" },
              ],
              lines: ["이력 1: PENDING → ON_HOLD"],
            },
            { kind: "rule", id: "0001", packId: PACK, title: "규칙", refused: true, fields: [], lines: [] },
          ],
          text: "지어낸 설명의 글입니다.\n둘째 줄입니다.",
          textWithheld: false,
          followUps: ["이어서 물을 것 하나"],
          basis: { packId: PACK, packVersion: "9.9.9", asOf: null },
          cutShort: true,
          modelName: "지어낸-모델",
          notice: null,
        },
      ),
    });
  });
  await login(context);
  await page.goto(`/actions?packId=${PACK}`);

  // 근거와 이력을 연 조치가 "이 조치"다.
  const row = page.locator("tr[data-action-id]").first();
  const actionId = await row.getAttribute("data-action-id");
  await row.getByRole("button", { name: "근거와 이력 보기" }).click();
  await page.getByTestId("assistant-toggle").click();
  const panel = page.getByTestId("assistant");
  await expect(panel.getByRole("heading", { name: "AI 도우미" })).toBeVisible();
  await expect(panel).toContainText("자료는 데이터베이스와 사용 설명서에서 읽은 그대로이고, 설명은 AI 의 글입니다.");
  await expect(panel.getByTestId("assistant-context")).toContainText(`조치 화면 · Pack ${PACK} · 열어 둔 조치 ${actionId}`);
  // 본문은 그대로 있다: 칸은 옆에 선다.
  await expect(row).toBeVisible();

  await panel.getByRole("list", { name: "물음의 보기" }).getByRole("button").first().click();
  await expect(panel.getByTestId("assistant-question")).toHaveText("이 조치는 왜 생겼나요?");
  const answer = panel.getByTestId("assistant-answer");
  // 자료: 서버가 준 카드를 그대로 보인다 (이름과 값, 줄, 기준). 설명의 위에 있다.
  const facts = answer.getByRole("region", { name: "자료" });
  await expect(facts).toContainText(`Pack ${PACK} 9.9.9`);
  const cards = facts.getByTestId("assistant-fact");
  await expect(cards).toHaveCount(2);
  await expect(cards.nth(0).getByRole("link", { name: "조치: 지어낸 할 일" })).toHaveAttribute("href", `/actions?packId=${PACK}`);
  await expect(cards.nth(0).locator("dt")).toHaveText(["기한", "우선순위"]);
  await expect(cards.nth(0).locator("dd")).toHaveText(["2026-03-08", "1"]);
  await expect(cards.nth(0).getByRole("listitem")).toHaveText(["이력 1: PENDING → ON_HOLD"]);
  await expect(cards.nth(1)).toContainText("규칙 (읽지 못함)");
  const explained = answer.getByRole("region", { name: "설명" });
  await expect(explained).toContainText("지어낸 설명의 글입니다.");
  await expect(explained).toContainText("AI 지어낸-모델 의 글");
  // 화면의 문구는 대조한 것만 말한다 (카드 N-11): 모든 글을 확인했다고 읽히지 않게 한다.
  await expect(explained).toContainText("수, 날짜, 식별자, 따옴표의 글만 위의 자료와 대조했습니다");
  await expect(answer).toContainText("한도를 넘어 더 읽지 못했습니다");
  // 보기의 물음은 정해진 물음이다: 이름을 함께 보낸다 (서버가 정한 대로 읽는다).
  expect(sent[0]).toEqual({ screen: "actions", packId: PACK, focusId: actionId, history: [], question: "이 조치는 왜 생겼나요?", questionId: "actions.why" });

  // 이어서 물을 것을 누르면 앞의 대화를 함께 보낸다. 실패는 까닭을 보이고 대화는 그대로다.
  await panel.getByRole("list", { name: "이어서 물을 것" }).getByRole("button", { name: "이어서 물을 것 하나" }).click();
  await expect(panel.getByRole("alert")).toContainText("지어낸 문구");
  await expect(panel.getByTestId("assistant-answer")).toHaveCount(1);
  expect(sent[1]).toMatchObject({
    question: "이어서 물을 것 하나",
    history: [
      { role: "user", content: "이 조치는 왜 생겼나요?" },
      { role: "assistant", content: "지어낸 설명의 글입니다.\n둘째 줄입니다." },
    ],
  });

  // 다른 화면으로 옮겨도 칸과 대화는 그대로다. 데이터 계약 화면도 답하는 화면이다 (N-17): 답하지 않는다는 문구가 없다.
  await page.getByRole("navigation", { name: "화면" }).getByRole("link", { name: "데이터 계약" }).click();
  await expect(panel.getByTestId("assistant-context")).toHaveText("데이터 계약 화면");
  await expect(panel.getByTestId("assistant-unsupported")).toHaveCount(0);
  await expect(panel.getByTestId("assistant-answer")).toHaveCount(1);
  await panel.getByRole("button", { name: "닫기" }).click();
  await expect(page.getByTestId("assistant")).toHaveCount(0);
});

test("직접 적어 물으면 이름 없이 보내고, 설명이 대조에서 걸린 답은 자료와 알림만 보이며, 서버가 거부하면 그 까닭을 보인다", async ({ context, page }) => {
  await enabled(page);
  const sent: Record<string, unknown>[] = [];
  await page.route("**/api/v1/assistant-answers", (route) => {
    sent.push(route.request().postDataJSON());
    if (sent.length === 1) {
      return route.fulfill({
        contentType: "application/x-ndjson",
        body: lines({
          type: "answer",
          facts: [{ kind: "actions", id: null, packId: PACK, title: "조치의 목록", refused: false, fields: [{ label: "거른 전체의 수", value: "13" }], lines: [] }],
          text: null,
          textWithheld: true,
          followUps: [],
          basis: { packId: PACK, packVersion: "9.9.9", asOf: null },
          cutShort: false,
          modelName: "지어낸-모델",
          notice: "설명을 자료로 확인하지 못해 자료만 보입니다.",
        }),
      });
    }
    return route.fulfill({
      status: 404,
      contentType: "application/problem+json",
      json: { status: 404, title: "꺼져 있음", code: "ASSISTANT_DISABLED", detail: "이 서버는 AI 도우미를 켜지 않았습니다 (지어낸 문구)." },
    });
  });
  await login(context);
  await page.goto(`/actions?packId=${PACK}`);
  await page.getByTestId("assistant-toggle").click();
  const panel = page.getByTestId("assistant");
  await panel.getByRole("textbox", { name: "물음" }).fill("직접 적은 물음");
  await panel.getByRole("button", { name: "묻기" }).click();
  const answer = panel.getByTestId("assistant-answer");
  await expect(answer.getByTestId("assistant-fact")).toContainText("거른 전체의 수");
  await expect(answer.getByRole("note")).toHaveText("설명을 자료로 확인하지 못해 자료만 보입니다.");
  await expect(answer.getByRole("region", { name: "설명" })).toHaveCount(0);
  expect(sent[0]).toEqual({ screen: "actions", packId: PACK, history: [], question: "직접 적은 물음" });

  // 설명이 없는 답은 앞의 대화로 보내지 않는다. 서버가 거부하면 까닭을 보인다.
  await panel.getByRole("textbox", { name: "물음" }).fill("둘째 물음");
  await panel.getByRole("button", { name: "묻기" }).click();
  await expect(panel.getByRole("alert")).toContainText("지어낸 문구");
  expect(sent[1]).toMatchObject({ question: "둘째 물음", history: [{ role: "user", content: "직접 적은 물음" }] });
});

test("관계 지도 화면에서는 가운데 개체와 서버가 답한 조회 시점을 보내고, Pack 을 고르지 않아도 묻는다", async ({ context, page, request }) => {
  await enabled(page);
  // 시험 자료의 조치 하나의 대상 개체를 가운데에 둔다.
  const listed = await request.get("/api/v1/actions", { params: { packId: PACK, limit: "1" } });
  expect(listed.ok()).toBe(true);
  const entityId = (await listed.json()).actions[0].target.entityId as string;
  const sent: Record<string, unknown>[] = [];
  await page.route("**/api/v1/assistant-answers", (route) => {
    sent.push(route.request().postDataJSON());
    return route.fulfill({
      contentType: "application/x-ndjson",
      body: lines(
        { type: "reading", tool: "get_relations", label: "관계를 읽는 중" },
        {
          type: "answer",
          facts: [
            {
              kind: "relations",
              id: entityId,
              packId: PACK,
              title: "관계 (조회 시점에 유효한 것)",
              refused: false,
              fields: [{ label: "전체의 수", value: "2" }],
              lines: ["지어낸 개체 가 —[지어낸관계]→ 지어낸 개체 나"],
            },
          ],
          text: "지어낸 설명입니다.",
          textWithheld: false,
          followUps: [],
          basis: { packId: PACK, packVersion: "9.9.9", asOf: "2026-03-15" },
          cutShort: false,
          modelName: "지어낸-모델",
          notice: null,
        },
      ),
    });
  });
  await login(context);
  await page.goto("/relations");
  await page.getByTestId("assistant-toggle").click();
  const panel = page.getByTestId("assistant");
  // 개체를 열기 전에는 묻지 못한다.
  await expect(panel.getByTestId("assistant-no-pack")).toHaveText("먼저 화면에서 개체를 여세요.");

  await page.goto(`/relations?entityId=${encodeURIComponent(entityId)}&asOf=2026-03-15`);
  await expect(page.getByTestId("answered-as-of").first()).toHaveText("2026-03-15");
  await page.getByTestId("assistant-toggle").click();
  await expect(panel.getByTestId("assistant-context")).toContainText(`관계 지도 화면 · 열어 둔 개체 ${entityId} · 조회 시점 2026-03-15`);
  await panel.getByRole("list", { name: "물음의 보기" }).getByRole("button", { name: "이 개체는 무엇과 이어져 있나요?" }).click();
  const card = panel.getByTestId("assistant-fact");
  await expect(card.getByRole("link", { name: "관계 (조회 시점에 유효한 것)" })).toHaveAttribute("href", `/relations?entityId=${encodeURIComponent(entityId)}`);
  await expect(card.getByRole("listitem")).toHaveText(["지어낸 개체 가 —[지어낸관계]→ 지어낸 개체 나"]);
  await expect(panel.getByRole("region", { name: "자료" })).toContainText("조회 시점 2026-03-15");
  // Pack 은 보내지 않는다 (서버가 개체의 Pack 으로 묻는다). 조회 시점은 화면이 보고 있는 날이다.
  expect(sent[0]).toEqual({ screen: "relations", focusId: entityId, asOf: "2026-03-15", history: [], question: "이 개체는 무엇과 이어져 있나요?", questionId: "relations.neighbors" });
});

test("영향 범위 화면에서는 보고 있는 변동을, 변동 감지 화면에서는 고른 Pack 을 보낸다", async ({ context, page, request }) => {
  await enabled(page);
  const listed = await request.get("/api/v1/actions", { params: { packId: PACK, limit: "1" } });
  expect(listed.ok()).toBe(true);
  const changeEventId = (await listed.json()).actions[0].changeEventId as string;
  const sent: Record<string, unknown>[] = [];
  await page.route("**/api/v1/assistant-answers", (route) => {
    sent.push(route.request().postDataJSON());
    return route.fulfill({
      contentType: "application/x-ndjson",
      body: lines({
        type: "answer",
        facts: [{ kind: "edition", id: "지어낸-판", packId: PACK, title: "판: 지어낸 입력 자료 2판", refused: false, fields: [], lines: ["변동 CHANGED: 지어낸-키"] }],
        text: null,
        textWithheld: false,
        followUps: [],
        basis: { packId: PACK, packVersion: "9.9.9", asOf: null },
        cutShort: false,
        modelName: "지어낸-모델",
        notice: null,
      }),
    });
  });
  await login(context);
  // 화면이 뜨면서 알린 변동을, 뒤에 연 칸이 놓치지 않는다.
  await page.goto(`/impact?changeEventId=${encodeURIComponent(changeEventId)}`);
  await page.getByTestId("assistant-toggle").click();
  const panel = page.getByTestId("assistant");
  await expect(panel.getByTestId("assistant-context")).toContainText(`영향 범위 화면 · 열어 둔 변동 ${changeEventId}`);
  await panel.getByRole("list", { name: "물음의 보기" }).getByRole("button", { name: "이 변동으로 어떤 조치가 생겼나요?" }).click();
  await expect(panel.getByTestId("assistant-fact")).toBeVisible();
  expect(sent[0]).toEqual({ screen: "impact", focusId: changeEventId, history: [], question: "이 변동으로 어떤 조치가 생겼나요?", questionId: "impact.actions" });

  // 변동 감지 화면으로 옮기면 열어 둔 것은 따라오지 않는다: 그 화면에서 고른 Pack 으로 묻는다. 대화는 이어진다.
  await page.goto(`/changes?packId=${PACK}`);
  await page.getByTestId("assistant-toggle").click();
  await expect(panel.getByTestId("assistant-context")).toHaveText(`변동 감지 화면 · Pack ${PACK}`);
  await panel.getByRole("list", { name: "물음의 보기" }).getByRole("button", { name: "최근에 들어온 판에서 무엇이 바뀌었나요?" }).click();
  await expect(panel.getByTestId("assistant-fact").getByRole("link", { name: "판: 지어낸 입력 자료 2판" })).toHaveAttribute("href", `/changes?packId=${PACK}`);
  expect(sent[1]).toEqual({ screen: "changes", packId: PACK, history: [], question: "최근에 들어온 판에서 무엇이 바뀌었나요?", questionId: "changes.recent" });
});

test("수신함 화면에서는 Pack 없이 묻고, 내용을 열어 둔 알림을 보낸다", async ({ context, page }) => {
  await enabled(page);
  // 수신함의 답을 지어낸 것으로 바꾼다: 알림 둘 (가장 최근 것부터).
  const notification = (id: number, title: string) => ({
    id,
    kind: "ASSIGNED",
    actionId: `지어낸-조치-${id}`,
    packId: PACK,
    changeEventId: `지어낸-변동-${id}`,
    inputSourceId: null,
    editionId: null,
    actor: "지어낸-사람",
    createdAt: "2026-03-02T00:00:00Z",
    readAt: null,
    title,
    body: "지어낸 본문",
    mailStatus: "NOT_SENT",
    mailSentAt: null,
  });
  // 안 읽은 것만 거르면 알림 하나만 온다 (71 은 읽은 것으로 친다).
  await page.route("**/api/v1/notifications**", (route) => {
    const all = [notification(72, "지어낸 알림 나"), notification(71, "지어낸 알림 가")];
    const unreadOnly = new URL(route.request().url()).searchParams.get("unreadOnly") === "true";
    const notifications = unreadOnly ? all.slice(0, 1) : all;
    return route.fulfill({ json: { unreadOnly, total: notifications.length, unread: 1, offset: 0, limit: 50, notifications } });
  });
  const sent: Record<string, unknown>[] = [];
  await page.route("**/api/v1/assistant-answers", (route) => {
    sent.push(route.request().postDataJSON());
    return route.fulfill({
      contentType: "application/x-ndjson",
      body: lines({
        type: "answer",
        facts: [
          { kind: "notifications", id: null, packId: null, title: "알림의 목록 (최근 것부터)", refused: false, fields: [{ label: "안 읽은 알림의 수", value: "2" }], lines: ["지어낸 줄 나", "지어낸 줄 가"] },
          { kind: "action", id: "지어낸-조치-71", packId: PACK, title: "조치: 지어낸 할 일", refused: false, fields: [], lines: [] },
        ],
        text: "지어낸 설명입니다.",
        textWithheld: false,
        followUps: [],
        basis: { packId: null, packVersion: null, asOf: null },
        cutShort: false,
        modelName: "지어낸-모델",
        notice: null,
      }),
    });
  });
  await login(context);
  await page.goto("/inbox");
  await page.getByTestId("assistant-toggle").click();
  const panel = page.getByTestId("assistant");
  // Pack 을 고르지 않아도, 알림을 열지 않아도 묻는다.
  await expect(panel.getByTestId("assistant-context")).toHaveText("수신함 화면");
  await panel.getByRole("list", { name: "물음의 보기" }).getByRole("button", { name: "안 읽은 알림을 요약해 주세요" }).click();
  const cards = panel.getByTestId("assistant-fact");
  await expect(cards).toHaveCount(2);
  // 서버가 준 줄을 준 차례대로 보인다. 알림의 카드는 수신함으로, 조치의 카드는 그 알림의 Pack 의 조치 화면으로 간다.
  await expect(cards.nth(0).getByRole("listitem")).toHaveText(["지어낸 줄 나", "지어낸 줄 가"]);
  await expect(cards.nth(0).getByRole("link", { name: "알림의 목록 (최근 것부터)" })).toHaveAttribute("href", "/inbox");
  await expect(cards.nth(1).getByRole("link", { name: "조치: 지어낸 할 일" })).toHaveAttribute("href", `/actions?packId=${PACK}`);
  // 기준에 Pack 이 없으면 Pack 을 적지 않는다.
  await expect(panel.getByRole("region", { name: "자료" })).toContainText("자료 (데이터베이스에서 읽은 그대로)");
  expect(sent[0]).toEqual({ screen: "inbox", history: [], question: "안 읽은 알림을 요약해 주세요", questionId: "inbox.unread" });

  // 알림의 내용을 열면 그 알림이 "이 알림"이다. 여럿을 열면 마지막에 연 것, 접으면 남은 것이다.
  const row = (id: number) => page.locator(`tr[data-notification-id="${id}"]`);
  await row(71).getByRole("button", { name: "내용 보기" }).click();
  await expect(panel.getByTestId("assistant-context")).toHaveText("수신함 화면 · 열어 둔 알림 71");
  await row(72).getByRole("button", { name: "내용 보기" }).click();
  await expect(panel.getByTestId("assistant-context")).toHaveText("수신함 화면 · 열어 둔 알림 72");
  await row(72).getByRole("button", { name: "내용 접기" }).click();
  await expect(panel.getByTestId("assistant-context")).toHaveText("수신함 화면 · 열어 둔 알림 71");
  await panel.getByRole("textbox", { name: "물음" }).fill("이 알림은 왜 왔나요?");
  await panel.getByRole("button", { name: "묻기" }).click();
  await expect(panel.getByTestId("assistant-answer")).toHaveCount(2);
  expect(sent[1]).toMatchObject({ screen: "inbox", focusId: "71", question: "이 알림은 왜 왔나요?" });
  expect(sent[1]).not.toHaveProperty("packId");
  // 걸러서 화면에 보이지 않게 된 알림은 "이 알림"이 아니다. 다시 보이면 다시 그 알림이다.
  await page.getByLabel("안 읽은 것만").check();
  await expect(row(71)).toHaveCount(0);
  await expect(panel.getByTestId("assistant-context")).toHaveText("수신함 화면");
  await page.getByLabel("안 읽은 것만").uncheck();
  await expect(panel.getByTestId("assistant-context")).toHaveText("수신함 화면 · 열어 둔 알림 71");
  await row(71).getByRole("button", { name: "내용 접기" }).click();
  await expect(panel.getByTestId("assistant-context")).toHaveText("수신함 화면");
});

test("용어 사전과 Pack 정의 화면에서는 그 화면에서 고른 Pack 을 보낸다 (주소에 Pack 이 없어도)", async ({ context, page }) => {
  await enabled(page);
  const sent: Record<string, unknown>[] = [];
  await page.route("**/api/v1/assistant-answers", (route) => {
    sent.push(route.request().postDataJSON());
    return route.fulfill({
      contentType: "application/x-ndjson",
      body: lines({
        type: "answer",
        facts: [{ kind: "ontology", id: null, packId: PACK, title: "온톨로지: 지어낸 Pack", refused: false, fields: [], lines: ["유형 지어낸 유형 (madeUpType)"] }],
        text: "지어낸 설명입니다.",
        textWithheld: false,
        followUps: [],
        basis: { packId: PACK, packVersion: "9.9.9", asOf: null },
        cutShort: false,
        modelName: "지어낸-모델",
        notice: null,
      }),
    });
  });
  await login(context);
  await page.goto("/glossary");
  await page.getByLabel("Pack").selectOption(PACK);
  await page.getByTestId("assistant-toggle").click();
  const panel = page.getByTestId("assistant");
  await expect(panel.getByTestId("assistant-context")).toHaveText(`용어 사전 화면 · Pack ${PACK}`);
  await panel.getByRole("list", { name: "물음의 보기" }).getByRole("button", { name: "이 Pack 의 용어를 설명해 주세요" }).click();
  await expect(panel.getByTestId("assistant-fact").getByRole("listitem")).toHaveText(["유형 지어낸 유형 (madeUpType)"]);
  expect(sent[0]).toEqual({ screen: "glossary", packId: PACK, history: [], question: "이 Pack 의 용어를 설명해 주세요", questionId: "glossary.terms" });

  // Pack 정의 화면으로 옮겨 Pack 을 고르면 그 Pack 으로 묻는다. 칸과 대화는 그대로다.
  await page.getByRole("navigation", { name: "화면" }).getByRole("link", { name: "Pack 정의" }).click();
  await page.getByLabel("Pack").first().selectOption(PACK);
  await expect(panel.getByTestId("assistant-context")).toHaveText(`Pack 정의 화면 · Pack ${PACK}`);
  await panel.getByRole("textbox", { name: "물음" }).fill("이 Pack 의 규칙을 알려 주세요");
  await panel.getByRole("button", { name: "묻기" }).click();
  await expect(panel.getByTestId("assistant-answer")).toHaveCount(2);
  expect(sent[1]).toMatchObject({ screen: "definition", packId: PACK, question: "이 Pack 의 규칙을 알려 주세요" });
});

test("규칙 워크벤치에서는 고른 Pack 과 고치려고 연 규칙을, 문서 화면에서는 고른 Pack 과 연 문서와 목록의 조회 시점을 보낸다", async ({ context, page, baseURL }) => {
  // 규칙 워크벤치는 서버가 적재해 둔 Pack 의 작업 사본으로 본다 (끝에 버린다). 문서 화면은 문서 통합이 켜진 것으로 답을 끼워 넣는다.
  const WORKBENCH_PACK = "e2e-compare";
  const DOC = `${PACK}|절차서|PR-01`;
  const admin = await apiAs(baseURL, E2E_OTHER_USER);
  await admin.post("/api/v1/rule-draft-discards", { data: { packId: WORKBENCH_PACK } });
  const definition = await (await admin.get("/api/v1/pack-definition", { params: { packId: WORKBENCH_PACK } })).json();
  const ruleNo = (definition.rules[0] as { ruleNo: string }).ruleNo;
  await page.route("**/api/v1/session", async (route) => {
    if (route.request().method() !== "GET") {
      return route.fallback();
    }
    const response = await route.fetch();
    await route.fulfill({ response, json: { ...(await response.json()), assistantEnabled: true, documentsEnabled: true } });
  });
  const revision = {
    revisionNo: "1",
    title: "지어낸 절차서",
    validFrom: "2026-02-01",
    status: "CONFIRMED",
    storeKind: "VOLUME",
    sha256: "0".repeat(64),
    sizeBytes: 10,
    mediaType: "text/plain",
    fileName: "PR-01-1.txt",
    registeredAt: "2026-02-01T00:00:00Z",
    registeredBy: "e2e-officer",
    confirmedAt: "2026-02-02T00:00:00Z",
    confirmedBy: "e2e-officer",
    editionId: `${PACK}|procedure-links|1`,
    extraction: "DONE",
    extractionReason: null,
    fragmentCount: 0,
    originalMissing: null as boolean | null,
  };
  const listed = { documentId: DOC, packId: PACK, documentType: "절차서", documentNo: "PR-01", title: "지어낸 절차서", effectiveRevision: revision, revisionCount: 1, linkCount: 0, stale: false };
  await page.route("**/api/v1/documents?*", (route) =>
    route.fulfill({ json: { packId: PACK, asOf: "2026-03-15", total: 1, offset: 0, limit: 20, documents: [listed] } }),
  );
  await page.route("**/api/v1/document?*", (route) =>
    route.fulfill({
      json: { asOf: "2026-03-15", document: listed, revisions: [{ ...revision, originalMissing: false }], links: [], stale: false, staleReasonTotal: 0, staleReasons: [] },
    }),
  );
  await page.route("**/api/v1/document-fragments?*", (route) =>
    route.fulfill({ json: { documentId: DOC, revisionNo: "1", total: 0, offset: 0, limit: 20, fragments: [] } }),
  );
  await page.route("**/api/v1/document-links?*", (route) =>
    route.fulfill({ json: { documentId: DOC, revisionNo: "1", revisionStatus: "CONFIRMED", links: [] } }),
  );
  const sent: Record<string, unknown>[] = [];
  await page.route("**/api/v1/assistant-answers", (route) => {
    sent.push(route.request().postDataJSON());
    return route.fulfill({
      contentType: "application/x-ndjson",
      body: lines({
        type: "answer",
        facts: [{ kind: "workbenchRule", id: ruleNo, packId: WORKBENCH_PACK, title: "규칙: 지어낸 규칙", refused: false, fields: [{ label: "어디의 것", value: "작업 사본" }], lines: [] }],
        text: "지어낸 설명입니다.",
        textWithheld: false,
        followUps: [],
        basis: { packId: WORKBENCH_PACK, packVersion: "9.9.9", asOf: null },
        cutShort: false,
        modelName: "지어낸-모델",
        notice: null,
      }),
    });
  });

  await login(context, E2E_OTHER_USER);
  await page.goto("/rule-workbench");
  const screen = page.getByRole("region", { name: "규칙 워크벤치" });
  await screen.getByRole("combobox", { name: "Pack", exact: true }).selectOption(WORKBENCH_PACK);
  await screen.getByRole("button", { name: "작업 사본 만들기" }).click();
  await page.getByTestId("assistant-toggle").click();
  const panel = page.getByTestId("assistant");
  // 규칙을 열기 전에는 Pack 만 안다.
  await expect(panel.getByTestId("assistant-context")).toHaveText(`규칙 워크벤치 화면 · Pack ${WORKBENCH_PACK}`);
  await screen.getByRole("table", { name: "작업 사본의 규칙" }).locator(`tr[data-rule-no="${ruleNo}"]`).getByRole("button", { name: "고치기" }).click();
  await expect(panel.getByTestId("assistant-context")).toHaveText(`규칙 워크벤치 화면 · Pack ${WORKBENCH_PACK} · 열어 둔 규칙 ${ruleNo}`);
  await panel.getByRole("list", { name: "물음의 보기" }).getByRole("button", { name: "이 규칙은 언제 무엇을 만드나요?" }).click();
  const fact = panel.getByTestId("assistant-fact");
  await expect(fact.getByRole("link", { name: "규칙: 지어낸 규칙" })).toHaveAttribute("href", "/rule-workbench");
  await expect(fact.getByRole("definition")).toHaveText(["작업 사본"]);
  expect(sent[0]).toEqual({ screen: "workbench", packId: WORKBENCH_PACK, focusId: ruleNo, history: [], question: "이 규칙은 언제 무엇을 만드나요?", questionId: "workbench.rule" });

  // 문서 화면으로 옮겨 Pack 을 고르고 문서를 열면 그 문서와 목록이 답한 조회 시점으로 묻는다. 칸과 대화는 그대로다.
  await page.getByRole("navigation", { name: "화면" }).getByRole("link", { name: "문서", exact: true }).click();
  await page.getByLabel("Pack", { exact: true }).first().selectOption(PACK);
  await expect(panel.getByTestId("assistant-context")).toHaveText(`문서 화면 · Pack ${PACK}`);
  await page.getByRole("button", { name: "PR-01 열기" }).click();
  await expect(panel.getByTestId("assistant-context")).toHaveText(`문서 화면 · Pack ${PACK} · 열어 둔 문서 ${DOC} · 조회 시점 2026-03-15`);
  await panel.getByRole("textbox", { name: "물음" }).fill("이 문서는 무엇을 다루나요?");
  await panel.getByRole("button", { name: "묻기" }).click();
  await expect(panel.getByTestId("assistant-answer")).toHaveCount(2);
  expect(sent[1]).toMatchObject({ screen: "documents", packId: PACK, focusId: DOC, asOf: "2026-03-15", question: "이 문서는 무엇을 다루나요?" });

  await admin.post("/api/v1/rule-draft-discards", { data: { packId: WORKBENCH_PACK } });
});

test("운영 화면에서는 Pack 없이 쓰는 법을 묻고, 사용 설명서의 절을 그대로 보인다", async ({ context, page }) => {
  await enabled(page);
  const sent: Record<string, unknown>[] = [];
  await page.route("**/api/v1/assistant-answers", (route) => {
    sent.push(route.request().postDataJSON());
    return route.fulfill({
      contentType: "application/x-ndjson",
      body: lines(
        { type: "reading", tool: "search_manual", label: "사용 설명서를 찾는 중" },
        {
          type: "answer",
          facts: [
            {
              kind: "manual",
              id: null,
              packId: null,
              title: "사용 설명서 (설명서에 적힌 글 그대로)",
              refused: false,
              fields: [{ label: "찾은 말", value: "감사 기록" }],
              lines: ["【지어낸 절의 제목】", "지어낸 설명서의 첫 줄.", "지어낸 설명서의 둘째 줄."],
            },
          ],
          text: "지어낸 설명입니다.",
          textWithheld: false,
          followUps: [],
          basis: { packId: null, packVersion: null, asOf: null },
          cutShort: false,
          modelName: "지어낸-모델",
          notice: null,
        },
      ),
    });
  });
  await login(context, E2E_OTHER_USER);
  await page.goto("/audit");
  await page.getByTestId("assistant-toggle").click();
  const panel = page.getByTestId("assistant");
  // Pack 도 열어 둔 것도 없이 묻는다.
  await expect(panel.getByTestId("assistant-context")).toHaveText("감사 기록 화면");
  await panel.getByRole("list", { name: "물음의 보기" }).getByRole("button", { name: "이 화면에서 무엇을 하나요?" }).click();
  const card = panel.getByTestId("assistant-fact");
  // 설명서의 카드는 다른 화면으로 가는 길이 아니다: 글이 그대로 보인다.
  await expect(card.getByRole("link")).toHaveCount(0);
  await expect(card.getByRole("listitem")).toHaveText(["【지어낸 절의 제목】", "지어낸 설명서의 첫 줄.", "지어낸 설명서의 둘째 줄."]);
  await expect(panel.getByRole("region", { name: "자료" })).toContainText("사용 설명서");
  expect(sent[0]).toEqual({ screen: "audit", history: [], question: "이 화면에서 무엇을 하나요?", questionId: "audit.usage" });
});

test("데이터 계약 화면에서는 Pack 없이 제품의 API 규격을 묻고, 자료의 제목은 그 화면으로 간다", async ({ context, page }) => {
  await enabled(page);
  const sent: Record<string, unknown>[] = [];
  await page.route("**/api/v1/assistant-answers", (route) => {
    sent.push(route.request().postDataJSON());
    return route.fulfill({
      contentType: "application/x-ndjson",
      body: lines(
        { type: "reading", tool: "get_api_contract", label: "API 규격을 읽는 중" },
        {
          type: "answer",
          facts: [
            {
              kind: "apiContract",
              id: null,
              packId: null,
              title: "제품의 API 규격",
              refused: false,
              fields: [
                { label: "규격의 버전", value: "9.9.9" },
                { label: "주소의 수", value: "2" },
              ],
              lines: ["GET /api/v9/made-things (listMadeThings: 지어낸 목록)", "POST /api/v9/made-things (addMadeThing: 지어낸 더하기)"],
            },
          ],
          text: "지어낸 설명입니다.",
          textWithheld: false,
          followUps: [],
          basis: { packId: null, packVersion: null, asOf: null },
          cutShort: false,
          modelName: "지어낸-모델",
          notice: null,
        },
      ),
    });
  });
  await login(context, E2E_OTHER_USER);
  await page.goto("/contract");
  await page.getByTestId("assistant-toggle").click();
  const panel = page.getByTestId("assistant");
  await expect(panel.getByTestId("assistant-context")).toHaveText("데이터 계약 화면");
  await expect(panel.getByRole("list", { name: "물음의 보기" }).getByRole("button")).toHaveText([
    "제품의 API 규격에 무엇이 있나요?",
    "견준 결과의 통과와 경고는 무슨 뜻인가요?",
    "이 화면에서 무엇을 하나요?",
  ]);
  await panel.getByRole("list", { name: "물음의 보기" }).getByRole("button").first().click();
  const card = panel.getByTestId("assistant-fact");
  await expect(card.getByRole("link", { name: "제품의 API 규격" })).toHaveAttribute("href", "/contract");
  await expect(card.locator("dd")).toHaveText(["9.9.9", "2"]);
  await expect(card.getByRole("listitem")).toHaveCount(2);
  expect(sent[0]).toMatchObject({ screen: "contract", question: "제품의 API 규격에 무엇이 있나요?", questionId: "contract.spec" });
  expect(sent[0]?.focusId ?? null).toBeNull();
});

test("데이터 계약 화면에서 견준 뒤에는 그 견준 결과를 묻는 보기가 나오고, 결과의 번호를 열어 둔 것으로 보낸다", async ({ context, page }) => {
  await enabled(page);
  const ID = "0123456789abcdef0123456789abcdef";
  // 견주기: 서버가 결과와 그 번호를 준다 (AI 도우미를 켠 서버). 지어낸 결과다.
  await page.route("**/api/v1/api-contract-comparisons", (route) =>
    route.fulfill({
      json: {
        comparisonId: ID,
        verdict: "WARNING",
        comparedWith: "PRODUCT",
        beforeVersion: "9.9.9",
        afterVersion: "9.9.10",
        changeCount: 1,
        breakingCount: 1,
        changes: [
          { kind: "RESPONSE_FIELD_REMOVED", breaking: true, method: "GET", path: "/api/v9/made-things", operationId: "listMadeThings", field: "madeNote", before: "string", after: null, message: "지어낸 문구: 응답의 필드가 빠졌습니다." },
        ],
        screens: [],
        packs: [],
      },
    }),
  );
  const sent: Record<string, unknown>[] = [];
  await page.route("**/api/v1/assistant-answers", (route) => {
    sent.push(route.request().postDataJSON());
    return route.fulfill({
      contentType: "application/x-ndjson",
      body: lines(
        { type: "reading", tool: "get_api_contract_comparison", label: "견준 결과를 읽는 중" },
        {
          type: "answer",
          facts: [
            {
              kind: "apiContractComparison",
              id: ID,
              packId: null,
              title: "견준 결과",
              refused: false,
              fields: [
                { label: "판정", value: "경고" },
                { label: "깨질 수 있는 것의 수", value: "1" },
              ],
              lines: ["경고: GET /api/v9/made-things 의 madeNote: 지어낸 문구: 응답의 필드가 빠졌습니다."],
            },
          ],
          text: "지어낸 설명입니다.",
          textWithheld: false,
          followUps: [],
          basis: { packId: null, packVersion: null, asOf: null },
          cutShort: false,
          modelName: "지어낸-모델",
          notice: null,
        },
      ),
    });
  });
  await login(context, E2E_OTHER_USER);
  await page.goto("/contract");
  await page.getByTestId("assistant-toggle").click();
  const panel = page.getByTestId("assistant");
  // 견주기 전: 견준 결과를 묻는 보기가 없다.
  await expect(panel.getByTestId("assistant-context")).toHaveText("데이터 계약 화면");
  await expect(panel.getByRole("list", { name: "물음의 보기" }).getByRole("button")).toHaveCount(3);
  await page.getByLabel("새 규격").setInputFiles({ name: "made.yaml", mimeType: "application/yaml", buffer: Buffer.from("openapi: 3.0.3") });
  await page.getByRole("button", { name: "견주기" }).click();
  // 견준 뒤: 그 결과가 "이 견준 결과"다. 번호는 화면에 보이지 않는다.
  await expect(panel.getByTestId("assistant-context")).toHaveText("데이터 계약 화면 · 방금 견준 결과");
  const examples = panel.getByRole("list", { name: "물음의 보기" }).getByRole("button");
  await expect(examples).toHaveCount(4);
  await expect(examples.first()).toHaveText("이 견준 결과에서 무엇이 깨지나요?");
  await examples.first().click();
  const card = panel.getByTestId("assistant-fact");
  await expect(card.getByRole("link", { name: "견준 결과" })).toHaveAttribute("href", "/contract");
  await expect(card.locator("dd")).toHaveText(["경고", "1"]);
  expect(sent[0]).toMatchObject({ screen: "contract", focusId: ID, questionId: "contract.result" });
});
