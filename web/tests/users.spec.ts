import type { Browser, Page } from "@playwright/test";
import { E2E_OTHER_USER, expect, login, test } from "./fixtures";

// E-28 수용 기준: 관리자가 화면에서 사용자를 만들고, 역할을 바꾸고, 잠금을 푼다 (D7 9절 "사용자 관리", D2 AD-459).
// 대표가 더했다: 임시 비밀번호는 처음 로그인한 뒤 바꿔야 한다, 쓰지 않는 사용자는 쓰지 않음으로 바꾼다,
// 바꾸면 그 사람의 열린 로그인이 바로 끝난다.
//
// 시험마다 새 아이디를 만든다: 띄워 둔 서버를 다시 써도 서로의 사용자를 건드리지 않는다. 아이디와 비밀번호는 지어낸 것이다.

const TEMPORARY = "지어낸-임시-비밀번호-e2e";
const CHOSEN = "스스로-정한-비밀번호-e2e";

function fresh(prefix: string) {
  return `${prefix}-${Date.now().toString(36)}`;
}

async function adminPage(browser: Browser, baseURL: string | undefined) {
  const context = await browser.newContext({ baseURL });
  await login(context, E2E_OTHER_USER);
  const page = await context.newPage();
  await page.goto("/users");
  await expect(page.getByRole("table", { name: "사용자 목록" })).toBeVisible();
  return page;
}

async function create(admin: Page, loginId: string) {
  const form = admin.getByRole("form", { name: "사용자 만들기" });
  await form.getByLabel("아이디").fill(loginId);
  await form.getByLabel("임시 비밀번호").fill(TEMPORARY);
  await form.getByRole("button", { name: "만들기" }).click();
  await expect(admin.getByTestId("users-result")).toContainText(`사용자 ${loginId} 을(를) 만들었습니다`);
}

function row(page: Page, loginId: string) {
  return page.locator(`tr[data-user-id="${loginId}"]`);
}

async function signIn(page: Page, loginId: string, password: string) {
  await page.goto("/changes");
  await page.getByLabel("아이디").fill(loginId);
  await page.getByLabel("비밀번호").fill(password);
  await page.getByRole("button", { name: "로그인" }).click();
}

test("관리자가 만든 사용자는 임시 비밀번호로 로그인해 비밀번호를 바꾼 뒤에야 다른 화면을 쓴다", async ({ browser, baseURL }) => {
  const loginId = fresh("e2e-um");
  const admin = await adminPage(browser, baseURL);
  await create(admin, loginId);
  // 목록에 보인다: 현업 담당자 (만들 때 고른 역할), 씀, 임시 비밀번호.
  await expect(row(admin, loginId).getByTestId("user-role")).toHaveText("현업 담당자");
  await expect(row(admin, loginId).getByTestId("user-active")).toHaveText("씀");
  await expect(row(admin, loginId).getByTestId("user-password")).toHaveText("임시 (바꿔야 함)");
  // 같은 아이디로 다시 만들면 서버가 알린다.
  await create(admin, fresh("e2e-um-other"));
  const form = admin.getByRole("form", { name: "사용자 만들기" });
  await form.getByLabel("아이디").fill(loginId);
  await form.getByLabel("임시 비밀번호").fill(TEMPORARY);
  await form.getByRole("button", { name: "만들기" }).click();
  await expect(admin.getByTestId("users-result")).toHaveRole("alert");
  await expect(admin.getByTestId("users-result")).toContainText("이미 있습니다");

  // 그 사람이 임시 비밀번호로 로그인한다: 비밀번호를 바꾸는 화면만 보인다. 메뉴가 없다.
  const context = await browser.newContext({ baseURL });
  const user = await context.newPage();
  await signIn(user, loginId, TEMPORARY);
  await expect(user.getByTestId("password-forced")).toBeVisible();
  await expect(user.getByRole("navigation", { name: "화면" })).toHaveCount(0);
  // 두 번 적은 새 비밀번호가 다르면 보내지 않는다. 지금의 비밀번호가 틀리면 서버가 알린다.
  await user.getByLabel("지금의 비밀번호").fill(TEMPORARY);
  await user.getByLabel("새 비밀번호", { exact: true }).fill(CHOSEN);
  await user.getByLabel("새 비밀번호 한 번 더").fill(`${CHOSEN}-다름`);
  await user.getByRole("button", { name: "비밀번호 바꾸기" }).click();
  await expect(user.getByRole("alert")).toContainText("두 번 같게");
  await user.getByLabel("지금의 비밀번호").fill("틀린-시험용-비밀번호-0");
  await user.getByLabel("새 비밀번호 한 번 더").fill(CHOSEN);
  await user.getByRole("button", { name: "비밀번호 바꾸기" }).click();
  await expect(user.getByRole("alert")).toContainText("지금의 비밀번호가 맞지 않습니다");

  await user.getByLabel("지금의 비밀번호").fill(TEMPORARY);
  await user.getByRole("button", { name: "비밀번호 바꾸기" }).click();
  // 바꾸면 메뉴가 나오고 열려던 화면이 열린다. 담당자에게는 사용자의 메뉴가 없다.
  await expect(user.getByRole("navigation", { name: "화면" })).toBeVisible();
  await expect(user.getByRole("link", { name: "변동 감지" })).toBeVisible();
  await expect(user.getByRole("link", { name: "사용자" })).toHaveCount(0);
  // 관리자의 목록에서도 풀려 있다.
  await admin.reload();
  await expect(row(admin, loginId).getByTestId("user-password")).toHaveText("스스로 정함");
  // 담당자가 주소로 사용자 화면을 열면 볼 수 없다고 알린다.
  await user.goto("/users");
  await expect(user.getByRole("alert")).toContainText("권한이 없습니다");
});

test("역할을 바꾸면 그 사람의 열린 로그인이 끝나고, 쓰지 않음으로 바꾸면 로그인하지 못한다", async ({ browser, baseURL }) => {
  const loginId = fresh("e2e-um-role");
  const admin = await adminPage(browser, baseURL);
  await create(admin, loginId);
  const context = await browser.newContext({ baseURL });
  const user = await context.newPage();
  await signIn(user, loginId, TEMPORARY);
  await user.getByLabel("지금의 비밀번호").fill(TEMPORARY);
  await user.getByLabel("새 비밀번호", { exact: true }).fill(CHOSEN);
  await user.getByLabel("새 비밀번호 한 번 더").fill(CHOSEN);
  await user.getByRole("button", { name: "비밀번호 바꾸기" }).click();
  await expect(user.getByRole("navigation", { name: "화면" })).toBeVisible();

  // 역할을 하나 더 준다 (시스템 운영자): 그 사람이 열어 둔 화면은 다음에 서버를 부를 때 로그인 화면으로 돌아간다.
  // 한 사람이 역할을 여럿 갖는다 (E-29, D2 AD-486).
  await row(admin, loginId).getByRole("button", { name: "역할 바꾸기" }).click();
  await expect(row(admin, loginId).getByLabel("현업 담당자")).toBeChecked();
  await row(admin, loginId).getByLabel("시스템 운영자").check();
  await row(admin, loginId).getByRole("button", { name: "역할 정하기" }).click();
  await expect(admin.getByTestId("users-result")).toContainText("역할을 현업 담당자, 시스템 운영자(으)로 바꿨습니다");
  await expect(row(admin, loginId).getByTestId("user-role")).toHaveText("현업 담당자, 시스템 운영자");
  // 그 사람의 화면이 이미 다른 요청으로 로그인 화면에 가 있을 수 있다: 메뉴를 누르지 않고 주소로 화면을 연다.
  await user.goto("/actions");
  await expect(user.getByRole("heading", { name: "로그인" })).toBeVisible();
  // 다시 로그인하면 사용자를 관리하는 사람의 메뉴가 보인다.
  await signIn(user, loginId, CHOSEN);
  await expect(user.getByRole("link", { name: "사용자" })).toBeVisible();

  // 비밀번호를 다시 정한다: 그 사람은 임시 비밀번호로 로그인해 다시 바꿔야 한다.
  await row(admin, loginId).getByRole("button", { name: "비밀번호 다시 정하기" }).click();
  await row(admin, loginId).getByLabel("새 임시 비밀번호").fill(`${TEMPORARY}-2`);
  await row(admin, loginId).getByRole("button", { name: "다시 정하기", exact: true }).click();
  await expect(admin.getByTestId("users-result")).toContainText("비밀번호를 다시 정했습니다");
  await expect(row(admin, loginId).getByTestId("user-password")).toHaveText("임시 (바꿔야 함)");

  // 쓰지 않음으로 바꾼다: 로그인하지 못한다. 틀린 비밀번호와 같은 문구다.
  await row(admin, loginId).getByRole("button", { name: "쓰지 않음으로" }).click();
  await expect(row(admin, loginId).getByTestId("user-active")).toHaveText("쓰지 않음");
  await user.goto("/changes");
  await expect(user.getByRole("heading", { name: "로그인" })).toBeVisible();
  await signIn(user, loginId, `${TEMPORARY}-2`);
  await expect(user.getByRole("alert")).toContainText("로그인하지 못했습니다");
  // 다시 쓴다.
  await row(admin, loginId).getByRole("button", { name: "다시 씀으로" }).click();
  await expect(row(admin, loginId).getByTestId("user-active")).toHaveText("씀");

  // 나 자신의 줄에는 하던 일이 끊기는 단추가 없다.
  const mine = row(admin, E2E_OTHER_USER.loginId);
  await expect(mine).toContainText("(나)");
  // 나 자신의 줄에는 역할 바꾸기만 있다 (E-29: 역할을 더할 수 있다). 사용자를 관리하는 역할을 빼면 서버가 거부한다.
  await expect(mine.getByRole("button")).toHaveCount(1);
  await mine.getByRole("button", { name: "역할 바꾸기" }).click();
  await mine.getByLabel("시스템 운영자").uncheck();
  await mine.getByRole("button", { name: "역할 정하기" }).click();
  await expect(admin.getByTestId("users-result")).toHaveRole("alert");
  await expect(admin.getByTestId("users-result")).toContainText("자기에게서 사용자를 관리하는 역할을 빼거나");
  await mine.getByRole("button", { name: "그만두기" }).click();
});

test("로그인한 사람이 위 띠의 비밀번호 바꾸기에서 스스로 바꾸고 그 로그인은 이어진다", async ({ browser, baseURL }) => {
  const loginId = fresh("e2e-um-self");
  const admin = await adminPage(browser, baseURL);
  await create(admin, loginId);
  const context = await browser.newContext({ baseURL });
  const user = await context.newPage();
  await signIn(user, loginId, TEMPORARY);
  await user.getByLabel("지금의 비밀번호").fill(TEMPORARY);
  await user.getByLabel("새 비밀번호", { exact: true }).fill(CHOSEN);
  await user.getByLabel("새 비밀번호 한 번 더").fill(CHOSEN);
  await user.getByRole("button", { name: "비밀번호 바꾸기" }).click();
  await expect(user.getByRole("navigation", { name: "화면" })).toBeVisible();

  await user.getByRole("link", { name: "비밀번호 바꾸기" }).click();
  await user.getByLabel("지금의 비밀번호").fill(CHOSEN);
  await user.getByLabel("새 비밀번호", { exact: true }).fill(`${CHOSEN}-둘째`);
  await user.getByLabel("새 비밀번호 한 번 더").fill(`${CHOSEN}-둘째`);
  await user.getByRole("button", { name: "비밀번호 바꾸기" }).click();
  await expect(user.getByRole("status")).toContainText("비밀번호를 바꿨습니다");
  // 이 로그인은 이어진다.
  await user.getByRole("link", { name: "조치" }).click();
  await expect(user.getByRole("heading", { name: "조치" })).toBeVisible();
});
