// CSV export, saved filter views and JSON found in log messages.

/** RFC 4180 CSV: fields quoted when needed; a leading =, +, - or @ is neutralised (spreadsheet formula injection). */
export function toCsv(header: string[], rows: (string | number | null | undefined)[][]): string {
  const cell = (value: string | number | null | undefined) => {
    let text = value === null || value === undefined ? "" : String(value);
    if (/^[=+\-@\t\r]/.test(text)) text = `'${text}`;
    return /[",\n\r;]/.test(text) ? `"${text.replaceAll('"', '""')}"` : text;
  };
  return [header, ...rows].map((row) => row.map(cell).join(",")).join("\r\n") + "\r\n";
}

/** Saves text as a file (with a BOM, so spreadsheet software reads accents correctly). */
export function downloadFile(name: string, content: string, type = "text/csv;charset=utf-8") {
  const blob = new Blob([type.startsWith("text/csv") ? "﻿" + content : content], { type });
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = name;
  a.click();
  URL.revokeObjectURL(url);
}

export interface SavedView {
  name: string;
  /** the page's URL query, e.g. "level=ERROR&serviceId=3" */
  query: string;
}

const viewsKey = (page: string) => `ir_views_${page}`;

export function loadViews(page: string): SavedView[] {
  try {
    const views = JSON.parse(window.localStorage.getItem(viewsKey(page)) ?? "[]") as unknown;
    return Array.isArray(views) ? (views as SavedView[]).filter((v) => typeof v?.name === "string") : [];
  } catch {
    return [];
  }
}

export function saveViews(page: string, views: SavedView[]) {
  try {
    window.localStorage.setItem(viewsKey(page), JSON.stringify(views.slice(0, 12)));
  } catch {
    // storage full or disabled: the views simply are not kept
  }
}

/**
 * The JSON document in a log message, if any: the whole message ("{...}") or its end ("Request failed {...}").
 * Returns the text before it and the parsed value.
 */
export function extractJson(message: string): { prefix: string; value: unknown } | null {
  const trimmed = message.trim();
  const start = trimmed.search(/[[{]/);
  if (start < 0) return null;
  const end = Math.max(trimmed.lastIndexOf("}"), trimmed.lastIndexOf("]"));
  if (end <= start) return null;
  try {
    const value = JSON.parse(trimmed.slice(start, end + 1)) as unknown;
    if (value === null || typeof value !== "object") return null;
    return { prefix: trimmed.slice(0, start).trim(), value };
  } catch {
    return null;
  }
}
