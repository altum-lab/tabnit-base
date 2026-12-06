// 지도의 노드를 상자로 묶어 놓는 자리 (카드 D-41, D7 4절 "지도의 묶음", D2 AD-565).
//
// 무엇으로 묶는지는 서버가 준다: 노드마다의 묶음의 값 (Pack 이 적은 속성의 조회 시점의 값, 단계의 차례)과 유형이다. 화면은
// 그 값이 같은 노드를 한 상자에 놓을 뿐이다. 값을 고치거나 다시 세지 않는다. 화면이 정하는 것은 그리는 자리뿐이고, 같은
// 답에서 같은 그림이 나온다 (차례가 정해져 있다: 묶음의 값의 글자 코드 순, 값이 없는 것은 맨 뒤, 그 안의 노드는 서버가 준 순서).

// 묶음의 값이 없는 노드를 놓는 상자의 이름.
export const NO_GROUP = "공통";

export type Groupable = { id: string; typeLabel: string; groups: readonly (string | null)[] };

export type Box = {
  // 상자의 자리를 나타내는 글: 바깥 상자부터의 값을 JSON 의 목록으로 적었다 (값이 없는 자리는 null). 값에 어떤 글자가
  // 있어도 같은 그림 안에서 겹치지 않고, 값이 "공통"인 상자와 값이 없는 상자가 나뉜다.
  id: string;
  // 사람이 읽는 자리: 바깥 상자부터의 이름을 이었다.
  title: string;
  // 0 이 가장 바깥. 마지막 단계는 유형의 상자다.
  level: number;
  label: string;
  // 바깥 상자부터 이 상자까지의 이름.
  path: string[];
  // 이 상자에 든 노드 (안쪽 상자의 것까지). 서버가 준 순서다.
  nodeIds: string[];
  x: number;
  y: number;
  width: number;
  height: number;
};

export type GroupLayout = { boxes: Box[]; positions: Map<string, { x: number; y: number }>; width: number; height: number };

const CELL = 46;
const PADDING = 18;
const TITLE = 22;
const GAP = 24;

type Tree = { key: string | null; label: string; keys: (string | null)[]; path: string[]; nodes: Groupable[]; children: Tree[] };

// 글자 코드 (코드 포인트)의 차례로 견준다: 서버의 정렬과 같은 기준이다. 값이 없는 것 (공통)은 맨 뒤에 둔다.
function byKey(left: Tree, right: Tree): number {
  if (left.key === null || right.key === null) {
    return left.key === right.key ? 0 : left.key === null ? 1 : -1;
  }
  const a = Array.from(left.key, (letter) => letter.codePointAt(0) ?? 0);
  const b = Array.from(right.key, (letter) => letter.codePointAt(0) ?? 0);
  for (let index = 0; index < a.length && index < b.length; index++) {
    const difference = (a[index] ?? 0) - (b[index] ?? 0);
    if (difference !== 0) {
      return difference;
    }
  }
  return a.length - b.length;
}

function tree(nodes: Groupable[], levels: number, level: number, keys: (string | null)[], path: string[]): Tree[] {
  const found = new Map<string | null, Groupable[]>();
  for (const node of nodes) {
    // 마지막 단계는 유형이다. 그 앞은 서버가 준 묶음의 값이다 (없으면 null).
    const key = level < levels ? (node.groups[level] ?? null) : node.typeLabel;
    found.set(key, [...(found.get(key) ?? []), node]);
  }
  return [...found.entries()]
    .map(([key, members]) => {
      const label = key ?? NO_GROUP;
      return {
        key,
        label,
        keys: [...keys, key],
        path: [...path, label],
        nodes: members,
        children: level < levels ? tree(members, levels, level + 1, [...keys, key], [...path, label]) : [],
      };
    })
    .sort(byKey);
}

type Sized = { tree: Tree; width: number; height: number; cols: number; children: Sized[] };

function size(one: Tree): Sized {
  if (one.children.length === 0) {
    // 노드를 가로로 먼저 채우는 격자에 놓는다.
    const cols = Math.max(1, Math.ceil(Math.sqrt(one.nodes.length)));
    const rows = Math.ceil(one.nodes.length / cols);
    return { tree: one, width: cols * CELL + 2 * PADDING, height: rows * CELL + 2 * PADDING + TITLE, cols, children: [] };
  }
  const children = one.children.map(size);
  const placed = arrange(children);
  return { tree: one, width: placed.width + 2 * PADDING, height: placed.height + 2 * PADDING + TITLE, cols: placed.cols, children };
}

// 상자들을 줄을 바꿔 가며 놓았을 때의 크기. 줄마다 가장 높은 것의 높이를 쓴다.
function arrange(children: Sized[]): { width: number; height: number; cols: number } {
  const cols = Math.max(1, Math.ceil(Math.sqrt(children.length)));
  let width = 0;
  let height = 0;
  for (let start = 0; start < children.length; start += cols) {
    const row = children.slice(start, start + cols);
    width = Math.max(width, row.reduce((sum, child) => sum + child.width, 0) + GAP * (row.length - 1));
    height += Math.max(...row.map((child) => child.height)) + (start > 0 ? GAP : 0);
  }
  return { width, height, cols };
}

function place(sized: Sized, x: number, y: number, level: number, out: GroupLayout) {
  out.boxes.push({
    id: JSON.stringify(sized.tree.keys),
    title: sized.tree.path.join(" › "),
    level,
    label: sized.tree.label,
    path: sized.tree.path,
    nodeIds: sized.tree.nodes.map((node) => node.id),
    x,
    y,
    width: sized.width,
    height: sized.height,
  });
  if (sized.children.length === 0) {
    sized.tree.nodes.forEach((node, index) => {
      out.positions.set(node.id, {
        x: x + PADDING + (index % sized.cols) * CELL + CELL / 2,
        y: y + TITLE + PADDING + Math.floor(index / sized.cols) * CELL + CELL / 2,
      });
    });
    return;
  }
  placeAll(sized.children, x + PADDING, y + TITLE + PADDING, level + 1, sized.cols, out);
}

function placeAll(children: Sized[], x: number, y: number, level: number, cols: number, out: GroupLayout) {
  let top = y;
  for (let start = 0; start < children.length; start += cols) {
    const row = children.slice(start, start + cols);
    let left = x;
    for (const child of row) {
      place(child, left, top, level, out);
      left += child.width + GAP;
    }
    top += Math.max(...row.map((child) => child.height)) + GAP;
  }
}

// 노드를 묶음의 값의 단계대로, 그 안에서 유형으로 상자에 놓는다. levels 가 0 이면 유형의 상자만 있다.
// 자리는 그림의 가운데가 (0, 0) 이 되게 옮겨 준다.
export function groupLayout(nodes: Groupable[], levels: number): GroupLayout {
  const out: GroupLayout = { boxes: [], positions: new Map(), width: 0, height: 0 };
  const top = tree(nodes, levels, 0, [], []).map(size);
  const whole = arrange(top);
  out.width = whole.width;
  out.height = whole.height;
  placeAll(top, -whole.width / 2, -whole.height / 2, 0, whole.cols, out);
  return out;
}

// 상자의 테두리와 이름의 빛깔. 바깥 상자일수록 진하다.
export const BOX_STROKE = ["#5b6b7f", "#8496ab", "#b6c2d0", "#d3dbe4"];
