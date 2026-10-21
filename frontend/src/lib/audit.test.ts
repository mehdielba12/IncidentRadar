import { describe, expect, it } from "vitest";
import { auditAction, auditResource, auditTarget } from "./audit";

describe("audit log", () => {
  it("names known changes and shows the route of the others", () => {
    expect(auditAction({ method: "PUT", route: "/api/rules/{id}" })).toBe("Règle modifiée");
    expect(auditAction({ method: "POST", route: "/api/something/new" })).toBe("POST /api/something/new");
  });

  it("links the target when it has a page", () => {
    expect(auditTarget({ route: "/api/incidents/{id}/assign", pathVariables: { id: "12" } })).toEqual({ label: "#12", to: "/incidents/12" });
    expect(auditTarget({ route: "/api/organization", pathVariables: {} })).toBeNull();
    expect(auditTarget({ route: "/api/services/{id}", pathVariables: { id: "3" } })).toEqual({ label: "#3", to: null });
    expect(auditResource("/api/rules/custom/{id}")).toBe("rules");
  });
});
