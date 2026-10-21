import { describe, expect, it } from "vitest";
import { extractJson, toCsv } from "./export";

describe("CSV export", () => {
  it("quotes separators and neutralises spreadsheet formulas", () => {
    expect(toCsv(["a", "b"], [["x,y", 'say "hi"'], ["=SUM(A1)", null]])).toBe(
      'a,b\r\n"x,y","say ""hi"""\r\n\'=SUM(A1),\r\n',
    );
  });
});

describe("JSON in log messages", () => {
  it("finds a whole JSON message or a JSON tail", () => {
    expect(extractJson('{"user":"u1","status":500}')).toEqual({ prefix: "", value: { user: "u1", status: 500 } });
    expect(extractJson('Payment failed {"code":"TIMEOUT"}')).toEqual({
      prefix: "Payment failed",
      value: { code: "TIMEOUT" },
    });
  });

  it("ignores text that only looks like JSON", () => {
    expect(extractJson("Map{a=1}")).toBeNull();
    expect(extractJson("no braces here")).toBeNull();
    expect(extractJson("[42]")).toEqual({ prefix: "", value: [42] });
  });
});
