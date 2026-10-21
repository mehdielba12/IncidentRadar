import type { Replay, ServiceMinute, TopologyEdge } from "../api/types";
import { t } from "../i18n";
import { ERROR_RATE_THRESHOLD, P95_THRESHOLD_MS, type Health } from "./health";

export interface Position {
  x: number;
  y: number;
}

const COLUMN = 420;
const ROW = 170;
/** Services without any call, side by side on a row. */
const LONE_PER_ROW = 3;

/**
 * Places the services left to right in the direction of the calls: a service is one column to the right
 * of its furthest caller. Services that call or are called by no one go on a last row.
 */
export function layout(ids: number[], edges: TopologyEdge[]): Map<number, Position> {
  const connected = new Set(edges.flatMap((e) => [e.callerId, e.calleeId]));
  const depth = new Map<number, number>();
  for (const id of ids) if (connected.has(id)) depth.set(id, 0);
  // Longest path from a caller; bounded so that services calling each other cannot loop forever.
  for (let pass = 0; pass < ids.length; pass++) {
    let changed = false;
    for (const e of edges) {
      const next = (depth.get(e.callerId) ?? 0) + 1;
      if (depth.has(e.calleeId) && next > depth.get(e.calleeId)! && next < ids.length) {
        depth.set(e.calleeId, next);
        changed = true;
      }
    }
    if (!changed) break;
  }

  const positions = new Map<number, Position>();
  const rowsUsed = new Map<number, number>();
  for (const id of ids) {
    const column = depth.get(id);
    if (column === undefined) continue;
    const row = rowsUsed.get(column) ?? 0;
    rowsUsed.set(column, row + 1);
    positions.set(id, { x: column * COLUMN, y: row * ROW });
  }
  // Services without calls go below, a few per row, so that a long list does not shrink the whole map.
  const lastRow = Math.max(0, ...rowsUsed.values());
  const perRow = Math.max(LONE_PER_ROW, rowsUsed.size);
  ids
    .filter((id) => !connected.has(id))
    .forEach((id, i) => positions.set(id, { x: (i % perRow) * COLUMN, y: (lastRow + Math.floor(i / perRow)) * ROW }));
  return positions;
}

/** Fewer requests in a minute say nothing reliable about the error rate or the latency. */
export const MIN_REQUESTS_PER_MINUTE = 5;

/**
 * Status of a service during one minute of a replay, with the dashboard's thresholds. A service that
 * sends heartbeats and goes quiet has lost its signal; one that never sent any has no data.
 */
export function minuteHealth(m: ServiceMinute | undefined, sendsHeartbeats: boolean): Health {
  if (!m || (m.requests === 0 && m.heartbeats === 0)) return sendsHeartbeats ? "silent" : "nodata";
  if (m.requests >= MIN_REQUESTS_PER_MINUTE) {
    if ((m.errorRate ?? 0) > ERROR_RATE_THRESHOLD) return "degraded";
    if ((m.p95Ms ?? 0) > P95_THRESHOLD_MS) return "degraded";
  }
  return "ok";
}

export const isTroubled = (h: Health) => h === "degraded" || h === "silent";

export interface FrameState {
  time: number;
  health: Map<number, Health>;
  metrics: Map<number, ServiceMinute>;
  /** incidents open at the end of this minute, per service */
  openIncidents: Map<number, Replay["incidents"]>;
  /** what happened during this minute, for the caption */
  events: string[];
}

export function frameState(replay: Replay, index: number): FrameState {
  const frame = replay.frames[index] ?? { time: replay.from, services: [] };
  const start = Date.parse(frame.time);
  const end = start + 60_000;
  const names = new Map(replay.services.map((s) => [s.id, s.name]));
  const heartbeating = new Set(
    replay.frames.flatMap((f) => f.services.filter((s) => s.heartbeats > 0).map((s) => s.serviceId)),
  );

  const metrics = new Map(frame.services.map((s) => [s.serviceId, s]));
  const health = new Map(replay.services.map((s) => [s.id, minuteHealth(metrics.get(s.id), heartbeating.has(s.id))]));

  const openIncidents = new Map<number, Replay["incidents"]>();
  for (const i of replay.incidents) {
    const opened = Date.parse(i.firstDetectedAt);
    const resolved = i.resolvedAt ? Date.parse(i.resolvedAt) : Infinity;
    if (opened < end && resolved >= end) {
      openIncidents.set(i.serviceId, [...(openIncidents.get(i.serviceId) ?? []), i]);
    }
  }

  const within = (t: string) => Date.parse(t) >= start && Date.parse(t) < end;
  const events = [
    ...replay.deployments
      .filter((d) => within(d.time))
      .map((d) => t("event.deploymentOn", { version: d.version, service: names.get(d.serviceId) ?? "?" })),
    ...replay.incidents
      .filter((i) => within(i.firstDetectedAt))
      .map((i) =>
        t("event.incidentOpened", {
          id: i.id,
          title: t(`ruleTitle.${i.ruleType}` as const, { service: names.get(i.serviceId) ?? "?" }),
        }),
      ),
  ];
  return { time: start, health, metrics, openIncidents, events };
}

/** A call is shown failing when both ends are in trouble: the failure is spreading through it. */
export function edgeFailing(edge: TopologyEdge, health: Map<number, Health>): boolean {
  return isTroubled(health.get(edge.calleeId) ?? "ok") && isTroubled(health.get(edge.callerId) ?? "ok");
}

/** The services in the order they got into trouble during the replay: the spread of the failure. */
export function propagation(replay: Replay): { serviceId: number; name: string; time: number }[] {
  const firsts = new Map<number, number>();
  replay.frames.forEach((_, index) => {
    const state = frameState(replay, index);
    for (const [id, h] of state.health) {
      if (isTroubled(h) && !firsts.has(id)) firsts.set(id, state.time);
    }
  });
  const names = new Map(replay.services.map((s) => [s.id, s.name]));
  return [...firsts.entries()]
    .map(([serviceId, time]) => ({ serviceId, name: names.get(serviceId) ?? `#${serviceId}`, time }))
    .sort((a, b) => a.time - b.time || callOrder(replay.edges, a.serviceId, b.serviceId) || a.name.localeCompare(b.name));
}

/**
 * Within the same minute, a called service fails before its caller reports the failure: the callee
 * comes first.
 */
function callOrder(edges: TopologyEdge[], a: number, b: number): number {
  if (edges.some((e) => e.callerId === b && e.calleeId === a)) return -1;
  if (edges.some((e) => e.callerId === a && e.calleeId === b)) return 1;
  return 0;
}
