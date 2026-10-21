import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { Link } from "react-router";
import { api } from "../api/client";
import type { AlertRule, IncidentDetail } from "../api/types";
import { t } from "../i18n";
import { formatAgo } from "../lib/format";

/** The steps of a runbook: one per non-empty line, as the API counts them. */
export function runbookSteps(runbook: string): string[] {
  return runbook
    .split(/\r?\n/)
    .map((line) => line.trim())
    .filter(Boolean);
}

/** Each step's latest state, from the RUNBOOK_STEP events (oldest first). */
export function runbookState(detail: IncidentDetail): Map<number, { done: boolean; by: string | null; at: string }> {
  const state = new Map<number, { done: boolean; by: string | null; at: string }>();
  for (const e of detail.events) {
    if (e.type !== "RUNBOOK_STEP") continue;
    state.set(Number(e.payload.step), { done: Boolean(e.payload.done), by: e.authorName, at: e.createdAt });
  }
  return state;
}

/** The procedure of the incident's rule, as a checklist shared by everyone working on it. */
export default function Runbook({ detail, canAct }: { detail: IncidentDetail; canAct: boolean }) {
  const queryClient = useQueryClient();
  const { incident } = detail;
  const rules = useQuery({ queryKey: ["rules"], queryFn: () => api<AlertRule[]>("/api/rules") });
  const [asked, setAsked] = useState<{ step: number; done: boolean } | null>(null);
  const toggle = useMutation({
    mutationFn: (body: { step: number; done: boolean }) =>
      api<void>(`/api/incidents/${incident.id}/runbook`, { method: "POST", body }),
    // Pending until the incident is reloaded, so the box shows the requested state without flickering back.
    onSuccess: () => queryClient.invalidateQueries({ queryKey: ["timeline", incident.id] }),
  });

  const rule = rules.data?.find((r) => r.id === incident.ruleId);
  if (!rule) return null;
  const steps = runbookSteps(rule.runbook);
  if (steps.length === 0) {
    return (
      <div className="card runbook">
        <h2 style={{ margin: 0 }}>{t("runbook.title")}</h2>
        <p className="meta" style={{ marginBottom: 0 }}>
          {t("runbook.none")} <Link to="/rules">{t("runbook.write")}</Link>
        </p>
      </div>
    );
  }

  const state = runbookState(detail);
  const done = steps.filter((_, i) => state.get(i)?.done).length;
  return (
    <div className="card runbook">
      <div className="row">
        <h2 style={{ margin: 0 }}>{t("runbook.title")}</h2>
        <span className="spacer" />
        <span className="meta">{t("runbook.progress", { done, total: steps.length })}</span>
      </div>
      <span className="hbar-track" style={{ margin: "10px 0" }}>
        <span className="hbar-fill ok" style={{ width: `${(done / steps.length) * 100}%` }} />
      </span>
      <ol className="runbook-steps">
        {steps.map((step, i) => {
          const s = state.get(i);
          const pending = asked?.step === i ? asked.done : undefined;
          return (
            <li key={i} className={s?.done ? "done" : ""}>
              <label>
                <input
                  type="checkbox"
                  checked={pending ?? s?.done ?? false}
                  disabled={!canAct || asked !== null}
                  onChange={(e) => {
                    // Shown at once, kept until the incident is reloaded with the new state.
                    const request = { step: i, done: e.target.checked };
                    setAsked(request);
                    toggle.mutate(request, { onSettled: () => setAsked(null) });
                  }}
                />
                <span className="runbook-text">{step}</span>
              </label>
              {s?.done && (
                <div className="meta runbook-by">
                  {t("runbook.doneBy", { name: s.by ?? t("event.worker"), ago: formatAgo(s.at) })}
                </div>
              )}
            </li>
          );
        })}
      </ol>
      {toggle.isError && <div className="error-box">{toggle.error.message}</div>}
    </div>
  );
}
