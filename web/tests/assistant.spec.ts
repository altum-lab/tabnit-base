import type { Page } from "@playwright/test";
import { expect, login, test } from "./fixtures";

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
          text: "지어낸 답의 글입니다.\n둘째 줄입니다.",
          followUps: ["이어서 물을 것 하나"],
          sources: [
            { kind: "action", id: "지어낸-조치", packId: PACK, label: "조치 지어낸-조치", refused: false },
            { kind: "rule", id: "0001", packId: PACK, label: "규칙 0001", refused: true },
          ],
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
  await expect(panel).toContainText("AI 의 답입니다. 근거를 확인하세요.");
  await expect(panel.getByTestId("assistant-context")).toContainText(`조치 화면 · Pack ${PACK} · 열어 둔 조치 ${actionId}`);
  // 본문은 그대로 있다: 칸은 옆에 선다.
  await expect(row).toBeVisible();

  await panel.getByRole("list", { name: "물음의 보기" }).getByRole("button").first().click();
  await expect(panel.getByTestId("assistant-question")).toHaveText("이 조치는 왜 생겼나요?");
  const answer = panel.getByTestId("assistant-answer");
  await expect(answer).toContainText("지어낸 답의 글입니다.");
  await expect(answer).toContainText("한도를 넘어 더 읽지 못했습니다");
  await expect(answer).toContainText("모델 지어낸-모델");
  const sources = answer.getByRole("list", { name: "읽은 것" }).getByRole("listitem");
  await expect(sources).toHaveCount(2);
  await expect(sources.nth(0).getByRole("link")).toHaveAttribute("href", `/actions?packId=${PACK}`);
  await expect(sources.nth(1)).toContainText("규칙 0001 (읽지 못함)");
  expect(sent[0]).toEqual({ screen: "actions", packId: PACK, focusId: actionId, history: [], question: "이 조치는 왜 생겼나요?" });

  // 이어서 물을 것을 누르면 앞의 대화를 함께 보낸다. 실패는 까닭을 보이고 대화는 그대로다.
  await panel.getByRole("list", { name: "이어서 물을 것" }).getByRole("button", { name: "이어서 물을 것 하나" }).click();
  await expect(panel.getByRole("alert")).toContainText("지어낸 문구");
  await expect(panel.getByTestId("assistant-answer")).toHaveCount(1);
  expect(sent[1]).toMatchObject({
    question: "이어서 물을 것 하나",
    history: [
      { role: "user", content: "이 조치는 왜 생겼나요?" },
      { role: "assistant", content: "지어낸 답의 글입니다.\n둘째 줄입니다." },
    ],
  });

  // 다른 화면으로 옮겨도 칸과 대화는 그대로이고, 아직 답하지 않는 화면이라고 알린다.
  await page.getByRole("navigation", { name: "화면" }).getByRole("link", { name: "용어 사전" }).click();
  await expect(panel.getByTestId("assistant-unsupported")).toBeVisible();
  await panel.getByRole("button", { name: "닫기" }).click();
  await expect(page.getByTestId("assistant")).toHaveCount(0);
});

test("직접 적어 물을 수 있고, 서버가 거부하면 그 까닭을 보인다", async ({ context, page }) => {
  await enabled(page);
  await page.route("**/api/v1/assistant-answers", (route) =>
    route.fulfill({
      status: 404,
      contentType: "application/problem+json",
      json: { status: 404, title: "꺼져 있음", code: "ASSISTANT_DISABLED", detail: "이 서버는 AI 도우미를 켜지 않았습니다 (지어낸 문구)." },
    }),
  );
  await login(context);
  await page.goto(`/actions?packId=${PACK}`);
  await page.getByTestId("assistant-toggle").click();
  const panel = page.getByTestId("assistant");
  await panel.getByRole("textbox", { name: "물음" }).fill("직접 적은 물음");
  await panel.getByRole("button", { name: "묻기" }).click();
  await expect(panel.getByRole("alert")).toContainText("지어낸 문구");
});
