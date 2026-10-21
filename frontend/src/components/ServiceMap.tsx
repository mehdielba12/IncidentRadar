import {
  Background,
  Controls,
  Handle,
  MarkerType,
  Position,
  ReactFlow,
  type Edge,
  type Node,
  type NodeProps,
} from "@xyflow/react";
import "@xyflow/react/dist/style.css";
import { useMemo } from "react";
import type { TopologyEdge } from "../api/types";
import { t } from "../i18n";
import { healthLabel, type Health } from "../lib/health";
import { layout } from "../lib/topology";
import { effectiveTheme, useTheme } from "../preferences/theme";

export interface MapService {
  id: number;
  name: string;
  health: Health;
  /** one short line of figures under the name */
  detail?: string;
  /** e.g. "#78 ouvert" */
  incident?: string;
}

type ServiceNodeData = Omit<MapService, "id">;
type ServiceNode = Node<ServiceNodeData, "service">;

function ServiceNodeView({ data }: NodeProps<ServiceNode>) {
  return (
    <div className={`map-node health-${data.health}`} data-testid={`map-node-${data.name}`} data-health={data.health}>
      <Handle type="target" position={Position.Left} />
      <div className="map-node-name">{data.name}</div>
      <span className={`badge ${data.health}`}>{healthLabel(data.health)}</span>
      {data.detail && <div className="map-node-detail">{data.detail}</div>}
      {data.incident && <div className="map-node-incident">{data.incident}</div>}
      <Handle type="source" position={Position.Right} />
    </div>
  );
}

const nodeTypes = { service: ServiceNodeView };

/**
 * Services and the calls between them, discovered from shared request ids. A call is drawn red when
 * {@code failing} says the failure is spreading through it.
 */
export default function ServiceMap({
  services,
  edges,
  failing = () => false,
  height = 360,
}: {
  services: MapService[];
  edges: TopologyEdge[];
  failing?: (edge: TopologyEdge) => boolean;
  height?: number;
}) {
  useTheme(); // the map's own colours follow the theme
  const ids = services.map((s) => s.id);
  const idsKey = ids.join(",");
  const edgesKey = edges.map((e) => `${e.callerId}>${e.calleeId}`).join(",");
  // Positions only change when the shape of the map changes, not at every refresh or replay step.
  // eslint-disable-next-line react-hooks/exhaustive-deps
  const positions = useMemo(() => layout(ids, edges), [idsKey, edgesKey]);

  const nodes: ServiceNode[] = services.map(({ id, ...data }) => ({
    id: String(id),
    type: "service",
    position: positions.get(id) ?? { x: 0, y: 0 },
    data,
  }));
  const flowEdges: Edge[] = edges.map((e) => {
    const red = failing(e);
    const color = red ? "var(--bad)" : "var(--muted)";
    return {
      id: `${e.callerId}-${e.calleeId}`,
      source: String(e.callerId),
      target: String(e.calleeId),
      animated: true,
      label:
        e.failedCalls > 0
          ? t("map.callsFailed", { count: e.calls, failed: e.failedCalls })
          : t("map.calls", { count: e.calls }),
      className: red ? "map-edge failing" : "map-edge",
      style: { stroke: color, strokeWidth: red ? 3 : 1.5 },
      markerEnd: { type: MarkerType.ArrowClosed, color },
    };
  });

  return (
    <div className="service-map" style={{ height }} aria-label={t("map.aria")}>
      <ReactFlow
        // Fitted again when services come or go: fitView alone only applies to the first render.
        key={idsKey}
        nodes={nodes}
        edges={flowEdges}
        nodeTypes={nodeTypes}
        fitView
        fitViewOptions={{ padding: 0.25, maxZoom: 1.1 }}
        nodesConnectable={false}
        colorMode={effectiveTheme()}
        minZoom={0.3}
      >
        <Background gap={20} />
        <Controls showInteractive={false} />
      </ReactFlow>
    </div>
  );
}
