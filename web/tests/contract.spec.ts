import { readFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { expect, test } from "./fixtures";

// 데이터 계약 화면 (카드 I-12, D7 9절 "데이터 계약", D2 AD-578): 제품의 규격을 보이고, 올린 규격과 견준 판정과 영향을
// 서버가 준 그대로 보인다. 올리는 규격은 저장소의 규격 파일에서 필드 하나를 고친 것이다 (값을 시험에 적어 두지 않는다).

const SPEC = resolve(dirname(fileURLToPath(import.meta.url)), "../../docs/api/openapi.yaml");
const MARKER = "        firstSignedId:\n";

test("제품의 규격의 버전과 주소가 보이고, 같은 규격을 올리면 통과다", async ({ page, request }) => {
  const contract = (await (await request.get("/api/v1/api-contract")).json()) as { version: string; operationCount: number };

  await page.goto("/contract");
  await expect(page.getByRole("heading", { level: 1, name: "데이터 계약" })).toBeVisible();
  const overview = page.getByTestId("contract-overview");
  await expect(overview).toContainText(`버전 ${contract.version}`);
  await expect(overview).toContainText(`주소 ${contract.operationCount}개`);
  await expect(overview.getByRole("link", { name: "규격의 파일 내려받기" })).toHaveAttribute("href", "/api/v1/api-contract-file");
  await page.getByText("주소의 목록 보기").click();
  await expect(page.getByRole("table", { name: "규격의 주소" }).locator("tbody tr")).toHaveCount(contract.operationCount);

  // 파일을 고르기 전에는 견줄 수 없다.
  await expect(page.getByRole("button", { name: "견주기" })).toBeDisabled();
  await page.getByLabel("새 규격").setInputFiles({ name: "same.yaml", mimeType: "application/yaml", buffer: readFileSync(SPEC) });
  await page.getByRole("button", { name: "견주기" }).click();
  const verdict = page.getByTestId("contract-verdict");
  await expect(verdict).toContainText("통과");
  await expect(verdict).toContainText("바뀐 것 0");
  await expect(page.getByRole("table", { name: "바뀐 것" })).toHaveCount(0);
});

test("응답의 필드를 뺀 규격을 올리면 경고와 그 주소를 부르는 화면이 보인다", async ({ page }) => {
  const product = readFileSync(SPEC, "utf8");
  expect(product).toContain(MARKER);
  const removed = product.replace(MARKER, "        renamedByTest:\n");

  await page.goto("/contract");
  await page.getByLabel("새 규격").setInputFiles({ name: "removed.yaml", mimeType: "application/yaml", buffer: Buffer.from(removed) });
  await page.getByRole("button", { name: "견주기" }).click();

  const result = page.getByRole("region", { name: "견준 결과" });
  await expect(result).toHaveAttribute("data-verdict", "WARNING");
  await expect(page.getByTestId("contract-verdict")).toContainText("경고");
  await expect(page.getByTestId("contract-verdict")).toContainText("깨질 수 있는 것 1");
  const breaking = result.getByRole("table", { name: "바뀐 것" }).locator("tr[data-breaking='true']");
  await expect(breaking).toHaveCount(1);
  await expect(breaking).toContainText("GET /api/v1/audit-chain-check");
  await expect(breaking).toContainText("firstSignedId");
  // 그 주소를 부르는 화면은 감사 기록이다 (화면의 코드에서 뽑아 실어 둔 표).
  await expect(result.getByRole("list", { name: "영향을 받는 화면" }).locator("li")).toHaveText([/감사 기록.*GET \/api\/v1\/audit-chain-check/]);
  await expect(result.getByTestId("contract-packs-none")).toBeVisible();

  // 규격이 아닌 파일은 까닭과 함께 거부된다.
  await page.getByLabel("새 규격").setInputFiles({ name: "bad.yaml", mimeType: "application/yaml", buffer: Buffer.from("이것은 규격이 아니다") });
  await page.getByRole("button", { name: "견주기" }).click();
  await expect(page.getByRole("alert")).toContainText("OpenAPI 3");
});
