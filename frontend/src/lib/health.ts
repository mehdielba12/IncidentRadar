import { t } from "../i18n";
import type { ServiceOverview } from "../api/types";

export type Health = "ok" | "degraded" | "silent" | "nodata" | "disabled";

// Same thresholds as the initial alert rules of the specification.
export const ERROR_RATE_THRESHOLD = 0.05;
export const P95_THRESHOLD_MS = 1000;
export const HEARTBEAT_TIMEOUT_MS = 60_000;
export const MIN_REQUESTS = 20;

/**
 * Status shown on a service card. Without data the service is never shown as healthy, and a
 * missing heartbeat means the signal is lost, not that the application is down.
 */
export function healthOf(s: ServiceOverview, now: number = Date.now()): Health {
  if (!s.active) return "disabled";
  const heartbeatAge = s.lastHeartbeat ? now - Date.parse(s.lastHeartbeat) : null;
  if (s.requestCount === 0 && heartbeatAge === null) return "nodata";
  if (heartbeatAge === null || heartbeatAge > HEARTBEAT_TIMEOUT_MS) return "silent";
  if (s.requestCount >= MIN_REQUESTS) {
    if ((s.errorRate ?? 0) > ERROR_RATE_THRESHOLD) return "degraded";
    if ((s.p95Ms ?? 0) > P95_THRESHOLD_MS) return "degraded";
  }
  return "ok";
}

export function healthLabel(health: Health): string {
  return t(`health.${health}` as const);
}
