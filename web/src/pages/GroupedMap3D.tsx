import { useEffect, useMemo, useRef } from "react";
import ForceGraph3D, { type ForceGraphMethods, type LinkObject, type NodeObject } from "react-force-graph-3d";
import {
  BoxGeometry,
  CanvasTexture,
  EdgesGeometry,
  Group,
  LineBasicMaterial,
  LineSegments,
  Mesh,
  MeshBasicMaterial,
  Sprite,
  SpriteMaterial,
} from "three";
import { type GroupedEdge, type GroupedNode, visible } from "./GroupedMap";
import { BOX_STROKE, groupLayout } from "./mapGroups";

// 묶음의 그림을 3D 상자로 그린다 (카드 D-42, D7 4절 "지도의 묶음", D2 AD-576).
//
// 평면의 묶음 그림 (GroupedMap)과 같은 자리다: 어느 노드가 어느 상자에 드는지와 가로세로의 자리는 mapGroups.ts 가 정한
// 그대로이고, 이 파일은 그것에 깊이를 줄 뿐이다. 바깥 상자일수록 깊다. 힘 배치를 쓰지 않는다: 노드의 자리는 고정이고
// 같은 답에서 같은 그림이 나온다. 마우스로 끌면 돌고, 굴리면 확대된다.
// 이 파일은 3D 상자를 고를 때만 내려받는다 (three.js 가 크다): 다른 화면 파일이 바로 들여오지 않는다.

const WIDTH = 760;
const HEIGHT = 460;
const VIEW_ANGLE = 50;
// 가장 안쪽 상자의 깊이와, 한 단계 바깥으로 갈 때마다 더하는 깊이.
const INNER_DEPTH = 36;
const DEPTH_STEP = 26;

type Fixed = { id: string; label: string; typeLabel: string; tone?: "center" | "path"; fx: number; fy: number; fz: number };
type Tie = { id: string; tone?: "path" };
type Node = NodeObject<Fixed>;
type Link = LinkObject<Fixed, Tie>;

function caption(text: string, strong: boolean): Sprite {
  const size = 26;
  const canvas = document.createElement("canvas");
  const context = canvas.getContext("2d")!;
  const font = `${strong ? "bold " : ""}${size}px sans-serif`;
  context.font = font;
  canvas.width = Math.ceil(context.measureText(text).width) + 8;
  canvas.height = size + 8;
  // 크기를 바꾸면 글꼴이 처음으로 돌아가므로 다시 정한다.
  context.font = font;
  context.textBaseline = "middle";
  context.fillStyle = "#33404f";
  context.fillText(text, 4, canvas.height / 2);
  const sprite = new Sprite(new SpriteMaterial({ map: new CanvasTexture(canvas), depthWrite: false }));
  sprite.scale.set(canvas.width / 4, canvas.height / 4, 1);
  return sprite;
}

export default function GroupedMap3D({
  nodes,
  edges,
  levels,
  isolated,
  onPick,
  label,
}: {
  nodes: GroupedNode[];
  edges: GroupedEdge[];
  levels: number;
  isolated: string | null;
  onPick: (entityId: string) => void;
  label: string;
}) {
  const graph = useRef<ForceGraphMethods<Node, Link> | undefined>(undefined);
  const shown = useMemo(() => visible(nodes, edges, levels, isolated), [nodes, edges, levels, isolated]);
  const layout = useMemo(() => groupLayout(shown.nodes, levels), [shown.nodes, levels]);
  const deepest = useMemo(() => layout.boxes.reduce((most, box) => Math.max(most, box.level), 0), [layout]);

  const data = useMemo(() => {
    const placed: Fixed[] = [];
    for (const node of shown.nodes) {
      const at = layout.positions.get(node.id);
      if (at) {
        // 화면의 세로는 아래로 자라고 3D 의 세로는 위로 자란다: 뒤집는다.
        placed.push({ id: node.id, label: node.label, typeLabel: node.typeLabel, tone: node.tone, fx: at.x, fy: -at.y, fz: 0 });
      }
    }
    const known = new Set(placed.map((node) => node.id));
    const links = shown.edges
      .filter((edge) => known.has(edge.source) && known.has(edge.target))
      .map((edge) => ({ id: edge.id, source: edge.source, target: edge.target, tone: edge.tone }));
    return { nodes: placed, links };
  }, [shown, layout]);

  // 상자를 장면에 놓는다: 테두리의 선과 옅은 면, 이름. 그림이 바뀌면 치우고 다시 놓는다.
  useEffect(() => {
    const scene = graph.current?.scene();
    if (!scene) {
      return;
    }
    const all = new Group();
    for (const box of layout.boxes) {
      const depth = INNER_DEPTH + (deepest - box.level) * DEPTH_STEP;
      const shape = new BoxGeometry(box.width, box.height, depth);
      const color = BOX_STROKE[Math.min(box.level, BOX_STROKE.length - 1)];
      const frame = new LineSegments(new EdgesGeometry(shape), new LineBasicMaterial({ color }));
      const faces = new Mesh(shape, new MeshBasicMaterial({ color, transparent: true, opacity: 0.05, depthWrite: false }));
      const name = caption(`${box.label} (${box.nodeIds.length})`, box.level === 0);
      const one = new Group();
      one.add(frame, faces, name);
      one.position.set(box.x + box.width / 2, -(box.y + box.height / 2), 0);
      // 이름은 상자의 왼쪽 위, 앞면에 둔다.
      name.position.set(-box.width / 2 + name.scale.x / 2 + 4, box.height / 2 - 8, depth / 2);
      all.add(one);
    }
    scene.add(all);
    return () => {
      scene.remove(all);
      all.traverse((thing) => {
        const held = thing as Partial<Mesh> & Partial<Sprite>;
        held.geometry?.dispose();
        const material = held.material;
        if (material && !Array.isArray(material)) {
          (material as SpriteMaterial).map?.dispose();
          material.dispose();
        }
      });
    };
  }, [layout, deepest]);

  // 그림 전체가 들어오게, 조금 비스듬히 본다 (상자의 깊이가 보이게).
  useEffect(() => {
    const timer = window.setTimeout(() => {
      const depth = INNER_DEPTH + deepest * DEPTH_STEP;
      const radius = Math.hypot(layout.width, layout.height, depth) / 2 + 30;
      const distance = Math.max(160, radius / Math.sin((VIEW_ANGLE / 2) * (Math.PI / 180)));
      graph.current?.cameraPosition({ x: distance * 0.25, y: -distance * 0.35, z: distance * 0.9 }, { x: 0, y: 0, z: 0 }, 0);
    }, 100);
    return () => window.clearTimeout(timer);
  }, [layout, deepest]);

  return (
    <div
      data-testid="grouped-map-3d"
      data-levels={levels}
      data-boxes={layout.boxes.length}
      data-nodes={data.nodes.length}
      role="img"
      aria-label={label}
      style={{ width: WIDTH, height: HEIGHT }}
    >
      <ForceGraph3D
        ref={graph}
        graphData={data}
        width={WIDTH}
        height={HEIGHT}
        backgroundColor="#ffffff"
        showNavInfo={false}
        numDimensions={3}
        warmupTicks={1}
        cooldownTicks={0}
        enableNodeDrag={false}
        nodeRelSize={4}
        nodeOpacity={1}
        nodeColor={(node) => (node.tone === "path" ? "#e07b00" : node.tone === "center" ? "#b3261e" : "#3b6ea5")}
        nodeLabel={(node) => `${node.label} (${node.typeLabel})`}
        nodeThreeObjectExtend={true}
        nodeThreeObject={(node) => {
          // 이름표: 평면의 그림과 같이 여덟 글자에서 줄인다. 점 아래에 띄운다.
          const name = caption(node.label.length > 8 ? `${node.label.slice(0, 7)}…` : node.label, false);
          name.scale.multiplyScalar(0.6);
          name.position.set(0, -9, 0);
          return name;
        }}
        linkColor={(link) => (link.tone === "path" ? "#e07b00" : "#8a8a8a")}
        linkWidth={(link) => (link.tone === "path" ? 2 : 0)}
        linkOpacity={0.8}
        onNodeClick={(node) => onPick(String(node.id))}
      />
    </div>
  );
}
