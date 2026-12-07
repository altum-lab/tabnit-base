import { type Browser, expect as baseExpect, test as baseTest, type Page } from "@playwright/test";
import { E2E_OTHER_USER, login } from "./fixtures";

// E-25 수용 기준: 사용자취급설명서(docs/manual/user-guide.md)에 역할마다 하는 일이 화면의 차례대로 적혀 있고,
// 적힌 대로 따라 하면 된다.
//
// 역할을 하나만 가진 사용자 넷이 저마다 설명서의 자기 부를 차례대로 따라간다 (2부 데이터 관리자, 3부 현업 담당자,
// 4부 규칙 관리자, 5부 시스템 운영자). 누구나 하는 1부의 절은 넷에 나눠 한 번씩 따라간다. 설명서가 이름을 적은 칸, 단추,
// 표가 화면에 그 이름으로 있는지와, 적힌 차례대로 눌렀을 때 적힌 결과가 나오는지, 그 역할이 하지 못하는 일이 설명서가
// 적은 대로 보이는지 (보이지 않거나, 누르면 서버가 거부한다)를 본다. 화면의 이름을 바꾸면 이 시험이 깨진다: 그때 설명서도
// 함께 고친다.
//
// 사용자는 시험마다 새로 만든다: 네 역할을 모두 가진 시험용 사용자 (e2e-admin)가 사용자 화면에서 설명서 18절대로 만들고,
// 그 사람은 0절대로 임시 비밀번호로 로그인해 비밀번호를 바꾼다. 아이디와 비밀번호와 올리는 파일의 내용은 지어낸 값이다.
// 그 밖의 자료는 서버의 시험용 실행이 넣는다 (E2eSeedData).
//
// 차례대로 돈다: 현업 담당자가 결정하는 조치는 데이터 관리자가 올린 판에서 나온 것이다.
baseTest.describe.configure({ mode: "serial" });

const expect = baseExpect.configure({ soft: true });

const TEMPORARY = "지어낸-임시-비밀번호-설명서";
const CHOSEN = "스스로-정한-비밀번호-설명서";
const REFUSAL = "이 일을 할 권한이 없습니다";
const ROLES = ["데이터 관리자", "규칙 관리자", "현업 담당자", "시스템 운영자"];
const COMMON_MENU = ["대시보드", "변동 감지", "영향 범위", "조치", "관계 지도", "Pack 정의", "용어 사전", "데이터 계약"];

function nextDay(date: string) {
  const next = new Date(`${date}T00:00:00Z`);
  next.setUTCDate(next.getUTCDate() + 1);
  return next.toISOString().slice(0, 10);
}

function csv(title: string, cycle: number) {
  return Buffer.from(`지침번호,제목,점검주기일\nG-01,${title},${cycle}\n`, "utf-8");
}

// 메뉴로 화면을 옮기고, 그 화면이 뜬 것을 본 뒤에 다음을 한다 (앞 화면의 같은 이름의 칸을 건드리지 않게 한다).
async function go(page: Page, name: string) {
  await page.getByRole("navigation", { name: "화면" }).getByRole("link", { name }).click();
  await baseExpect(page.getByRole("heading", { level: 1, name })).toBeVisible();
}

// 메뉴는 로그인했는지를 서버에 물은 뒤에 뜬다: 뜬 것을 본 뒤에 읽는다.
async function menu(page: Page) {
  await baseExpect(page.getByRole("navigation", { name: "화면" }).getByRole("link").first()).toBeVisible();
  return page.getByRole("navigation", { name: "화면" }).getByRole("link").allInnerTexts();
}

// 0절: 다시 처리의 단추는 시스템 운영자에게만 보인다. 처리되지 않은 변동이 있는 Pack 에서 본다 (그 자리의 글은 그런
// 줄이 있을 때만 나온다). 1절: Pack 은 누구나 고른다.
async function seesNoReprocess(page: Page) {
  await go(page, "변동 감지");
  await page.getByLabel("Pack", { exact: true }).selectOption("e2e-failed");
  const unprocessed = page.getByRole("region", { name: "처리되지 않은 변동", exact: true });
  await baseExpect(unprocessed.getByTestId("reprocess-admin-only")).toHaveText(
    "Pack 이나 자료를 고친 뒤 시스템 운영자가 다시 처리할 수 있습니다.",
  );
  await expect(unprocessed.getByRole("button", { name: "다시 처리" })).toHaveCount(0);
}

// 0절: Pack 적재와 검증 질문 돌리기의 칸은 규칙 관리자에게만 보인다. 정의는 누구나 본다.
async function seesNoPackManagement(page: Page) {
  await go(page, "Pack 정의");
  await page.getByLabel("Pack", { exact: true }).selectOption("e2e-actions");
  await baseExpect(page.getByTestId("definition")).toBeVisible();
  await expect(page.getByRole("region", { name: "Pack 적재" })).toHaveCount(0);
  await expect(page.getByRole("region", { name: "검증 질문 돌리기" })).toHaveCount(0);
}

// 권한이 없어 서버가 거부한 시도를 한 사람. 시스템 운영자가 감사 기록에서 찾는다 (19절).
const refused: { loginId: string; target: string }[] = [];

/**
 * 그 역할 하나만 가진 사용자를 만들어 로그인한 화면을 준다.
 *
 * 18절 "사용자를 관리한다"의 만들기: 아이디와 임시 비밀번호를 적고 역할을 골라 만들기를 누른다.
 * 0절 "비밀번호": 임시 비밀번호로 처음 로그인하면 비밀번호를 바꾸는 화면만 보이고, 바꾸면 다른 화면이 열린다.
 */
// 화면에 칸이 없는 일을 주소로 직접 부르면 서버가 거부한다 (0절: 가리는 것은 편의이고 권한은 서버가 확인한다).
async function refusedByServer(page: Page, path: string) {
  const token = (await page.context().cookies()).find((cookie) => cookie.name === "XSRF-TOKEN");
  const response = await page.request.post(path, { data: {}, headers: { "X-XSRF-TOKEN": token!.value } });
  expect(response.status(), `${path} 를 직접 부르면 거부한다`).toBe(403);
  expect(((await response.json()) as { detail: string }).detail).toContain(REFUSAL);
}

async function signInAs(browser: Browser, baseURL: string | undefined, role: string) {
  const loginId = `guide-${ROLES.indexOf(role)}-${Date.now().toString(36)}`;
  const adminContext = await browser.newContext({ baseURL });
  await login(adminContext, E2E_OTHER_USER);
  const admin = await adminContext.newPage();
  await admin.goto("/users");
  const form = admin.getByRole("form", { name: "사용자 만들기" });
  await form.getByLabel("아이디").fill(loginId);
  await form.getByLabel("임시 비밀번호").fill(TEMPORARY);
  for (const candidate of ROLES) {
    await form.getByRole("checkbox", { name: new RegExp(`^${candidate}`) }).setChecked(candidate === role);
  }
  await form.getByRole("button", { name: "만들기" }).click();
  await baseExpect(admin.getByTestId("users-result")).toContainText(`사용자 ${loginId} 을(를) 만들었습니다`);
  await baseExpect(admin.locator(`tr[data-user-id="${loginId}"]`).getByTestId("user-role")).toHaveText(role);
  await adminContext.close();

  const context = await browser.newContext({ baseURL, locale: "ko-KR" });
  const page = await context.newPage();
  await page.goto("/changes");
  await baseExpect(page.getByRole("heading", { name: "로그인" })).toBeVisible();
  await page.getByLabel("아이디").fill(loginId);
  await page.getByLabel("비밀번호").fill(TEMPORARY);
  await page.getByRole("button", { name: "로그인" }).click();
  // 비밀번호를 바꾸는 화면만 보인다. 메뉴가 없다.
  await baseExpect(page.getByRole("heading", { level: 1, name: "비밀번호 바꾸기" })).toBeVisible();
  await baseExpect(page.getByRole("navigation", { name: "화면" })).toHaveCount(0);
  await page.getByLabel("지금의 비밀번호").fill(TEMPORARY);
  await page.getByLabel("새 비밀번호", { exact: true }).fill(CHOSEN);
  await page.getByLabel("새 비밀번호 한 번 더").fill(CHOSEN);
  await page.getByRole("button", { name: "비밀번호 바꾸기" }).click();
  await baseExpect(page.getByRole("navigation", { name: "화면" })).toBeVisible();
  // 0절: 위 띠의 아이디 옆에 가진 역할이 보인다. 위 띠에 수신함과 비밀번호 바꾸기가 있다.
  await baseExpect(page.getByTestId("session-user")).toHaveText(`${loginId} (${role})`);
  await expect(page.getByRole("link", { name: /^수신함/ }), "위 띠의 수신함").toBeVisible();
  await expect(page.getByRole("link", { name: "비밀번호 바꾸기" }), "위 띠의 비밀번호 바꾸기").toBeVisible();
  return { page, loginId, close: () => context.close() };
}

/** 8절의 칸을 채워 올리기까지 한다 (Pack, 입력 자료, 적용일, 파일). @return 넣은 적용일 */
async function fillUpload(page: Page, title: string, cycle: number) {
  await page.getByLabel("Pack").selectOption("e2e-changes");
  await page.getByLabel("입력 자료").selectOption("guideline");
  await baseExpect(page.getByTestId("latest-edition")).toBeVisible();
  const latest = page.getByTestId("latest-effective-date");
  const date = (await latest.count()) > 0 ? nextDay((await latest.textContent()) ?? "") : "2026-01-01";
  await page.getByLabel("적용일").fill(date);
  await page.getByLabel("파일").setInputFiles({ name: "지침.csv", mimeType: "text/csv", buffer: csv(title, cycle) });
  return date;
}

baseTest("2부 데이터 관리자: 판을 올리고 영향 범위를 본다 (7절, 8절, 1부의 2절)", async ({ browser, baseURL }) => {
  baseTest.setTimeout(120_000);
  const run = Date.now();
  const { page, loginId, close } = await signInAs(browser, baseURL, "데이터 관리자");

  // 0절. 메뉴: 감사 기록과 사용자는 시스템 운영자에게만 보인다.
  await page.goto("/changes");
  expect(await menu(page)).toEqual(COMMON_MENU);

  // 8절. 올리지 않고 돌려 본 뒤에 올린다: Pack, 입력 자료, 적용일, 파일.
  const first = await fillUpload(page, `설명서 따라가기 ${run}`, 30);
  await page.getByRole("button", { name: "올리지 않고 돌려 보기" }).click();
  await baseExpect(page.getByTestId("trial-outcome")).toBeVisible();
  await page.getByRole("button", { name: "올리기", exact: true }).click();
  await baseExpect(page.getByTestId("outcome")).toContainText(`적용일 ${first}`);
  // 고친 파일을 다음 날의 적용일로 한 번 더 올린다 (적용일은 앞 판보다 늦어야 한다).
  const second = nextDay(first);
  await page.getByLabel("적용일").fill(second);
  await page.getByLabel("파일").setInputFiles({ name: "지침 고침.csv", mimeType: "text/csv", buffer: csv(`설명서 따라가기 ${run}`, 14) });
  await page.getByRole("button", { name: "올리기", exact: true }).click();
  await baseExpect(page.getByTestId("outcome")).toContainText(`적용일 ${second}`);
  // 결과: 바뀐 항목. 변경은 무엇에서 무엇으로 바뀌었는지가 보인다.
  const changed = page.getByRole("table", { name: "바뀐 항목" }).locator('tbody tr[data-item-key="G-01"]');
  await baseExpect(changed).toContainText("변경");
  await expect(changed).toContainText("30");
  await expect(changed).toContainText("14");
  await expect(changed.getByRole("link", { name: "영향 범위 보기" })).toBeVisible();

  // 1부의 2절. 영향 범위: 변동 감지 화면에서 변동 하나를 골라 들어온다. 판의 적용일과 그 전날로 본 것이다.
  await changed.getByRole("link", { name: "영향 범위 보기" }).click();
  await baseExpect(page).toHaveURL(/\/impact\?/);
  await baseExpect(page.getByTestId("impact-total")).toBeVisible();
  await expect(page.getByTestId("impact-as-of-effective")).toHaveText(second);
  await expect(page.getByTestId("impact-as-of-previous")).toHaveText(first);
  // 영향 대상이 있는 변동으로 나머지를 본다 (방금 올린 판의 변동은 이어진 것이 없어 영향 대상이 없다).
  // 시험용 Pack 의 시나리오를 올려 둔 e2e-actions 의 변동이다: 조치 화면에서 그 변동의 조치로 들어가 영향 범위로 간다.
  const seeded = (
    (await (await page.request.get("/api/v1/actions", { params: { packId: "e2e-actions", limit: "200" } })).json()) as {
      actions: { changeEventId: string; appliesTo: string }[];
    }
  ).actions.find((action) => action.appliesTo === "IMPACT_TARGET")!;
  await page.goto(`/actions?${new URLSearchParams({ packId: "e2e-actions", status: "ALL", changeEventId: seeded.changeEventId })}`);
  await page.getByRole("link", { name: "이 변동의 영향 범위" }).click();
  await baseExpect(page.getByRole("table", { name: "영향 대상" })).toBeVisible();
  await expect(page.getByRole("table", { name: "유형별 수", exact: true })).toBeVisible();
  await expect(page.getByRole("table", { name: "깊이별 수", exact: true })).toBeVisible();
  const target = page.getByRole("table", { name: "영향 대상" }).locator("tbody tr[data-target-id]").first();
  await target.getByText("근거 경로 보기").click();
  await expect(target.getByTestId("path-basis")).toHaveText(/변동 (전|후)의 관계/);
  await expect(target.getByRole("link", { name: "관계 지도" })).toBeVisible();
  await expect(page.getByRole("group", { name: "영향 대상 내보내기" }).getByRole("button", { name: "CSV" })).toBeVisible();
  await expect(page.getByRole("group", { name: "영향 대상 내보내기" }).getByRole("button", { name: "JSON" })).toBeVisible();
  // 개체로 영향 묻기: id, 조회 시점, 전날, 최대 깊이, 영향 묻기.
  const asker = page.getByRole("region", { name: "개체로 영향 묻기" });
  await asker.getByLabel("출발 개체의 id").fill("e2e-changes|운영지침|G-01");
  await asker.getByLabel("조회 시점").fill(second);
  await asker.getByLabel("전날의 관계도 함께 따라간다").check();
  await asker.getByLabel("최대 깊이").fill("1");
  await asker.getByRole("button", { name: "영향 묻기" }).click();
  await baseExpect(asker.getByTestId("entity-impact")).toBeVisible();
  await expect(asker.getByTestId("entity-impact")).toContainText("저장하지 않습니다");

  // 0절과 10절의 끝. 조치는 보지만 결정하지 못한다: 상태를 바꾸는 칸이 없고 까닭이 적혀 있다 (카드 D-25).
  // 주소로 직접 불러도 서버가 거부하고 아무것도 바뀌지 않는다.
  await go(page, "조치");
  await page.getByLabel("Pack").selectOption("e2e-changes");
  await page.getByLabel("상태").selectOption({ label: "대기" });
  const row = page.getByRole("table", { name: "조치 목록" }).locator("tbody tr[data-action-id]").first();
  await baseExpect(row).toBeVisible();
  await row.getByRole("button", { name: "근거와 이력 보기" }).click();
  const panel = page.locator("[data-detail-of]").filter({ has: page.getByRole("region", { name: "이력" }) }).first();
  const actionId = await row.getAttribute("data-action-id");
  await expect(panel.getByTestId("decide-not-allowed")).toContainText("현업 담당자의 역할이 있는 사용자가 합니다");
  await expect(panel.getByRole("button", { name: "확정" })).toHaveCount(0);
  await expect(panel.getByTestId("assign-not-allowed")).toBeVisible();
  await refusedByServer(page, "/api/v1/action-decisions");
  refused.push({ loginId, target: "POST /api/v1/action-decisions" });
  // 아무것도 바뀌지 않았다: 화면의 줄도, 서버에 다시 물은 대기인 조치의 목록에도 그 조치가 그대로 있다.
  await expect(row.getByTestId("status")).toHaveText("대기");
  const pending = (await (
    await page.request.get("/api/v1/actions", { params: { packId: "e2e-changes", status: "PENDING", limit: "200" } })
  ).json()) as { actions: { id: string }[] };
  expect(pending.actions.map((action) => action.id), "거부된 조치는 서버에서도 대기다").toContain(actionId);

  // 0절. 데이터 관리자에게 보이지 않는 것: 다시 처리의 단추, Pack 적재와 검증 질문의 칸.
  await seesNoReprocess(page);
  await seesNoPackManagement(page);

  expect(baseTest.info().errors, "설명서와 화면이 다른 곳").toEqual([]);
  await close();
});

baseTest("3부 현업 담당자: 조치를 보류하고 확정하고 완료한다 (9절, 10절, 1부의 3절 ~ 5절)", async ({ browser, baseURL }) => {
  baseTest.setTimeout(120_000);
  const { page, loginId, close } = await signInAs(browser, baseURL, "현업 담당자");
  await page.goto("/actions");
  expect(await menu(page)).toEqual(COMMON_MENU);

  // 10절. 조치: Pack, 상태, 담당자로 거르고, 조치를 골라 근거와 이력을 보고 보류했다가 확정하고 완료한다.
  await page.getByLabel("Pack").selectOption("e2e-changes");
  expect(await page.getByLabel("상태").locator("option").allInnerTexts()).toEqual(
    baseExpect.arrayContaining(["대기", "보류", "확정", "완료", "반려", "철회", "전체"]),
  );
  expect(await page.getByLabel("담당자", { exact: true }).locator("option").allInnerTexts()).toEqual(
    baseExpect.arrayContaining(["전체", "내 조치", "미배정"]),
  );
  await page.getByLabel("상태").selectOption({ label: "대기" });
  const row = page.getByRole("table", { name: "조치 목록" }).locator("tbody tr[data-action-id]").first();
  await baseExpect(row, "데이터 관리자가 올린 판에서 나온 대기인 조치").toBeVisible();
  await row.getByRole("button", { name: "근거와 이력 보기" }).click();
  const panel = page.locator("[data-detail-of]").filter({ has: page.getByRole("region", { name: "이력" }) }).first();
  await baseExpect(panel).toBeVisible();
  // 대기인 조치의 단추: 확정, 보류, 반려, 철회.
  for (const name of ["확정", "보류", "반려", "철회"]) {
    await expect(panel.getByRole("button", { name, exact: true }), `대기인 조치의 단추: ${name}`).toBeVisible();
  }
  // 사유 없이 보류하면 서버가 알린다. 사유를 적으면 보류된다.
  await panel.getByRole("button", { name: "보류", exact: true }).click();
  await expect(panel.getByRole("alert")).toContainText("사유");
  await panel.getByLabel("사유").fill("설명서를 따라가는 시험이다");
  await panel.getByRole("button", { name: "보류", exact: true }).click();
  await baseExpect(row.getByTestId("status")).toHaveText("보류");
  // 보류한 조치는 뒤에 확정할 수 있고, 확정한 조치는 끝냈을 때 완료한다. 완료한 조치는 바꿀 수 없다.
  await panel.getByRole("button", { name: "확정", exact: true }).click();
  await baseExpect(row.getByTestId("status")).toHaveText("확정");
  await expect(panel.getByRole("button", { name: "확정", exact: true })).toHaveCount(0);
  await panel.getByRole("button", { name: "완료", exact: true }).click();
  await baseExpect(row.getByTestId("status")).toHaveText("완료");
  await expect(panel.getByTestId("action-final")).toContainText("완료 상태의 조치는 바꿀 수 없습니다");
  await expect(panel.getByRole("button")).toHaveCount(0);
  await expect(panel.getByRole("region", { name: "이력" })).toContainText(loginId);
  // 상태를 바꾼 뒤에는 목록을 다시 받아야 파일로 받을 수 있다.
  const exports = page.getByRole("group", { name: "조치 목록 내보내기" });
  await expect(exports.getByRole("button", { name: "CSV" })).toBeDisabled();
  await page.getByRole("button", { name: "목록 다시 받기" }).click();
  await expect(page.getByTestId("list-outdated")).toHaveCount(0);
  // 묶어 보기가 있다.
  await expect(page.getByLabel("묶어 보기")).toBeVisible();

  // 1부의 4절. 수신함: 위 띠에서 연다. 안 읽은 것만으로 거른다.
  await page.getByRole("link", { name: /^수신함/ }).click();
  await baseExpect(page.getByRole("heading", { level: 1, name: "수신함" })).toBeVisible();
  await expect(page.getByLabel("안 읽은 것만")).toBeVisible();

  // 1부의 5절. 관계 지도: 칸들과 개체 찾기, 지난 날짜.
  await go(page, "관계 지도");
  for (const name of ["개체 찾기", "경로 찾기", "Pack 전체 보기"]) {
    await expect(page.getByRole("region", { name, exact: true }), `관계 지도 화면의 칸: ${name}`).toBeVisible();
  }
  const picker = page.getByRole("region", { name: "개체 찾기" });
  await picker.getByLabel("Pack").selectOption("e2e-compare");
  await picker.getByLabel("검색어").fill("G-01");
  await picker.getByRole("button", { name: "찾기" }).click();
  await page.getByLabel("조회 시점").fill("2026-03-01");
  await picker.getByRole("table", { name: "찾은 개체" }).locator("tbody tr").first().getByRole("button", { name: "고르기" }).click();
  await baseExpect(page.getByTestId("relation-map")).toBeVisible();
  await expect(page.getByRole("radio", { name: "2D" })).toBeChecked();
  await expect(page.getByRole("radio", { name: "3D" })).toBeVisible();
  await expect(page.getByLabel("시점 막대")).toBeVisible();
  await expect(page.getByRole("group", { name: "보일 것" })).toBeVisible();
  await expect(page.getByLabel("깊이")).toBeVisible();
  // 지난 날짜의 상태: 값이 바뀐 날과 그 전날을 차례로 넣으면 같은 개체의 속성 값이 다르게 보인다.
  const values = page.getByRole("region", { name: "속성 값" });
  await baseExpect(values.getByTestId("entity-values")).toHaveAttribute("data-as-of", "2026-03-01");
  const onDay = await values.locator("tbody").innerText();
  await page.getByLabel("조회 시점").fill("2026-02-28");
  await page.getByRole("button", { name: "조회", exact: true }).click();
  await baseExpect(values.getByTestId("entity-values")).toHaveAttribute("data-as-of", "2026-02-28");
  expect(await values.locator("tbody").innerText()).not.toBe(onDay);
  await expect(page.getByRole("group", { name: "관계 목록 내보내기" }).or(page.getByText("이 조회 시점에 유효한 관계가 없습니다")).first()).toBeVisible();

  // 0절과 8절의 끝. 판은 올리지 못한다: 올리는 칸이 없고 까닭이 적혀 있다 (카드 D-25). 주소로 직접 불러도 서버가 거부한다.
  await go(page, "변동 감지");
  const latestEdition = async () => {
    const packs = (await (await page.request.get("/api/v1/packs")).json()) as {
      packs: { packId: string; inputSources: { inputSourceId: string; latestEdition: unknown }[] }[];
    };
    const source = packs.packs.find((pack) => pack.packId === "e2e-changes")!.inputSources.find((one) => one.inputSourceId === "guideline")!;
    return JSON.stringify(source.latestEdition);
  };
  const editionBefore = await latestEdition();
  await page.getByLabel("Pack", { exact: true }).selectOption("e2e-changes");
  await expect(page.getByTestId("upload-not-allowed")).toContainText("데이터 관리자의 역할이 있는 사용자가 합니다");
  await expect(page.getByRole("button", { name: "올리기", exact: true })).toHaveCount(0);
  await expect(page.getByRole("button", { name: "올리지 않고 돌려 보기" })).toHaveCount(0);
  await refusedByServer(page, "/api/v1/editions");
  await expect(page.getByTestId("outcome")).toHaveCount(0);
  refused.push({ loginId, target: "POST /api/v1/editions" });
  // 아무것도 올라가지 않았다: 서버에 다시 물어도 그 입력 자료의 가장 새 판이 그대로다.
  expect(await latestEdition()).toBe(editionBefore);

  // 0절. 현업 담당자에게 보이지 않는 것: 다시 처리의 단추, Pack 적재와 검증 질문의 칸.
  await seesNoReprocess(page);
  await seesNoPackManagement(page);

  expect(baseTest.info().errors, "설명서와 화면이 다른 곳").toEqual([]);
  await close();
});

baseTest("4부 규칙 관리자: Pack 을 적재하고 검증 질문을 돌린다 (11절 ~ 14절, 1부의 6절)", async ({ browser, baseURL }) => {
  baseTest.setTimeout(120_000);
  const { page, close } = await signInAs(browser, baseURL, "규칙 관리자");
  await page.goto("/pack-definition");
  // (카드 B-38 이 "규칙 워크벤치"를 더했다: Pack 관리 권한이 있는 사람에게만 보인다. 설명서의 메뉴의 줄도 함께 고쳤다.)
  expect(await menu(page)).toEqual([...COMMON_MENU.slice(0, 6), "규칙 워크벤치", ...COMMON_MENU.slice(6)]);

  // 12절. Pack 을 적재한다: 서버에 둔 Pack, 적재, 틀린 Pack 은 문제를 모두 보인다, 다시 적재는 확인을 받는다.
  const loader = page.getByRole("region", { name: "Pack 적재" });
  await loader.getByLabel("서버에 둔 Pack").selectOption("e2e-broken");
  await loader.getByRole("button", { name: "적재", exact: true }).click();
  await baseExpect(loader.getByRole("alert")).toContainText("적재하지 않았습니다");
  await expect(loader.getByRole("list", { name: "Pack 의 문제" }).locator("li").first()).toBeVisible();
  await loader.getByLabel("서버에 둔 Pack").selectOption("e2e-loadable");
  await loader.getByRole("button", { name: "적재", exact: true }).click();
  const confirm = loader.getByRole("button", { name: "다시 적재" });
  if (await loader.locator('option[data-pack-id="e2e-loadable"][data-loaded="true"]').count()) {
    await baseExpect(loader.getByTestId("reload-confirm")).toContainText("이미 적재된 Pack");
    await confirm.click();
  }
  await baseExpect(loader.getByTestId("load-result")).toContainText("e2e-loadable");
  await baseExpect(page.getByTestId("definition")).toHaveAttribute("data-pack-id", "e2e-loadable");
  await expect(loader.locator('option[data-pack-id="e2e-loadable"]')).toContainText("(적재됨)");

  // 1부의 6절. Pack 정의: 고르면 정한 것이 보이고, 고칠 수 없다. 언제 적재한 정의인지와 버전, 적재 이력이 보인다.
  await page.getByLabel("Pack", { exact: true }).selectOption("e2e-actions");
  await baseExpect(page.getByTestId("definition")).toHaveAttribute("data-pack-id", "e2e-actions");
  for (const name of ["개체 유형", "속성", "관계 유형", "입력 자료와 매핑", "규칙"]) {
    await expect(page.getByRole("table", { name, exact: true }), `Pack 정의의 표: ${name}`).toBeVisible();
  }
  await expect(page.getByRole("heading", { name: "제약" })).toBeVisible();
  await expect(page.getByTestId("definition-loaded-at")).toBeVisible();
  await expect(page.getByTestId("pack-version")).toBeVisible();
  await expect(page.getByRole("heading", { name: "적재 이력" })).toBeVisible();

  // 1부의 6절의 "용어 사전": Pack 을 고르면 한 표에 종류, 이름표, 이름, 뜻이 보이고, 찾을 글자를 적으면 그 글자가 든 줄만 남는다.
  await go(page, "용어 사전");
  await page.getByLabel("Pack", { exact: true }).selectOption("e2e-actions");
  const terms = page.getByRole("table", { name: "용어" });
  for (const column of ["종류", "이름표", "이름", "뜻"]) {
    await expect(terms.getByRole("columnheader", { name: column, exact: true }), `용어 사전의 칸: ${column}`).toBeVisible();
  }
  const termsBefore = await terms.locator("tbody tr").count();
  await page.getByLabel("찾을 글자").fill("관계 유형");
  await baseExpect(page.getByTestId("glossary-shown")).toBeVisible();
  const termsAfter = await terms.locator("tbody tr").count();
  expect(termsAfter, "찾을 글자를 적으면 줄이 준다").toBeLessThan(termsBefore);
  expect(termsAfter, "찾은 줄이 있다").toBeGreaterThan(0);
  await go(page, "Pack 정의");

  // 14절. 검증 질문을 돌린다.
  await page.getByLabel("Pack", { exact: true }).selectOption("e2e-verified");
  const runner = page.getByRole("region", { name: "검증 질문 돌리기" });
  await runner.getByRole("button", { name: "검증 질문 돌리기" }).click();
  await baseExpect(runner.getByTestId("verification-summary")).toBeVisible();
  await expect(runner.getByTestId("verification-summary")).toContainText("두 번 물은 결과가 같습니다");
  await expect(runner.getByRole("table", { name: "질문마다의 결과" })).toBeVisible();

  // 13절. 규칙을 돌려 본다: 변동 감지 화면의 "변동 이벤트" 목록의 줄에 단추가 있다.
  await go(page, "변동 감지");
  await page.getByLabel("Pack", { exact: true }).selectOption("e2e-actions");
  const events = page.getByRole("table", { name: "변동 이벤트" });
  await baseExpect(events).toBeVisible();
  await expect(events.locator("tbody tr").first().getByRole("button", { name: "규칙 돌려 보기" })).toBeVisible();
  // 0절. 줄의 철회는 누구나 눌러 지금의 상태를 보지만, 사유의 칸과 철회하는 단추는 시스템 운영자에게만 보인다.
  await events.locator("tbody tr").filter({ has: page.getByRole("button", { name: "철회", exact: true }) }).first()
    .getByRole("button", { name: "철회", exact: true }).click();
  const withdrawal = page.locator("[data-withdrawal-of]");
  await baseExpect(withdrawal.getByTestId("withdrawal-status")).toBeVisible();
  await expect(withdrawal.getByTestId("withdrawal-admin-only")).toHaveText("변동을 철회하거나 되돌리는 것은 시스템 운영자가 합니다.");
  await expect(withdrawal.getByLabel("사유")).toHaveCount(0);
  await expect(withdrawal.getByRole("button", { name: "이 변동을 철회하기" })).toHaveCount(0);
  // 0절. 규칙 관리자에게 보이지 않는 것: 다시 처리의 단추.
  await seesNoReprocess(page);

  expect(baseTest.info().errors, "설명서와 화면이 다른 곳").toEqual([]);
  await close();
});

baseTest("5부 시스템 운영자: 다시 처리하고, 사용자와 감사 기록을 본다 (15절 ~ 19절, 1부의 1절)", async ({ browser, baseURL }) => {
  baseTest.setTimeout(120_000);
  const { page, loginId, close } = await signInAs(browser, baseURL, "시스템 운영자");

  // 0절. 시스템 운영자에게는 감사 기록과 사용자의 메뉴가 더 보인다.
  await page.goto("/changes");
  // (카드 E-36 이 "백업"을 더했다: 설명서의 메뉴의 줄도 함께 고쳤다.)
  expect(await menu(page)).toEqual([...COMMON_MENU, "감사 기록", "사용자", "소스", "모의 발송함", "백업"]);
  // (규칙 워크벤치는 Pack 관리 권한의 메뉴다: 시스템 운영자에게는 보이지 않는다.)

  // 1부의 1절. 변동 감지 화면의 칸.
  await page.getByLabel("Pack", { exact: true }).selectOption("e2e-failed");
  for (const name of ["처리되지 않은 변동", "제약의 위반", "지난 판", "두 판의 비교", "변동 이벤트"]) {
    await expect(page.getByRole("region", { name, exact: true }), `변동 감지 화면의 칸: ${name}`).toBeVisible();
  }

  // 16절. 처리되지 않은 변동을 다시 처리한다.
  await page.getByRole("button", { name: "다시 처리" }).click();
  await baseExpect(page.getByTestId("reprocess-result")).toContainText("다시 처리했습니다");
  await expect(page.getByTestId("reprocess-result")).toContainText(/처리됨 \d+건, 다시 실패 \d+건/);

  // 17절. 변동을 철회한다: 변동 이벤트의 줄의 철회를 누르면 지금 상태와 조치의 수, 사유, 철회하기가 나온다.
  // 실제로 철회하지는 않는다 (다른 시험의 자료다).
  await page.getByLabel("Pack", { exact: true }).selectOption("e2e-actions");
  const events = page.getByRole("table", { name: "변동 이벤트" });
  await baseExpect(events).toBeVisible();
  await events.locator("tbody tr").filter({ has: page.getByRole("button", { name: "철회", exact: true }) }).first()
    .getByRole("button", { name: "철회", exact: true }).click();
  const withdrawal = page.locator("[data-withdrawal-of]");
  await baseExpect(withdrawal.getByTestId("withdrawal-status")).toBeVisible();
  await expect(withdrawal.getByTestId("withdrawal-counts")).toBeVisible();
  await expect(withdrawal.getByLabel("사유")).toBeVisible();
  await expect(withdrawal.getByRole("button", { name: "이 변동을 철회하기" })).toBeVisible();

  // 0절. 시스템 운영자에게 보이지 않는 것: Pack 적재와 검증 질문의 칸.
  await seesNoPackManagement(page);

  // 18절. 사용자를 관리한다: 만들기의 칸 (아이디, 임시 비밀번호, 역할 넷, 만들기)과 목록.
  await go(page, "사용자");
  const creating = page.getByRole("form", { name: "사용자 만들기" });
  for (const label of ["아이디", "임시 비밀번호"]) {
    await expect(creating.getByLabel(label), `사용자 만들기의 칸: ${label}`).toBeVisible();
  }
  for (const role of ROLES) {
    await expect(creating.getByRole("checkbox", { name: new RegExp(`^${role}`) }), `고를 역할: ${role}`).toBeVisible();
  }
  await expect(creating.getByRole("button", { name: "만들기" })).toBeVisible();
  const users = page.getByRole("table", { name: "사용자 목록" });
  await baseExpect(users).toBeVisible();
  // 나 자신의 줄에는 역할 바꾸기만 있다 (역할을 더할 수 있다. 사용자를 관리하는 역할을 빼는 것은 서버가 거부한다).
  const mine = users.locator(`tr[data-user-id="${loginId}"]`);
  await expect(mine.getByRole("button"), "나 자신의 줄의 단추").toHaveCount(1);
  await expect(mine.getByRole("button", { name: "역할 바꾸기" })).toBeVisible();
  await expect(mine.getByTestId("user-role")).toHaveText("시스템 운영자");
  // 다른 사람의 줄에는 설명서가 적은 일의 단추가 있다.
  const other = users.locator('tr[data-user-id="e2e-officer"]');
  await expect(other.getByTestId("user-role")).toHaveText("데이터 관리자, 현업 담당자");
  for (const name of ["역할 바꾸기", "비밀번호 다시 정하기", "쓰지 않음으로"]) {
    await expect(other.getByRole("button", { name }), `사용자의 줄의 단추: ${name}`).toBeVisible();
  }

  // 19절. 감사 기록: 누가, 무엇을, 결과, 시작 날짜, 끝 날짜. 막힌 시도는 accessDenied 로 찾는다.
  await go(page, "감사 기록");
  await baseExpect(page.getByRole("table", { name: "감사 기록" })).toBeVisible();
  for (const label of ["누가", "무엇을", "결과", "시작 날짜", "끝 날짜"]) {
    await expect(page.getByLabel(label, { exact: true }), `감사 기록의 칸: ${label}`).toBeVisible();
  }
  await expect(page.getByTestId("audit-filter-hint")).toContainText("accessDenied");
  await expect(page.getByRole("button", { name: "감사 기록 검증" })).toBeVisible();
  // 방금 다시 처리한 것이 내 아이디로 남아 있다. 처리에 들어간 요청은 두 줄이다: 시작과 결과.
  await page.getByLabel("누가", { exact: true }).fill(loginId);
  await page.getByLabel("무엇을", { exact: true }).fill("reprocessChanges");
  await page.getByRole("button", { name: "찾기" }).click();
  const rows = page.getByRole("table", { name: "감사 기록" }).locator("tbody tr");
  await baseExpect(rows.first()).toContainText(loginId);
  expect(await rows.count()).toBeGreaterThanOrEqual(2);
  // 0절과 19절: 권한이 없어 서버가 거부한 시도가 그 사람의 아이디와 accessDenied 로 남고, 어느 주소였는지가 대상에 있다.
  // 앞의 두 시험 (데이터 관리자의 조치 확정, 현업 담당자의 판 올리기)이 주소로 직접 부른 것이다.
  expect(refused.length, "앞의 시험이 거부된 시도를 남겼다").toBe(2);
  for (const attempt of refused) {
    await page.getByLabel("누가", { exact: true }).fill(attempt.loginId);
    await page.getByLabel("무엇을", { exact: true }).fill("accessDenied");
    await page.getByRole("button", { name: "찾기" }).click();
    await baseExpect(rows.first()).toContainText(attempt.loginId);
    await expect(rows.first()).toContainText("accessDenied");
    await expect(rows.first()).toContainText(attempt.target);
  }

  expect(baseTest.info().errors, "설명서와 화면이 다른 곳").toEqual([]);
  await close();
});
