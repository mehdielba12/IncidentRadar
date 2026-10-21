// Formatting helpers, in the interface language. Missing values are shown as an em dash, never as 0.
import { getLang, locale, t } from "../i18n";

const NO_DATA = "—";

export function formatPercent(ratio: number | null | undefined): string {
  if (ratio === null || ratio === undefined) return NO_DATA;
  const percent = ratio * 100;
  if (percent > 0 && percent < 0.1) return getLang() === "fr" ? "< 0,1 %" : "< 0.1 %";
  return `${percent.toLocaleString(locale(), { maximumFractionDigits: 1 })} %`;
}

export function formatMs(ms: number | null | undefined): string {
  if (ms === null || ms === undefined) return NO_DATA;
  if (ms >= 1000) return `${(ms / 1000).toLocaleString(locale(), { maximumFractionDigits: 2 })} s`;
  return `${Math.round(ms).toLocaleString(locale())} ms`;
}

export function formatCount(n: number): string {
  return n.toLocaleString(locale());
}

/** Short form for chart axes: "2,5 M", "750 k". */
export function formatCompact(n: number): string {
  return n.toLocaleString(locale(), { notation: "compact", maximumFractionDigits: 1 });
}

/** A number with at most `digits` decimals. */
export function formatNumber(n: number, digits = 1): string {
  return n.toLocaleString(locale(), { maximumFractionDigits: digits });
}

/** "il y a 12 s", "3 min ago"… relative to `now`. */
export function formatAgo(iso: string | null | undefined, now: number = Date.now()): string {
  if (!iso) return t("common.never");
  const seconds = Math.max(0, Math.round((now - Date.parse(iso)) / 1000));
  if (seconds < 60) return t("format.ago.s", { n: seconds });
  const minutes = Math.round(seconds / 60);
  if (minutes < 60) return t("format.ago.min", { n: minutes });
  const hours = Math.round(minutes / 60);
  if (hours < 48) return t("format.ago.h", { n: hours });
  return t("format.ago.d", { n: Math.round(hours / 24) });
}

export function formatDateTime(iso: string): string {
  return new Date(iso).toLocaleString(locale(), { dateStyle: "short", timeStyle: "medium" });
}

/** Date and time to the minute, for schedules. */
export function formatDateMinute(iso: string): string {
  return new Date(iso).toLocaleString(locale(), { dateStyle: "short", timeStyle: "short" });
}

export function formatTime(iso: string, withSeconds = false): string {
  return new Date(iso).toLocaleTimeString(locale(), {
    hour: "2-digit",
    minute: "2-digit",
    second: withSeconds ? "2-digit" : undefined,
  });
}

export function formatDay(t: number): string {
  return new Date(t).toLocaleDateString(locale(), { day: "2-digit", month: "2-digit" });
}

/** "1:05" from a number of seconds; never negative. */
export function formatCountdown(seconds: number): string {
  const s = Math.max(0, Math.ceil(seconds));
  return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, "0")}`;
}

/** "1 h 05 min", "12 min", "45 s". */
export function formatDuration(seconds: number): string {
  const s = Math.max(0, Math.round(seconds));
  if (s < 60) return `${s} s`;
  const minutes = Math.round(s / 60);
  if (minutes < 60) return `${minutes} min`;
  if (minutes >= 48 * 60) return t("format.days", { d: Math.floor(minutes / 1440), h: Math.floor((minutes % 1440) / 60) });
  return `${Math.floor(minutes / 60)} h ${String(minutes % 60).padStart(2, "0")} min`;
}
