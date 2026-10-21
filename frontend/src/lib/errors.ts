import type { ErrorGroup } from "../api/types";

/** First seen in the last 24 hours. */
export function isNewError(e: Pick<ErrorGroup, "firstSeen">, now: number = Date.now()): boolean {
  return now - Date.parse(e.firstSeen) < 24 * 3600_000;
}

/** Marked fixed, then seen again, and not handled since. */
export function isRegression(e: Pick<ErrorGroup, "regressedAt" | "status">): boolean {
  return e.regressedAt !== null && e.status === "UNRESOLVED";
}

export interface StackLine {
  text: string;
  kind: "header" | "app" | "library" | "cause" | "other";
}

const LIBRARY = [
  "java.",
  "javax.",
  "jdk.",
  "sun.",
  "com.sun.",
  "kotlin.",
  "org.springframework.",
  "org.apache.",
  "org.hibernate.",
  "jakarta.",
  "io.netty.",
  "reactor.",
  "com.fasterxml.",
  "tools.jackson.",
  "org.postgresql.",
  "com.zaxxer.",
  "io.micrometer.",
  "ch.qos.logback.",
  "org.slf4j.",
  "org.junit.",
];

/** Splits a Java stack trace into lines tagged so the application's own frames stand out. */
export function parseStackTrace(trace: string): StackLine[] {
  return trace.split(/\r?\n/).map((raw, i) => {
    const text = raw.replace(/\t/g, "    ");
    const frame = /^\s*at\s+(?:[\w.$-]+\/+)?([\w.$<>]+)\(/.exec(raw);
    if (frame) {
      const name = frame[1] ?? "";
      return { text, kind: LIBRARY.some((p) => name.startsWith(p)) ? "library" : "app" };
    }
    if (/^\s*Caused by:/.test(raw)) return { text, kind: "cause" };
    return { text, kind: i === 0 ? "header" : "other" };
  });
}
