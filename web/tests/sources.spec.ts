import type { Page } from "@playwright/test";
import { E2E_OTHER_USER, E2E_USER, expect, login, test } from "./fixtures";

// C-23 수용 기준: 시스템 권한이 있는 사람이 소스 (데이터베이스, REST API)를 등록하고 연결을 시험한다. 실패하면 까닭을 알린다
// (D7 "소스", D2 AD-485, AD-488). 늘 성공하는 시험이 아니다: 실패의 경우를 본다.
//
// 밖의 REST API 로는 시험용 서버 자신의 상태 주소를 쓴다 (로그인 없이 200 으로 답한다). 인터넷을 부르지 않는다.
// 시험마다 새 이름을 쓴다: 띄워 둔 서버를 다시 써도 서로의 소스를 건드리지 않는다. 이름과 주소는 지어낸 것이다.

const PACK = "e2e-changes";
const HEALTH_URL = "http://127.0.0.1:18080/actuator/health";

function fresh(prefix: string) {
  return `${prefix}-${Date.now().toString(36)}`;
}

async function open(page: Page) {
  await page.goto("/sources");
  await page.getByLabel("Pack").selectOption(PACK);
  await expect(page.getByRole("table", { name: "소스 목록" }).or(page.getByTestId("sources-empty"))).toBeVisible();
}

function row(page: Page, name: string) {
  return page.locator(`tr[data-source-name="${name}"]`);
}

test("REST API 소스를 등록하고 연결을 시험하면 성공을 알린다", async ({ context, page }) => {
  await login(context, E2E_OTHER_USER);
  await open(page);
  const name = fresh("e2e-rest");
  const form = page.getByRole("form", { name: "소스 등록" });
  await form.getByLabel("이름", { exact: true }).fill(name);
  await form.getByLabel("종류", { exact: true }).selectOption("REST_API");
  await form.getByLabel("주소", { exact: true }).fill(HEALTH_URL);
  await form.getByLabel("입력 자료", { exact: true }).selectOption("program");
  await form.getByRole("button", { name: "등록" }).click();

  await expect(page.getByTestId("sources-result")).toContainText(`소스 ${name} 을(를) 등록했습니다`);
  await expect(row(page, name).getByTestId("source-kind")).toHaveText("REST API");
  await expect(row(page, name).getByTestId("source-location")).toContainText(HEALTH_URL);
  await expect(row(page, name).getByTestId("source-enabled")).toHaveText("씀");

  await row(page, name).getByRole("button", { name: "연결 테스트" }).click();
  await expect(row(page, name).getByTestId("source-test")).toContainText("성공");
  await expect(row(page, name).getByTestId("source-test")).toHaveAttribute("data-code", "OK");
});

test("닿지 않는 소스의 연결 테스트는 실패와 까닭을 알리고, 틀린 항목은 서버의 문구로 거부한다", async ({ context, page }) => {
  await login(context, E2E_OTHER_USER);
  await open(page);
  const form = page.getByRole("form", { name: "소스 등록" });
  // 틀린 주소: 서버가 거부하고 까닭을 알린다. 아무것도 등록되지 않는다.
  const rejected = fresh("e2e-rejected");
  await form.getByLabel("이름", { exact: true }).fill(rejected);
  await form.getByLabel("종류", { exact: true }).selectOption("REST_API");
  await form.getByLabel("주소", { exact: true }).fill("ftp://127.0.0.1/rows");
  await form.getByLabel("입력 자료", { exact: true }).selectOption("program");
  await form.getByRole("button", { name: "등록" }).click();
  await expect(page.getByTestId("sources-result")).toHaveRole("alert");
  await expect(page.getByTestId("sources-result")).toContainText("주소가 없거나 틀렸습니다");
  await expect(row(page, rejected)).toHaveCount(0);

  // 데이터베이스 소스: 아무도 듣지 않는 포트. 등록은 되고 (붙어 보지 않는다), 연결 테스트가 실패와 까닭을 알린다.
  const name = fresh("e2e-db");
  await form.getByLabel("이름", { exact: true }).fill(name);
  await form.getByLabel("종류", { exact: true }).selectOption("DATABASE");
  await form.getByLabel("호스트", { exact: true }).fill("127.0.0.1");
  await form.getByLabel("포트", { exact: true }).fill("1");
  await form.getByLabel("데이터베이스", { exact: true }).fill("erp");
  await form.getByLabel("표", { exact: true }).fill("public.items");
  await form.getByLabel("로그인할 이름", { exact: true }).fill("reader");
  await form.getByRole("button", { name: "등록" }).click();
  await expect(page.getByTestId("sources-result")).toContainText(`소스 ${name} 을(를) 등록했습니다`);
  await expect(row(page, name).getByTestId("source-kind")).toHaveText("데이터베이스");
  await expect(row(page, name).getByTestId("source-secret")).toHaveText("없음");

  // 실제로 붙어 본다: 아무도 듣지 않는 포트라 닿지 않는다.
  await row(page, name).getByRole("button", { name: "연결 테스트" }).click();
  await expect(row(page, name).getByTestId("source-test")).toContainText("실패");
  await expect(row(page, name).getByTestId("source-test")).toHaveAttribute("data-code", "UNREACHABLE");
  await expect(row(page, name).getByTestId("source-test")).toContainText("닿지 않습니다");

  // 비밀 값의 이름을 적었는데 설치 설정에 그 값이 없는 소스: 붙어 보지 않고 알린다.
  const secret = fresh("e2e-secret");
  await form.getByLabel("이름", { exact: true }).fill(secret);
  await form.getByLabel("비밀 값의 이름", { exact: true }).fill("E2E_NOT_CONFIGURED");
  await form.getByRole("button", { name: "등록" }).click();
  await expect(row(page, secret).getByTestId("source-secret")).toHaveText("E2E_NOT_CONFIGURED");
  await row(page, secret).getByRole("button", { name: "연결 테스트" }).click();
  await expect(row(page, secret).getByTestId("source-test")).toHaveAttribute("data-code", "SECRET_MISSING");
  await expect(row(page, secret).getByTestId("source-test")).toContainText("E2E_NOT_CONFIGURED");

  // 쓰지 않음으로 바꾸고 다시 쓴다. 지우는 단추는 없다.
  await row(page, name).getByRole("button", { name: "쓰지 않음으로" }).click();
  await expect(row(page, name).getByTestId("source-enabled")).toHaveText("쓰지 않음");
  await row(page, name).getByRole("button", { name: "다시 씀으로" }).click();
  await expect(row(page, name).getByTestId("source-enabled")).toHaveText("씀");
  await expect(row(page, name).getByRole("button", { name: /지우|삭제/ })).toHaveCount(0);
});

test("시스템 권한이 없는 사람에게는 소스의 메뉴가 보이지 않고, 주소로 열어도 등록하지 못한다", async ({ context, page }) => {
  await login(context, E2E_USER);
  await page.goto("/changes");
  await expect(page.getByRole("link", { name: "소스" })).toHaveCount(0);

  await page.goto("/sources");
  await expect(page.getByTestId("sources-denied")).toBeVisible();
  await expect(page.getByRole("form", { name: "소스 등록" })).toHaveCount(0);
});
