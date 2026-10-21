import { describe, expect, it } from "vitest";
import type { IncidentDetail } from "../api/types";
import { runbookState, runbookSteps } from "../components/Runbook";
import { eventTitle } from "./timeline";

describe("runbook", () => {
  it("has one step per non-empty line, as the API counts them", () => {
    expect(runbookSteps("  Check the deployment \r\n\n Roll back\n   \n")).toEqual(["Check the deployment", "Roll back"]);
    expect(runbookSteps("")).toEqual([]);
  });

  it("keeps the latest state of each step", () => {
    const event = (id: number, step: number, done: boolean) => ({
      id,
      type: "RUNBOOK_STEP",
      authorId: 1,
      authorName: "Nadia",
      payload: { step, done, text: "x" },
      createdAt: `2026-10-10T10:0${id}:00Z`,
    });
    const detail = {
      incident: {} as IncidentDetail["incident"],
      events: [event(1, 0, true), event(2, 1, true), event(3, 0, false)],
    };
    const state = runbookState(detail);
    expect(state.get(0)?.done).toBe(false);
    expect(state.get(1)).toMatchObject({ done: true, by: "Nadia" });
    expect(state.has(2)).toBe(false);
  });
});

describe("event titles", () => {
  it("names the people paged and the escalation level", () => {
    expect(eventTitle("PAGED", { level: 1, names: ["Nadia"] }).title).toContain("Nadia");
    const escalated = eventTitle("ESCALATED", { level: 3, names: ["Sara", "Yacine"] }).title;
    expect(escalated).toContain("3");
    expect(escalated).toContain("Sara, Yacine");
  });

  it("says when a status changed from Slack", () => {
    const fromSlack = eventTitle("STATUS_CHANGED", { from: "OPEN", to: "IN_PROGRESS", via: "slack", slackUser: "omar" });
    expect(fromSlack.detail).toContain("@omar");
    expect(eventTitle("STATUS_CHANGED", { from: "OPEN", to: "RESOLVED" }).detail).toBeUndefined();
  });

  it("numbers runbook steps from 1", () => {
    const step = eventTitle("RUNBOOK_STEP", { step: 0, done: true, text: "Roll back" });
    expect(step.title).toContain("1");
    expect(step.detail).toBe("Roll back");
  });
});
