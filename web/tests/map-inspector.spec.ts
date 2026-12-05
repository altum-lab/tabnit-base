import { expect, test } from "./fixtures";

// D-40 수용 기준 (D2 AD-558 의 (4)): 관계 지도에서 개체를 고르면 옆의 "살펴보기"에 그 개체가 나온다: 이름과 유형과 키,
// 조회 시점의 속성 값, 관계의 수와 앞의 몇 개, 그리고 가운데로 옮기기, 영향 범위 보기, 경로의 출발과 도착으로 넣기.
// 값은 서버가 준 그대로다 (getAttributeValuesAsOf, getRelationsAsOf): 화면이 세거나 고르지 않는다.
//
// 자료는 서버의 시험용 실행이 넣은 지어낸 값이다 (E2eSeedData 의 e2e-actions). 이 시험은 읽기만 한다.

const PACK = "e2e-actions";
const CENTER = `${PACK}|운영지침|G-01`;
const AS_OF = "2026-02-01";

test("지도에서 개체를 고르면 살펴보기에 그 개체의 값과 관계가 서버가 준 그대로 나온다", async ({ page, request }) => {
  await page.goto("/relations");
  await page.getByLabel("개체 id").fill(CENTER);
  await page.getByLabel("조회 시점").fill(AS_OF);
  await page.getByRole("button", { name: "조회" }).click();
  const map = page.getByTestId("relation-map");
  await expect(map).toBeVisible();
  const inspector = map.getByRole("complementary", { name: "살펴보기" });
  // 처음에는 가운데 개체다.
  await expect(inspector).toHaveAttribute("data-entity-id", CENTER);

  // 다른 노드를 고른다.
  const nodes = map.getByRole("list", { name: "지도의 노드" }).locator("li");
  const other = (await nodes.nth(1).getAttribute("data-node-id"))!;
  expect(other).not.toBe(CENTER);
  await nodes.nth(1).getByRole("button", { name: "살펴보기" }).click();
  await expect(inspector).toHaveAttribute("data-entity-id", other);
  await expect(inspector.getByTestId("entity-name")).not.toBeEmpty();

  // 속성 값: 서버가 준 수와 차례.
  const values = (await (await request.get("/api/v1/attribute-values", { params: { entityId: other, asOf: AS_OF } })).json()) as {
    values: { attributeName: string }[];
  };
  const shown = inspector.getByRole("table", { name: "속성 값" }).locator("tbody tr");
  if (values.values.length === 0) {
    await expect(inspector.getByTestId("inspector-values-empty")).toBeVisible();
  } else {
    expect(await shown.evaluateAll((rows) => rows.map((row) => row.getAttribute("data-value-attribute")))).toEqual(
      values.values.map((value) => value.attributeName),
    );
  }
  // 관계: 전체 수는 서버가 센 수다.
  const relations = (await (await request.get("/api/v1/relations", { params: { entityId: other, asOf: AS_OF, limit: "5" } })).json()) as {
    total: number;
    relations: { id: string }[];
  };
  await expect(inspector.getByTestId("inspector-relation-total")).toHaveText(String(relations.total));
  expect(
    await inspector
      .getByRole("list", { name: "관계" })
      .locator("li")
      .evaluateAll((items) => items.map((item) => item.getAttribute("data-relation-id"))),
  ).toEqual(relations.relations.map((relation) => relation.id));

  // 경로의 출발과 도착으로 넣는다.
  await inspector.getByRole("button", { name: "경로의 출발로" }).click();
  await expect(page.getByRole("region", { name: "경로 찾기" }).getByLabel("경로의 출발")).toHaveValue(other);

  // 가운데로 옮긴다: 지도가 그 개체로 다시 열리고 살펴보기도 그 개체다.
  await inspector.getByRole("button", { name: "가운데로" }).click();
  await expect(map).toHaveAttribute("data-center", other);
  await expect(inspector).toHaveAttribute("data-entity-id", other);
  // 가운데 개체에는 가운데로 옮기는 단추가 없다.
  await expect(inspector.getByRole("button", { name: "가운데로" })).toHaveCount(0);
});

test("살펴보기에서 영향 범위 보기를 누르면 그 개체로 영향을 물은 결과가 열린다", async ({ page }) => {
  await page.goto("/relations");
  await page.getByLabel("개체 id").fill(CENTER);
  await page.getByLabel("조회 시점").fill(AS_OF);
  await page.getByRole("button", { name: "조회" }).click();
  const inspector = page.getByTestId("relation-map").getByRole("complementary", { name: "살펴보기" });
  await expect(inspector).toHaveAttribute("data-entity-id", CENTER);

  await inspector.getByRole("link", { name: "영향 범위 보기" }).click();

  await expect(page).toHaveURL(/\/impact\?/);
  const asked = page.getByRole("region", { name: "개체로 영향 묻기" });
  await expect(asked.getByTestId("entity-impact")).toHaveAttribute("data-entity-id", CENTER);
  await expect(asked.getByTestId("entity-impact-as-of")).toHaveText(AS_OF);
  await expect(asked.getByLabel("출발 개체의 id")).toHaveValue(CENTER);
});
