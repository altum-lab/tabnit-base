import { type ComponentType, useEffect, useMemo, useState } from "react";
import { BOX_STROKE, type Box, groupLayout, type Groupable } from "./mapGroups";

// 상자로 묶어 그린 지도 (카드 D-41, D7 4절 "지도의 묶음", D2 AD-565). 관계 지도와 Pack 전체 보기가 함께 쓴다.
//
// 무엇을 어느 상자에 놓는지는 서버가 준 값 (노드의 묶음의 값과 유형)으로 정해진다: mapGroups.ts 가 자리를 잡고 이 파일은
// 그리기만 한다. 힘 배치를 쓰지 않는다: 노드는 상자 안의 격자에 놓이고 같은 답에서 같은 그림이 나온다.
// 격리 모드: 상자의 이름을 누르면 그 상자만 남긴다 (서버에 다시 묻지 않는다).

export type GroupedNode = Groupable & { label: string; tone?: "center" | "path" };
export type GroupedEdge = { id: string; source: string; target: string; tone?: "path" };

const WIDTH = 760;
const HEIGHT = 460;
const MARGIN = 24;

type Props = {
  nodes: GroupedNode[];
  edges: GroupedEdge[];
  // 묶음의 단계의 수 (서버의 groupLevels). 0 이면 유형의 상자만 그린다.
  levels: number;
  // 격리한 상자. 없으면 null.
  isolated: string | null;
  onIsolate: (boxId: string | null) => void;
  onPick: (entityId: string) => void;
  label: string;
};

// 격리한 상자에 든 노드와, 두 끝이 그 안에 있는 간선만 남긴다.
export function visible(nodes: GroupedNode[], edges: GroupedEdge[], levels: number, isolated: string | null) {
  const all = groupLayout(nodes, levels);
  const box = isolated === null ? null : (all.boxes.find((one) => one.id === isolated) ?? null);
  if (!box) {
    return { nodes, edges, boxes: all.boxes, box: null as Box | null };
  }
  const inside = new Set(box.nodeIds);
  return {
    nodes: nodes.filter((node) => inside.has(node.id)),
    edges: edges.filter((edge) => inside.has(edge.source) && inside.has(edge.target)),
    boxes: all.boxes,
    box,
  };
}

export function GroupedMap({ nodes, edges, levels, isolated, onIsolate, onPick, label }: Props) {
  const shown = useMemo(() => visible(nodes, edges, levels, isolated), [nodes, edges, levels, isolated]);
  const layout = useMemo(() => groupLayout(shown.nodes, levels), [shown.nodes, levels]);
  const view = `${-layout.width / 2 - MARGIN} ${-layout.height / 2 - MARGIN} ${layout.width + 2 * MARGIN} ${layout.height + 2 * MARGIN}`;

  return (
    <svg
      role="img"
      aria-label={label}
      data-testid="grouped-map"
      data-levels={levels}
      width={WIDTH}
      height={HEIGHT}
      viewBox={view}
      preserveAspectRatio="xMidYMid meet"
      className="grouped-map"
    >
      {/* 상자: 바깥 것부터 그린다. 이름을 누르면 그 상자만 남긴다. */}
      {layout.boxes.map((box) => (
        <g key={box.id} data-box-id={box.id} data-box-level={box.level} data-box-nodes={box.nodeIds.length}>
          <rect
            x={box.x}
            y={box.y}
            width={box.width}
            height={box.height}
            rx={6}
            fill={box.level % 2 === 0 ? "#f6f8fb" : "#ffffff"}
            stroke={BOX_STROKE[Math.min(box.level, BOX_STROKE.length - 1)]}
            strokeWidth={1.5}
          />
          <text
            x={box.x + 8}
            y={box.y + 15}
            fontSize={12}
            fontWeight={box.level === 0 ? 700 : 500}
            fill="#33404f"
            style={{ cursor: "pointer" }}
            onClick={() => onIsolate(isolated === box.id ? null : box.id)}
          >
            {box.label} ({box.nodeIds.length})
          </text>
        </g>
      ))}
      {shown.edges.map((edge) => {
        const from = layout.positions.get(edge.source);
        const to = layout.positions.get(edge.target);
        if (!from || !to) {
          return null;
        }
        return (
          <line
            key={edge.id}
            data-edge-id={edge.id}
            x1={from.x}
            y1={from.y}
            x2={to.x}
            y2={to.y}
            stroke={edge.tone === "path" ? "#e07b00" : "#8a8a8a"}
            strokeWidth={edge.tone === "path" ? 2.5 : 1}
            opacity={0.8}
          />
        );
      })}
      {shown.nodes.map((node) => {
        const at = layout.positions.get(node.id);
        if (!at) {
          return null;
        }
        return (
          <g key={node.id} data-node-id={node.id} style={{ cursor: "pointer" }} onClick={() => onPick(node.id)}>
            <title>
              {node.label} ({node.typeLabel})
            </title>
            <circle cx={at.x} cy={at.y} r={7} fill={node.tone === "path" ? "#e07b00" : node.tone === "center" ? "#b3261e" : "#3b6ea5"} />
            <text x={at.x} y={at.y + 18} fontSize={9} textAnchor="middle" fill="#1f1f1f">
              {node.label.length > 8 ? `${node.label.slice(0, 7)}…` : node.label}
            </text>
          </g>
        );
      })}
    </svg>
  );
}

type Boxes3D = ComponentType<Omit<Props, "onIsolate">>;

// 3D 상자의 그림의 코드. 한 번 받으면 다시 받지 않는다 (three.js 가 커서 고를 때만 받는다).
let loadedBoxes3D: Boxes3D | null = null;

// 묶음의 그림: 평면이 먼저이고, 고르면 3D 상자로 그린다 (카드 D-42, D2 AD-576). 두 그림은 같은 자리다.
// 격리는 3D 에서도 된다: 아래의 묶음 목록의 단추로 한다 (3D 의 상자의 이름은 누르지 못한다).
export function GroupedMapSwitch(props: Props) {
  const [solid, setSolid] = useState(false);
  const [failed, setFailed] = useState(false);
  const [, setArrived] = useState(0);

  useEffect(() => {
    if (!solid || loadedBoxes3D) {
      return;
    }
    let current = true;
    setFailed(false);
    import("./GroupedMap3D")
      .then((module) => {
        loadedBoxes3D = module.default;
        if (current) {
          setArrived((count) => count + 1);
        }
      })
      .catch(() => {
        if (current) {
          setFailed(true);
        }
      });
    return () => {
      current = false;
    };
  }, [solid]);

  const Solid = loadedBoxes3D;
  return (
    <>
      <p>
        <label>
          <input type="checkbox" checked={solid} onChange={(event) => setSolid(event.target.checked)} /> 3D 상자로 보기
        </label>
      </p>
      {!solid && <GroupedMap {...props} />}
      {solid && Solid && (
        <Solid
          nodes={props.nodes}
          edges={props.edges}
          levels={props.levels}
          isolated={props.isolated}
          onPick={props.onPick}
          label={`${props.label} (3D 상자)`}
        />
      )}
      {solid && !Solid && !failed && <p>3D 상자의 그림을 불러오는 중입니다…</p>}
      {solid && !Solid && failed && (
        <p role="alert" data-testid="grouped-map-3d-failed">
          3D 상자의 그림을 불러오지 못했습니다. 평면의 묶음 그림으로 보세요: 같은 내용입니다.{" "}
          <button type="button" onClick={() => setSolid(false)}>
            평면으로 보기
          </button>
        </p>
      )}
    </>
  );
}

// 묶음의 목록 (그림의 상자와 같은 것을 글로 보인다). 격리 모드의 단추가 여기에도 있다: 그림을 보지 못해도 쓸 수 있다.
export function GroupList({
  nodes,
  levels,
  isolated,
  onIsolate,
}: {
  nodes: GroupedNode[];
  levels: number;
  isolated: string | null;
  onIsolate: (boxId: string | null) => void;
}) {
  const boxes = useMemo(() => groupLayout(nodes, levels).boxes, [nodes, levels]);
  return (
    <div data-testid="map-groups">
      <p>
        <strong>묶음</strong>{" "}
        <small>
          {levels > 0
            ? `Pack 이 정한 속성의 값으로 ${levels}단계로 묶고, 그 안에서 유형으로 나눴습니다. 값이 없는 개체는 "공통"에 놓입니다.`
            : "이 Pack 은 지도를 묶는 속성을 정하지 않았습니다: 유형으로만 묶었습니다."}{" "}
          상자의 이름이나 아래의 단추를 누르면 그 묶음만 남깁니다 (격리).
        </small>{" "}
        {isolated !== null && (
          <button type="button" onClick={() => onIsolate(null)}>
            모두 보기
          </button>
        )}
      </p>
      {isolated !== null && (
        <p role="status" data-testid="map-isolated">
          묶음 "{boxes.find((box) => box.id === isolated)?.title ?? ""}"만 보고 있습니다. 그 밖의 개체와, 한 끝이 밖에 있는 관계는 그림에서 뺐습니다.
        </p>
      )}
      <ul aria-label="지도의 묶음">
        {boxes.map((box) => (
          <li key={box.id} data-box-id={box.id} style={{ marginLeft: box.level * 16 }}>
            {box.label} <small>개체 {box.nodeIds.length}개</small>{" "}
            <button type="button" aria-pressed={isolated === box.id} onClick={() => onIsolate(isolated === box.id ? null : box.id)}>
              이 묶음만 보기
            </button>
          </li>
        ))}
      </ul>
    </div>
  );
}
