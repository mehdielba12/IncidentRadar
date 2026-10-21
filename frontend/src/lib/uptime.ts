import type { UptimeState } from "../api/types";

/** Badge colour of each check state. */
export const UPTIME_TONE: Record<UptimeState, string> = { UP: "ok", DOWN: "silent", PENDING: "neutral", PAUSED: "disabled" };
