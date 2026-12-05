import { expect, test } from "./fixtures";

// D-38 수용 기준 (D2 AD-558 의 (2)): 어느 화면에서든 위 띠의 칸에서 개체를 키와 이름으로 찾고, 고르면 그 개체의 관계 지도가
// 열린다. 후보와 차례는 서버의 searchEntities 가 준 그대로다.
//
// 자료는 서버의 시험용 실행이 넣은 지어낸 값이다 (E2eSeedData 의 e2e-actions). 이 시험은 읽기만 한다.

const PACK = "e2e-actions";

test("위 띠의 칸에서 개체를 찾아 고르면 그 개체의 관계 지도가 열린다", async ({ page, request }) => {
  await page.goto("/actions");
  const search = page.getByRole("search", { name: "개체 찾기" });
  // 칸에 들어오면 Pack 의 목록을 받는다.
  await search.getByLabel("개체 찾기").click();
  await search.getByLabel("찾을 곳").selectOption(PACK);
  await search.getByLabel("개체 찾기").fill("지원");

  const answer = (await (await request.get("/api/v1/entities", { params: { packId: PACK, q: "지원", limit: "8" } })).json()) as {
    total: number;
    entities: { entityId: string }[];
  };
  expect(answer.entities.length).toBeGreaterThan(1);
  const options = search.getByRole("listbox", { name: "찾은 개체" }).getByRole("option");
  await expect(options).toHaveCount(answer.entities.length);
  // 서버가 준 후보와 차례 그대로다.
  expect(await options.evaluateAll((items) => items.map((item) => item.getAttribute("data-entity-id")))).toEqual(
    answer.entities.map((entity) => entity.entityId),
  );
  await expect(search.getByTestId("global-search-total")).toContainText(`${answer.total}`);

  // 고르면 관계 지도로 간다. 그 개체가 가운데다.
  const picked = answer.entities[1]!.entityId;
  await options.nth(1).click();
  await expect(page).toHaveURL(/\/relations\?entityId=/);
  await expect(page.getByTestId("relation-map")).toHaveAttribute("data-center", picked);
  // 고른 뒤에는 후보가 닫힌다.
  await expect(search.getByRole("listbox", { name: "찾은 개체" })).toHaveCount(0);

  // 관계 지도를 보고 있을 때 다른 개체를 골라도 그 개체로 바뀐다.
  await search.getByLabel("개체 찾기").fill("지원");
  const other = answer.entities[0]!.entityId;
  await search.getByRole("listbox", { name: "찾은 개체" }).getByRole("option").nth(0).click();
  await expect(page.getByTestId("relation-map")).toHaveAttribute("data-center", other);
});

test("맞는 개체가 없으면 없다고 알리고, 서버가 답하지 않으면 그 사실을 알린다", async ({ page }) => {
  await page.goto("/glossary");
  const search = page.getByRole("search", { name: "개체 찾기" });
  await search.getByLabel("개체 찾기").click();
  await search.getByLabel("찾을 곳").selectOption(PACK);
  await search.getByLabel("개체 찾기").fill("세상에 없는 이름의 개체");
  await expect(search.getByTestId("global-search-empty")).toContainText("맞는 개체가 없습니다");

  await page.route("**/api/v1/entities?*", (route) => route.abort());
  await search.getByLabel("개체 찾기").fill("지원");
  await expect(search.getByRole("alert")).toContainText("서버에 연결하지 못했습니다");
  await page.unrouteAll({ behavior: "ignoreErrors" });
});
