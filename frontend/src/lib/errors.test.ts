import { describe, expect, it } from "vitest";
import { isNewError, isRegression, parseStackTrace } from "./errors";

describe("errors", () => {
  it("tags application frames, library frames and causes", () => {
    const lines = parseStackTrace(
      [
        "java.net.SocketTimeoutException: Read timed out",
        "\tat java.base/sun.nio.ch.NioSocketImpl.timedRead(NioSocketImpl.java:278)",
        "\tat app//com.shop.PaymentClient.charge(PaymentClient.java:42)",
        "Caused by: java.io.IOException: boom",
        "\t... 12 more",
      ].join("\n"),
    );
    expect(lines.map((l) => l.kind)).toEqual(["header", "library", "app", "cause", "other"]);
    expect(lines[1]?.text.startsWith("    at")).toBe(true);
  });

  it("knows new errors and regressions", () => {
    const now = Date.parse("2026-10-21T12:00:00Z");
    expect(isNewError({ firstSeen: "2026-10-21T01:00:00Z" }, now)).toBe(true);
    expect(isNewError({ firstSeen: "2026-10-19T12:00:00Z" }, now)).toBe(false);
    expect(isRegression({ regressedAt: "2026-10-21T01:00:00Z", status: "UNRESOLVED" })).toBe(true);
    expect(isRegression({ regressedAt: "2026-10-21T01:00:00Z", status: "IGNORED" })).toBe(false);
    expect(isRegression({ regressedAt: null, status: "UNRESOLVED" })).toBe(false);
  });
});
