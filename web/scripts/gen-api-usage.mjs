// 화면마다 부르는 API 주소의 표를 만든다 (카드 I-12, D7 9절 "데이터 계약", D2 AD-578).
//
// 쓰는 법 (web 폴더에서): node scripts/gen-api-usage.mjs  →  ../docs/api/screen-usage.json 을 쓴다.
// 손으로 적지 않는다: 화면의 코드가 바뀌면 이 표도 바뀐다 (npm run gen:usage:check 가 올라간 것과 같은지 본다).
//
// 읽는 법: src/App.tsx 의 SCREENS 에서 화면 (주소, 이름, 컴포넌트)을 읽고, 그 컴포넌트의 파일에서 시작해 들여오는 파일을
// 따라가며 "/api/v1/..." 로 적힌 주소를 모은다. api.GET("...") 의 꼴이면 메서드도 안다. 주소만 적힌 곳 (변수로 넘기는 호출)은
// 메서드를 모른다 (null): 서버는 그 주소의 어느 메서드든 이 화면이 부르는 것으로 본다.
// 화면에 속하지 않는 것 (위 띠의 검색, 수신함, 로그인)은 "공통"으로 낸다.
// 화면이 그 주소의 어느 필드를 읽는지는 보지 않는다. 주소의 차례와 화면의 차례는 정해져 있다 (같은 코드에서 같은 표).
import { existsSync, readFileSync, writeFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const web = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const appFile = resolve(web, "src/App.tsx");
const out = resolve(web, "../docs/api/screen-usage.json");

function fileOf(from, specifier) {
  const base = resolve(dirname(from), specifier);
  for (const candidate of [base, `${base}.tsx`, `${base}.ts`, resolve(base, "index.tsx"), resolve(base, "index.ts")]) {
    if (existsSync(candidate) && /\.tsx?$/.test(candidate)) {
      return candidate;
    }
  }
  return null;
}

// 그 파일이 들여오는 파일들 (상대 경로의 것만. 필요할 때 받는 import("...") 도 넣는다).
function importsOf(file, text) {
  const found = [];
  for (const match of text.matchAll(/(?:from\s+|import\s*\(\s*)["'](\.[^"']+)["']/g)) {
    const target = fileOf(file, match[1]);
    if (target) {
      found.push(target);
    }
  }
  return found;
}

function callsOf(text) {
  const calls = [];
  // 읽지 못하는 꼴은 조용히 놓치지 않고 멈춘다: 변수를 끼운 주소 (`/api/v1/x/${id}`), 이어 붙인 주소 ("/api/v1/" + name).
  // 주소는 통째로 적은 글자여야 표에 실린다 (카드 T-13).
  const unreadable = text.match(/["'`]\/api\/v1\/[^"'`?]*(?:\$\{|\/["'`])/);
  if (unreadable) {
    throw new Error(`화면이 부르는 주소를 읽지 못합니다: ${unreadable[0]} … 주소는 변수 없이 통째로 적으세요 (변수는 query 로 넘깁니다).`);
  }
  for (const match of text.matchAll(/\.(GET|POST|PUT|DELETE|PATCH)\(\s*["'`](\/api\/v1\/[^"'`?]+)/g)) {
    calls.push({ method: match[1], path: match[2] });
  }
  // 메서드 없이 주소만 적힌 자리 (api.GET( 바로 뒤가 아닌 것). 같은 파일이 같은 주소를 두 꼴로 부르면 둘 다 남는다.
  for (const match of text.matchAll(/(?<!\.(?:GET|POST|PUT|DELETE|PATCH)\(\s*)["'`](\/api\/v1\/[^"'`?$]+)/g)) {
    calls.push({ method: null, path: match[1] });
  }
  return calls;
}

// 그 파일에서 시작해 닿는 파일의 호출을 모두 모은다. stop 에 든 파일로는 들어가지 않는다.
function reach(start, stop) {
  const seen = new Set();
  const calls = [];
  const queue = [start];
  while (queue.length > 0) {
    const file = queue.shift();
    if (seen.has(file) || (file !== start && stop.has(file))) {
      continue;
    }
    seen.add(file);
    const text = readFileSync(file, "utf8");
    calls.push(...callsOf(text));
    queue.push(...importsOf(file, text));
  }
  return calls;
}

function sorted(calls) {
  const unique = new Map();
  for (const call of calls) {
    unique.set(`${call.path} ${call.method ?? ""}`, call);
  }
  return [...unique.values()].sort((a, b) => (a.path < b.path ? -1 : a.path > b.path ? 1 : (a.method ?? "") < (b.method ?? "") ? -1 : 1));
}

const app = readFileSync(appFile, "utf8");
const imported = new Map();
for (const match of app.matchAll(/import\s*\{([^}]+)\}\s*from\s*["'](\.[^"']+)["']/g)) {
  const file = fileOf(appFile, match[2]);
  if (file) {
    for (const name of match[1].split(",")) {
      imported.set(name.replace(/\btype\b/, "").trim().split(/\s+as\s+/).pop(), file);
    }
  }
}

// 화면의 컴포넌트가 App.tsx 안의 작은 함수이면 (주소를 읽어 넘기는 것 따위) 그 함수가 그리는 들여온 컴포넌트를 찾는다.
function componentFile(name) {
  if (imported.has(name)) {
    return imported.get(name);
  }
  const body = app.match(new RegExp(`function ${name}\\b[\\s\\S]*?\\n}`));
  if (body) {
    for (const used of body[0].matchAll(/<(\w+)/g)) {
      if (imported.has(used[1])) {
        return imported.get(used[1]);
      }
    }
  }
  return null;
}

const screens = [];
for (const match of app.matchAll(/\{\s*path:\s*"([^"]+)",\s*label:\s*"([^"]+)",\s*element:\s*<(\w+)/g)) {
  const file = componentFile(match[3]);
  if (!file) {
    throw new Error(`화면 ${match[2]} (${match[1]})의 컴포넌트 ${match[3]} 의 파일을 찾지 못했습니다. SCREENS 의 모양이 바뀌었으면 이 스크립트를 고치세요.`);
  }
  screens.push({ path: match[1], label: match[2], file });
}
if (screens.length === 0) {
  throw new Error("src/App.tsx 의 SCREENS 에서 화면을 하나도 읽지 못했습니다. 이 스크립트를 고치세요.");
}
const screenFiles = new Set(screens.map((screen) => screen.file));
// 모든 화면이 함께 쓰는 파일 (서버를 부르는 공통 코드: src/api). 그 안의 호출 (로그인이 끝났는지 묻기 따위)은 화면의 것으로
// 세지 않고 "공통"으로 낸다.
const shared = { has: (file) => file.replaceAll("\\", "/").includes("/src/api/") };
const table = {
  note: "화면마다 부르는 API 주소. web/scripts/gen-api-usage.mjs 가 화면의 코드에서 만든다: 손으로 고치지 않는다 (D2 AD-578).",
  screens: [
    ...screens.map((screen) => ({ path: screen.path, label: screen.label, calls: sorted(reach(screen.file, shared)) })),
    { path: null, label: "공통 (위 띠, 로그인, 수신함)", calls: sorted(reach(appFile, screenFiles)) },
  ],
};
writeFileSync(out, `${JSON.stringify(table, null, 2)}\n`);
console.log(`화면 ${table.screens.length}개의 호출을 ${out} 에 썼습니다.`);
