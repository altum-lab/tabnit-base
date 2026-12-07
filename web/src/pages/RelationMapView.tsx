import { type ComponentType, useEffect, useMemo, useRef, useState } from "react";
import ForceGraph2D, { type ForceGraphMethods, type LinkObject, type NodeObject } from "react-force-graph-2d";
import { api, type RelationMap, type RelationPath } from "../api/client";
import { ExportButtons } from "./ExportButtons";
import { GroupedMapSwitch, GroupList, type GroupedNode } from "./GroupedMap";
import { MapInspector } from "./MapInspector";
import {
  buildGraph,
  type Drawable,
  type GraphLink,
  type GraphNode,
  NO_PATH,
  PATH_COLOR,
  type PathMarks,
  withPath,
} from "./relationMapGraph";

// 관계 지도의 그림 (D-08, D2 AD-352, AD-353). 관계 지도 API 의 답을 그대로 그린다.
//
// 이 화면은 계산하지 않는다.
// - 어느 개체가 이어져 있는지, 깊이, 순서, 잘렸는지, 어디까지 따라갔는지, 전체 수는 서버가 준 값이다. 화면이 다시 세거나
//   고르지 않는다.
// - 화면이 정하는 것은 그리는 자리뿐이다. 처음 자리는 서버가 준 순서로 깊이마다 둥글게 놓고, 라이브러리의
//   힘 배치를 정해진 횟수만 돌린 뒤 멈춘다. 같은 답이면 같은 그림이 나온다 (움직이는 그림이 아니다).
//
// 가리기 (카드 D-20): 유형과 관계 유형을 꺼서 그 노드와 간선을 그리지 않을 수 있다. 서버가 준 것에서 가리기만 한다:
// 남은 것의 순서는 서버가 준 순서 그대로이고, 서버가 준 수(전체 수, 잘렸는지)는 바꾸지 않는다. 다시 묻지 않는다.
//
// 그림은 캔버스라 화면 낭독기와 화면 시험이 읽지 못한다. 같은 답으로 만든 노드 목록을 옆에 둔다:
// 목록에서도 개체를 가운데로 옮길 수 있다.

const WIDTH = 760;
const HEIGHT = 460;
const WARMUP_TICKS = 80;
// 화면에 맞출 때의 확대 한도. 노드가 몇 안 되면 맞추느라 점이 지나치게 커진다.
const MAX_FIT_ZOOM = 2.5;

// "boxes" 는 묶음의 그림이다 (카드 D-41): Pack 이 정한 속성의 값과 유형으로 상자에 놓는다.
export type MapView = "2d" | "3d" | "boxes";

// 가린 것의 이름. 켜 둔 것이 아니라 가린 것을 둔다: 다시 받은 답에 새 유형이 나오면 켜진 채로 보인다.
export type MapFilter = { entityTypes: string[]; relationTypes: string[] };

// 서버의 답에서 가린 것을 뺀다. 간선은 관계 유형이 켜져 있고 두 끝이 모두 남은 것만 남긴다. 순서는 그대로다.
export function filterMap(map: RelationMap, hidden: MapFilter): RelationMap {
  if (hidden.entityTypes.length === 0 && hidden.relationTypes.length === 0) {
    return map;
  }
  const nodes = map.nodes.filter((node) => !hidden.entityTypes.includes(node.entity.entityType));
  const kept = new Set(nodes.map((node) => node.entityId));
  const edges = map.edges.filter(
    (edge) =>
      !hidden.relationTypes.includes(edge.relationType) && kept.has(edge.sourceEntityId) && kept.has(edge.targetEntityId),
  );
  return { ...map, nodes, edges };
}

function toggled(names: string[], name: string, on: boolean) {
  return on ? names.filter((candidate) => candidate !== name) : [...names, name];
}

type Node = NodeObject<GraphNode>;
type Link = LinkObject<GraphNode, GraphLink>;

type GraphProps = {
  map: Drawable;
  onCenter: (entityId: string) => void;
  path?: PathMarks;
  label?: string;
  // 그림의 높이. 경로만의 그림은 낮게 그린다.
  height?: number;
};

// 3D 그림은 고를 때 내려받는다 (D2 AD-361). 한 번 받은 것은 화면을 열어 둔 동안 다시 받지 않는다.
let loaded3D: ComponentType<GraphProps> | null = null;

export function RelationMapView({
  map,
  view,
  onView,
  onCenter,
  hidden,
  onHidden,
  foundPath = null,
  onPathFrom,
  onPathTo,
}: {
  map: RelationMap;
  onCenter: (entityId: string) => void;
  // 경로 찾기가 찾은 경로. 있으면 지도 위에 겹쳐 그린다 (카드 D-39). 조회 시점이 지도와 같을 때만 그린다.
  foundPath?: RelationPath | null;
  // 살펴보기에서 고른 개체를 경로 찾기의 출발과 도착에 넣는다 (카드 D-40).
  onPathFrom?: (entityId: string) => void;
  onPathTo?: (entityId: string) => void;
  view: MapView;
  onView: (view: MapView) => void;
  hidden: MapFilter;
  onHidden: (hidden: MapFilter) => void;
}) {
  // 3D 그림의 코드를 받는 일의 상태: 받는 중, 받지 못함. 받았는지는 loaded3D 로 본다 (이 상태로 보지 않는다):
  // 받는 사이에 2D 로 돌아갔다 와도, 화면이 다시 그려져도 받은 코드는 그대로 있다.
  const [loading3D, setLoading3D] = useState<"loading" | "failed">("loading");
  // 받은 것이 화면에 반영되도록 다시 그리게 하는 값.
  const [, setArrived] = useState(0);

  useEffect(() => {
    if (view !== "3d" || loaded3D) {
      return;
    }
    let current = true;
    setLoading3D("loading");
    import("./RelationMapGraph3D")
      .then((module) => {
        loaded3D = module.default;
        if (current) {
          setArrived((count) => count + 1);
        }
      })
      .catch(() => {
        if (current) {
          setLoading3D("failed");
        }
      });
    return () => {
      current = false;
    };
  }, [view]);

  const Graph3D = loaded3D;

  // 고를 것: 서버의 답에 나온 유형과 관계 유형. 답에 처음 나온 차례다 (화면이 정렬하지 않는다).
  const entityTypes = useMemo(() => {
    const seen = new Map<string, string>();
    for (const node of map.nodes) {
      if (!seen.has(node.entity.entityType)) {
        seen.set(node.entity.entityType, node.entity.entityTypeLabel);
      }
    }
    return [...seen].map(([name, label]) => ({ name, label }));
  }, [map]);
  const relationTypes = useMemo(() => [...new Set(map.edges.map((edge) => edge.relationType))], [map]);
  // 가려 두었는데 이 답에는 없는 것. 칸을 남겨 둔다: 칸이 없으면 다시 켤 길이 없고, 그 유형이 있는 지도에서 말없이
  // 다시 가려진다. 이름표는 답에 없어 알 수 없으니 이름 그대로다.
  const absentEntityTypes = hidden.entityTypes.filter((name) => !entityTypes.some((type) => type.name === name));
  const absentRelationTypes = hidden.relationTypes.filter((name) => !relationTypes.includes(name));
  const shown = useMemo(() => filterMap(map, hidden), [map, hidden]);
  const filtered = shown !== map && (shown.nodes.length !== map.nodes.length || shown.edges.length !== map.edges.length);
  // 경로는 가린 뒤의 지도에 겹친다: 경로의 개체와 관계는 유형을 가려 두었어도 그린다. 조회 시점이 다른 경로는 그리지 않는다
  // (지도와 경로가 다른 날짜의 것을 한 그림에 놓지 않는다).
  const sameDate = foundPath !== null && foundPath.asOf === map.asOf;
  const overlaid = useMemo(() => withPath(shown, sameDate ? foundPath : null), [shown, foundPath, sameDate]);
  const drawn = overlaid.drawn;
  const onPath = overlaid.marks.nodes.size > 0;
  // 살펴보기에 올린 개체 (카드 D-40). 지도가 바뀌면 가운데 개체로 돌아간다. 고른 개체가 지금의 그림에 없으면 (유형을 가렸다)
  // 가운데 개체를 보인다.
  const [selectedId, setSelectedId] = useState(map.centerEntityId);
  // 묶음의 그림에서 하나만 남긴 상자 (격리). 지도가 바뀌면 푼다.
  const [isolated, setIsolated] = useState<string | null>(null);
  useEffect(() => {
    setSelectedId(map.centerEntityId);
    setIsolated(null);
  }, [map]);
  // 묶음의 그림에 넘길 것: 묶음의 값은 서버의 답의 것이다. 경로를 겹치며 더한 개체는 이 지도의 답에 없어 값이 없다.
  const grouped = useMemo(() => {
    const groups = new Map(map.nodes.map((node) => [node.entityId, node.groups]));
    const nodes: GroupedNode[] = drawn.nodes.map((node) => ({
      id: node.entityId,
      label: node.entity.displayName ?? node.entity.entityKey,
      typeLabel: node.entity.entityTypeLabel,
      groups: groups.get(node.entityId) ?? [],
      tone: overlaid.marks.nodes.has(node.entityId) ? "path" : node.entityId === map.centerEntityId ? "center" : undefined,
    }));
    const edges = drawn.edges.map((edge) => ({
      id: edge.id,
      source: edge.sourceEntityId,
      target: edge.targetEntityId,
      tone: overlaid.marks.relations.has(edge.id) ? ("path" as const) : undefined,
    }));
    return { nodes, edges };
  }, [map, drawn, overlaid]);
  const selected =
    drawn.nodes.find((node) => node.entityId === selectedId) ??
    map.nodes.find((node) => node.entityId === map.centerEntityId) ??
    null;

  return (
    <section
      aria-label="지도"
      data-testid="relation-map"
      data-center={map.centerEntityId}
      data-as-of={map.asOf}
      data-depth={map.depth}
      data-view={view}
      data-shown-edges={JSON.stringify(shown.edges.map((edge) => edge.id))}
    >
      <fieldset>
        <legend>그림</legend>
        <label>
          <input type="radio" name="map-view" checked={view === "2d"} onChange={() => onView("2d")} /> 2D
        </label>{" "}
        <label>
          <input type="radio" name="map-view" checked={view === "3d"} onChange={() => onView("3d")} /> 3D
        </label>{" "}
        <label>
          <input type="radio" name="map-view" checked={view === "boxes"} onChange={() => onView("boxes")} /> 묶음
        </label>{" "}
        <small>3D 는 마우스로 끌어 돌리고 굴려서 확대합니다. 묶음은 개체를 상자로 묶어 놓습니다.</small>
      </fieldset>
      <p role="group" aria-label="보일 것">
        <strong>보일 것</strong> <small>끄면 그 유형의 개체와 관계를 지도에 그리지 않습니다. 서버에 다시 묻지 않습니다.</small>
        <br />
        <span>유형:</span>{" "}
        {entityTypes.map((type) => (
          <label key={type.name}>
            <input
              type="checkbox"
              data-entity-type={type.name}
              checked={!hidden.entityTypes.includes(type.name)}
              onChange={(e) => onHidden({ ...hidden, entityTypes: toggled(hidden.entityTypes, type.name, e.target.checked) })}
            />{" "}
            {type.label}{" "}
          </label>
        ))}
        {relationTypes.length > 0 && (
          <>
            <br />
            <span>관계 유형:</span>
          </>
        )}{" "}
        {relationTypes.map((name) => (
          <label key={name}>
            <input
              type="checkbox"
              data-relation-type={name}
              checked={!hidden.relationTypes.includes(name)}
              onChange={(e) => onHidden({ ...hidden, relationTypes: toggled(hidden.relationTypes, name, e.target.checked) })}
            />{" "}
            {name}{" "}
          </label>
        ))}
        {absentEntityTypes.length + absentRelationTypes.length > 0 && (
          <span data-testid="hidden-absent">
            <br />
            <span>이 지도에 없는, 가려 둔 것:</span>{" "}
            {absentEntityTypes.map((name) => (
              <label key={`type ${name}`}>
                <input
                  type="checkbox"
                  data-entity-type={name}
                  checked={false}
                  onChange={() => onHidden({ ...hidden, entityTypes: toggled(hidden.entityTypes, name, true) })}
                />{" "}
                유형 {name}{" "}
              </label>
            ))}
            {absentRelationTypes.map((name) => (
              <label key={`relation ${name}`}>
                <input
                  type="checkbox"
                  data-relation-type={name}
                  checked={false}
                  onChange={() => onHidden({ ...hidden, relationTypes: toggled(hidden.relationTypes, name, true) })}
                />{" "}
                관계 유형 {name}{" "}
              </label>
            ))}
            <small>켜면 그 유형이 있는 지도에서 다시 보입니다.</small>
          </span>
        )}
      </p>
      {map.truncated && map.reachedDepth < map.depth && (
        <p data-testid="map-truncated">
          이웃이 많아 깊이 {map.reachedDepth} 에서 더 따라가지 않았습니다. 거기까지 찾은 {map.totalNodes}개 가운데 가까운{" "}
          {map.maxNodes}개만 그렸습니다. 보려는 쪽의 개체를 가운데로 옮겨 보세요.
        </p>
      )}
      {map.truncated && map.reachedDepth >= map.depth && (
        <p data-testid="map-truncated">
          이웃이 많아 가까운 {map.maxNodes}개만 그렸습니다. 이 깊이 안의 개체는 모두 {map.totalNodes}개입니다. 보려는
          쪽의 개체를 가운데로 옮겨 보세요.
        </p>
      )}
      {filtered && (
        <p data-testid="map-filtered">
          {/* 위의 수는 지도가 잘렸을 때만 보인다. */}
          가린 것이 있습니다. {map.truncated ? "위의 수와 아래의 관계 목록은" : "아래의 관계 목록은"} 가리기 전의 것
          그대로입니다.
        </p>
      )}
      {map.nodes.length > 0 && (
        <ExportButtons
          label="지도의 노드 내보내기"
          request={(format) =>
            api.GET("/api/v1/relation-map-node-exports", {
              // 서버가 답한 조회 시점과 깊이로 받는다: 화면의 지도와 같은 노드다 (가려 둔 유형도 담긴다).
              params: { query: { entityId: map.centerEntityId, asOf: map.asOf, depth: map.depth, format } },
              parseAs: "blob",
            })
          }
        />
      )}
      {shown.nodes.length === 0 && (
        <p data-testid="map-empty">켜 둔 유형의 개체가 없어 지도에 보일 것이 없습니다. "보일 것"에서 유형을 켜세요.</p>
      )}
      {onPath && (
        <p data-testid="map-path">
          <span style={{ color: PATH_COLOR }}>●</span> 찾은 경로를 지도 위에 주황색으로 그렸습니다: 경로의 개체{" "}
          {overlaid.marks.nodes.size}개, 관계 {overlaid.marks.relations.size}개.
          {overlaid.added > 0 && ` 이 지도에 없던 개체 ${overlaid.added}개를 바깥에 더해 그렸습니다.`}
        </p>
      )}
      {foundPath !== null && foundPath.found && foundPath.steps.length > 0 && !sameDate && (
        <p data-testid="map-path-other-date">
          찾은 경로는 조회 시점 {foundPath.asOf} 의 것이라 이 지도 (조회 시점 {map.asOf})에 겹쳐 그리지 않았습니다.
        </p>
      )}
      {drawn.nodes.length > 0 && view === "2d" && <Graph2D map={drawn} onCenter={setSelectedId} path={overlaid.marks} />}
      {drawn.nodes.length > 0 && view === "3d" && Graph3D && (
        <Graph3D map={drawn} onCenter={setSelectedId} path={overlaid.marks} />
      )}
      {drawn.nodes.length > 0 && view === "boxes" && (
        <>
          <GroupedMapSwitch
            nodes={grouped.nodes}
            edges={grouped.edges}
            levels={map.groupLevels}
            isolated={isolated}
            onIsolate={setIsolated}
            onPick={setSelectedId}
            label="관계 지도의 묶음 그림. 같은 내용이 아래의 묶음 목록과 노드 목록에 있습니다."
          />
          <GroupList nodes={grouped.nodes} levels={map.groupLevels} isolated={isolated} onIsolate={setIsolated} />
        </>
      )}
      {/* 그릴 것이 없으면 그림의 코드를 받는 중인지, 받지 못했는지를 알리지 않는다: 받아도 그릴 것이 없다. */}
      {shown.nodes.length > 0 && view === "3d" && !Graph3D && loading3D === "loading" && (
        <p data-testid="map-3d-loading">3D 그림을 불러오는 중입니다…</p>
      )}
      {shown.nodes.length > 0 && view === "3d" && !Graph3D && loading3D === "failed" && (
        <p data-testid="map-3d-failed" role="alert">
          3D 그림을 불러오지 못했습니다. 연결을 확인하고 3D 를 다시 고르거나, 2D 로 보세요.
        </p>
      )}
      <p>
        <small>
          붉은 점이 가운데 개체입니다{onPath && " (경로 위에 있으면 주황색입니다)"}. 화살표는 관계에 적힌 방향(출발에서
          도착)입니다. 점을 누르면 그 개체가 아래의 살펴보기에 나옵니다: 거기서 가운데로 옮깁니다.
        </small>
      </p>
      {selected && (
        <MapInspector
          entity={selected.entity}
          asOf={map.asOf}
          isCenter={selected.entityId === map.centerEntityId}
          onCenter={onCenter}
          onPathFrom={onPathFrom}
          onPathTo={onPathTo}
        />
      )}
      <ul aria-label="지도의 노드" style={{ maxHeight: "14rem", overflowY: "auto" }}>
        {drawn.nodes.map((node, index) => (
          <li
            key={node.entityId}
            data-node-id={node.entityId}
            data-on-path={overlaid.marks.nodes.has(node.entityId) ? "true" : undefined}
          >
            <span>{node.entity.displayName ?? node.entity.entityKey}</span>{" "}
            <small>
              ({node.entity.entityTypeLabel} {node.entity.entityKey})
            </small>{" "}
            {/* 지도에 없던 것을 경로 때문에 더한 개체에는 깊이가 없다. */}
            <small>{index >= shown.nodes.length ? "경로의 개체 (이 지도에 없던 것)" : node.depth === 0 ? "가운데" : `깊이 ${node.depth}`}</small>{" "}
            {overlaid.marks.nodes.has(node.entityId) && <small style={{ color: PATH_COLOR }}>경로</small>}{" "}
            <button type="button" onClick={() => setSelectedId(node.entityId)} aria-pressed={selected?.entityId === node.entityId}>
              살펴보기
            </button>{" "}
            {node.entityId !== map.centerEntityId && (
              <button type="button" onClick={() => onCenter(node.entityId)}>
                가운데로
              </button>
            )}
          </li>
        ))}
      </ul>
    </section>
  );
}

// 2D 그림. 처음 자리는 서버가 준 순서로 깊이마다 둥글게 놓고, 힘 배치를 정해진 횟수만 돌린 뒤 멈춘다.
export function Graph2D({
  map,
  onCenter,
  path = NO_PATH,
  label = "관계 지도 그림. 같은 내용이 아래의 노드 목록에 있습니다.",
  height = HEIGHT,
}: GraphProps) {
  const graph = useRef<ForceGraphMethods<Node, Link> | undefined>(undefined);
  const data = useMemo(() => buildGraph(map, 2), [map]);

  // 배치가 끝난 그림을 한눈에 들어오게 맞춘다. 너무 크게 키우지는 않는다.
  function fit() {
    const current = graph.current;
    if (!current) {
      return;
    }
    current.zoomToFit(0, 40);
    if (current.zoom() > MAX_FIT_ZOOM) {
      current.zoom(MAX_FIT_ZOOM, 0);
      current.centerAt(0, 0, 0);
    }
  }

  useEffect(() => {
    const timer = window.setTimeout(fit, 0);
    return () => window.clearTimeout(timer);
  }, [data]);

  return (
    <div role="img" aria-label={label}>
      <ForceGraph2D
        ref={graph}
        graphData={data}
        width={WIDTH}
        height={height}
        warmupTicks={WARMUP_TICKS}
        cooldownTicks={0}
        enableNodeDrag={false}
        nodeRelSize={5}
        nodeColor={(node) => (path.nodes.has(String(node.id)) ? PATH_COLOR : node.depth === 0 ? "#b3261e" : "#3b6ea5")}
        nodeLabel={(node) => `${node.label} (${node.typeLabel})`}
        nodeCanvasObjectMode={() => "after"}
        nodeCanvasObject={(node, context, scale) => {
          const size = 12 / scale;
          context.font = `${size}px sans-serif`;
          context.textAlign = "center";
          // 가운데 개체의 이름은 점의 위에, 나머지는 점의 아래에 적는다. 가운데 개체의 옆에 붙은 이웃의 이름과
          // 한 줄에 이어져 읽히지 않게 한다 (D-10 의 리허설에서 겹쳐 보였다).
          const above = node.depth === 0;
          context.textBaseline = above ? "bottom" : "top";
          const y = (node.y ?? 0) + (above ? -7 : 7);
          // 선이나 다른 이름과 겹쳐도 읽히게 글자의 둘레를 바탕색으로 두른다.
          context.lineWidth = 3 / scale;
          context.strokeStyle = "#ffffff";
          context.strokeText(node.label, node.x ?? 0, y);
          context.fillStyle = "#1f1f1f";
          context.fillText(node.label, node.x ?? 0, y);
        }}
        linkLabel={(link) => link.relationType}
        linkCurvature={(link) => link.curvature}
        linkColor={(link) => (path.relations.has(String(link.id)) ? PATH_COLOR : "#8a8a8a")}
        linkWidth={(link) => (path.relations.has(String(link.id)) ? 3 : 1)}
        linkDirectionalArrowLength={5}
        linkDirectionalArrowRelPos={1}
        onNodeClick={(node) => onCenter(String(node.id))}
        onEngineStop={fit}
      />
    </div>
  );
}
