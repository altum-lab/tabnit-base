import type { APIRequestContext } from "@playwright/test";
import { expect, test } from "./fixtures";

// D-36 수용 기준: 개체의 관계를 보는 화면에서 관계를 끝내고, 등록이 끝내 막아 둔 대상을 파일에 맡기고, 새 관계를 등록한다
// (D7 4절 "관계 등록", "관계 끝내기", D2 AD-535, AD-537, AD-538).
//
// 서버의 시험용 실행이 적재해 둔 Pack (e2e-quality: 시험용 Pack 의 사본)에 한다. 그 Pack 의 관계 유형 "지침적용"은
// 운영지침에서 의료사업으로 간다. 개체는 이 시험이 API 로 등록한다: 키와 값은 지어낸 것이고 실행마다 다르다.
// 등록의 적용일은 앞 등록보다 앞설 수 없으므로, 그 Pack 의 직접 등록의 마지막 날 다음 날부터 쓴다 (띄워 둔 서버를 다시 써도 된다).

const PACK_ID = "e2e-quality";

function plusDays(date: string, days: number) {
  const next = new Date(`${date}T00:00:00Z`);
  next.setUTCDate(next.getUTCDate() + days);
  return next.toISOString().slice(0, 10);
}

// 그 Pack 의 직접 등록의 판 가운데 가장 늦은 적용일의 다음 날.
async function firstFreeDate(request: APIRequestContext) {
  let latest = "2026-01-01";
  for (let offset = 0; ; offset += 200) {
    const response = await request.get("/api/v1/editions", { params: { packId: PACK_ID, offset, limit: 200 } });
    expect(response.status()).toBe(200);
    const body = (await response.json()) as { total: number; editions: { inputSourceId: string; effectiveDate: string }[] };
    for (const edition of body.editions) {
      if (edition.inputSourceId.startsWith("direct") && edition.effectiveDate > latest) {
        latest = edition.effectiveDate;
      }
    }
    if (offset + body.editions.length >= body.total || body.editions.length === 0) {
      return plusDays(latest, 1);
    }
  }
}

test("관계를 끝내고, 막힌 대상을 파일에 맡기고, 새 관계를 등록한다", async ({ page, request }) => {
  const run = Date.now();
  const guideline = `RE-${run}-G`;
  const first = `RE-${run}-P1`;
  const second = `RE-${run}-P2`;
  const day1 = await firstFreeDate(request);
  const day2 = plusDays(day1, 1);
  const day3 = plusDays(day1, 2);
  for (const key of [first, second]) {
    const made = await request.post("/api/v1/entities", {
      data: { packId: PACK_ID, entityType: "의료사업", key, values: { 사업명: `지어낸 사업 ${key}` }, effectiveDate: day1 },
    });
    expect(made.status(), await made.text()).toBe(201);
  }
  const made = await request.post("/api/v1/entities", {
    data: {
      packId: PACK_ID,
      entityType: "운영지침",
      key: guideline,
      values: { 지침제목: `지어낸 지침 ${run}` },
      relations: [
        { relationType: "지침적용", from: { entityType: "운영지침", key: guideline }, to: { entityType: "의료사업", key: first } },
      ],
      effectiveDate: day1,
    },
  });
  expect(made.status(), await made.text()).toBe(201);
  const entityId = `${PACK_ID}|운영지침|${guideline}`;

  await page.goto("/relations");
  await page.getByLabel("개체 id").fill(entityId);
  await page.getByLabel("조회 시점").fill(day2);
  await page.getByRole("button", { name: "조회" }).click();
  const editing = page.getByTestId("relation-editing");
  await expect(editing).toBeVisible();
  await expect(editing.getByTestId("blocked-empty")).toBeVisible();

  // 끝낸다: 조회 시점의 날로. 끝낸 관계가 결과에 보이고, 목록에서 빠지고, 막힌 대상에 나온다.
  const row = editing.getByRole("table", { name: "끝낼 수 있는 관계" }).locator("tbody tr", { hasText: first });
  await row.getByRole("button", { name: "끝내기" }).click();
  await expect(editing.getByTestId("relation-editing-result")).toContainText("끝냈습니다");
  await expect(editing.getByTestId("relation-editing-result")).toContainText(day2);
  await expect(page.getByText("이 조회 시점에 유효한 관계가 없습니다.")).toBeVisible();
  const blocked = editing.getByRole("table", { name: "등록이 끝내 막아 둔 관계" }).locator("tbody tr", { hasText: first });
  await expect(blocked).toContainText(day2);

  // 파일에 맡긴다: 막힌 대상에서 빠진다.
  await blocked.getByRole("button", { name: "파일에 맡기기" }).click();
  await expect(editing.getByTestId("relation-editing-result")).toContainText("파일에 맡겼습니다");
  await expect(editing.getByTestId("blocked-empty")).toBeVisible();

  // 새 관계를 등록한다: 이 개체에서 나가는 지침적용, 둘째 사업으로, 그 다음 날부터.
  await page.getByLabel("조회 시점").fill(day3);
  await page.getByRole("button", { name: "조회" }).click();
  await editing.getByLabel("관계 유형").selectOption("지침적용");
  await editing.getByLabel("방향").selectOption("OUT");
  await editing.getByLabel("반대쪽 개체의 유형").selectOption("의료사업");
  await editing.getByLabel("반대쪽 개체의 키").fill(second);
  await editing.getByRole("button", { name: "관계 등록" }).click();
  await expect(editing.getByTestId("relation-editing-result")).toContainText("등록했습니다");
  const listed = page.getByRole("table", { name: "관계 목록" }).locator("tbody tr");
  await expect(listed).toHaveCount(1);
  await expect(listed.first()).toContainText(second);
  await expect(listed.first()).toContainText(day3);

  // 틀린 등록은 서버의 문구를 그대로 보인다: 없는 개체. 등록한 뒤에는 칸이 비어 있으므로 다시 고른다.
  await editing.getByLabel("관계 유형").selectOption("지침적용");
  await editing.getByLabel("반대쪽 개체의 유형").selectOption("의료사업");
  await editing.getByLabel("반대쪽 개체의 키").fill(`RE-${run}-없음`);
  await editing.getByRole("button", { name: "관계 등록" }).click();
  await expect(editing.getByRole("alert")).toContainText("개체가 없습니다");
});
