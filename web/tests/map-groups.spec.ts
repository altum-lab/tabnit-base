import { expect, test } from "./fixtures";

// D-41 수용 기준: 두 지도에서 개체를 상자로 묶어 보고 (Pack 이 정한 속성의 값의 단계, 그 안에 유형), 상자 하나만 남긴다
// (D7 4절 "지도의 묶음", D2 AD-565). 화면은 서버가 준 묶음의 값으로 상자에 놓을 뿐이다.
//
// 자료는 서버의 시험용 실행이 넣는다 (E2eSeedData). e2e-compare 는 묶는 속성을 적지 않은 Pack (유형으로만 묶인다),
// e2e-demo-s5 는 제조 안전 Pack 의 사본 (단계 둘)이다. 이 시험은 읽기만 한다.

type Node = { entityId: string; entity: { entityTypeLabel: string }; groups: (string | null)[] };
type Answer = { grouped: boolean; groupLevels: number; nodes: Node[]; edges: { id: string }[] };

function overview(page: import("@playwright/test").Page) {
  return page.getByRole("region", { name: "Pack 전체 보기" });
}

async function openWhole(page: import("@playwright/test").Page, packId: string, asOf: string) {
  await page.goto("/relations");
  await page.getByLabel("조회 시점").fill(asOf);
  await overview(page).getByLabel("전체를 볼 Pack").selectOption(packId);
  await overview(page).getByRole("button", { name: "전체 지도 보기" }).click();
  await expect(overview(page).getByTestId("pack-map")).toHaveAttribute("data-pack-id", packId);
}

test("묶는 속성을 적지 않은 Pack 의 전체 지도는 유형의 상자로 묶이고, 상자 하나만 남기면 그 개체만 그린다", async ({ page, request }) => {
  const answer = (await (
    await request.get("/api/v1/pack-relation-map", { params: { packId: "e2e-compare", asOf: "2026-03-01" } })
  ).json()) as Answer;
  expect(answer.grouped).toBe(false);
  expect(answer.groupLevels).toBe(0);
  const types = [...new Set(answer.nodes.map((node) => node.entity.entityTypeLabel))];

  await openWhole(page, "e2e-compare", "2026-03-01");
  await overview(page).getByRole("radio", { name: "묶음" }).check();
  const drawing = overview(page).getByTestId("grouped-map");
  await expect(drawing).toHaveAttribute("data-levels", "0");
  // 상자는 유형마다 하나이고, 상자에 든 노드의 수는 서버의 답에서 그 유형인 것의 수다.
  await expect(drawing.locator("g[data-box-id]")).toHaveCount(types.length);
  for (const type of types) {
    const count = answer.nodes.filter((node) => node.entity.entityTypeLabel === type).length;
    await expect(drawing.locator(`g[data-box-id='${JSON.stringify([type])}']`)).toHaveAttribute("data-box-nodes", String(count));
  }
  await expect(drawing.locator("g[data-node-id]")).toHaveCount(answer.nodes.length);

  // 격리: 목록의 단추로 한 유형만 남긴다. 다시 누르거나 "모두 보기"로 푼다.
  const first = types[0] ?? "";
  const kept = answer.nodes.filter((node) => node.entity.entityTypeLabel === first).length;
  const list = overview(page).getByTestId("map-groups");
  await list.locator(`li[data-box-id='${JSON.stringify([first])}']`).getByRole("button", { name: "이 묶음만 보기" }).click();
  await expect(overview(page).getByTestId("map-isolated")).toContainText(first);
  await expect(drawing.locator("g[data-node-id]")).toHaveCount(kept);
  await expect(drawing.locator("g[data-box-id]")).toHaveCount(1);
  await list.getByRole("button", { name: "모두 보기" }).click();
  await expect(drawing.locator("g[data-node-id]")).toHaveCount(answer.nodes.length);

  // 3D 상자 (카드 D-42): 평면의 그림과 같은 상자와 노드다. 격리는 목록의 단추로 한다.
  await overview(page).getByRole("checkbox", { name: "3D 상자로 보기" }).check();
  const solid = overview(page).getByTestId("grouped-map-3d");
  await expect(solid).toBeVisible();
  await expect(solid.locator("canvas")).toBeVisible();
  await expect(solid).toHaveAttribute("data-boxes", String(types.length));
  await expect(solid).toHaveAttribute("data-nodes", String(answer.nodes.length));
  await expect(drawing).toHaveCount(0);
  await list.locator(`li[data-box-id='${JSON.stringify([first])}']`).getByRole("button", { name: "이 묶음만 보기" }).click();
  await expect(solid).toHaveAttribute("data-boxes", "1");
  await expect(solid).toHaveAttribute("data-nodes", String(kept));
  await list.getByRole("button", { name: "모두 보기" }).click();
  await overview(page).getByRole("checkbox", { name: "3D 상자로 보기" }).uncheck();
  await expect(drawing).toBeVisible();
});

test("Pack 이 묶는 속성을 적었으면 개체 하나의 둘레의 지도가 그 값의 상자로 묶이고 값이 없는 개체는 공통에 놓인다", async ({ page, request }) => {
  // 묶음의 값이 있는 개체를 서버의 답에서 고른다 (값을 시험에 적어 두지 않는다).
  const whole = (await (
    await request.get("/api/v1/pack-relation-map", { params: { packId: "e2e-demo-s5", asOf: "2026-12-01" } })
  ).json()) as Answer;
  expect(whole.groupLevels).toBe(2);
  const center = whole.nodes.find((node) => node.groups[0] !== null && node.groups[1] !== null);
  expect(center, "묶음의 값이 있는 개체가 지도에 있어야 한다").toBeTruthy();
  const around = (await (
    await request.get("/api/v1/relation-map", { params: { entityId: center!.entityId, asOf: "2026-12-01" } })
  ).json()) as Answer;
  expect(around.groupLevels).toBe(2);

  await page.goto(`/relations?entityId=${encodeURIComponent(center!.entityId)}&asOf=2026-12-01`);
  const map = page.getByTestId("relation-map");
  await expect(map).toHaveAttribute("data-center", center!.entityId);
  await map.getByRole("radio", { name: "묶음" }).check();
  const drawing = map.getByTestId("grouped-map");
  await expect(drawing).toHaveAttribute("data-levels", "2");
  await expect(drawing.locator("g[data-node-id]")).toHaveCount(around.nodes.length);
  // 바깥 상자: 서버의 답의 첫 단계의 값마다 하나. 값이 없는 것은 "공통"이다.
  const outer = [...new Set(around.nodes.map((node) => node.groups[0]))];
  await expect(drawing.locator('g[data-box-level="0"]')).toHaveCount(outer.length);
  for (const label of outer) {
    const count = around.nodes.filter((node) => node.groups[0] === label).length;
    await expect(drawing.locator(`g[data-box-level="0"][data-box-id='${JSON.stringify([label])}']`)).toHaveAttribute("data-box-nodes", String(count));
  }
  // 가운데 개체의 상자의 길: 바깥 값 › 안쪽 값 › 유형.
  const path = JSON.stringify([center!.groups[0], center!.groups[1], center!.entity.entityTypeLabel]);
  await expect(drawing.locator(`g[data-box-id='${path}']`)).toHaveCount(1);

  // 격리: 가운데 개체의 바깥 상자만 남긴다.
  await map.getByTestId("map-groups").locator(`li[data-box-id='${JSON.stringify([center!.groups[0]])}']`).getByRole("button", { name: "이 묶음만 보기" }).click();
  const kept = around.nodes.filter((node) => node.groups[0] === center!.groups[0]).length;
  await expect(drawing.locator("g[data-node-id]")).toHaveCount(kept);
  // 노드를 누르면 살펴보기에 나온다 (다른 그림과 같다).
  await drawing.locator(`g[data-node-id="${center!.entityId}"]`).click();
});
