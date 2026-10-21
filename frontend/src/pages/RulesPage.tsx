import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useState, type FormEvent } from "react";
import { api } from "../api/client";
import type { AlertRule, IncidentStats, RuleType, Severity } from "../api/types";
import { useAuth } from "../auth/AuthContext";
import { SkeletonCards } from "../components/Feedback";
import { t } from "../i18n";
import { formatCount } from "../lib/format";
import { formatThreshold, ruleName, severityLabel } from "../lib/incident";
import { toast } from "../lib/toast";
import { runbookSteps } from "../components/Runbook";
import CustomRules from "../components/CustomRules";

/** The threshold is edited in the unit the user thinks in (%, ms, s) and stored in the API's unit. */
const UNIT: Record<RuleType, { label: () => string; toInput: (v: number) => number; fromInput: (v: number) => number }> = {
  HIGH_ERROR_RATE: { label: () => "%", toInput: (v) => +(v * 100).toFixed(2), fromInput: (v) => v / 100 },
  HIGH_LATENCY: { label: () => "ms", toInput: (v) => v, fromInput: (v) => v },
  SILENT_SERVICE: { label: () => "s", toInput: (v) => v, fromInput: (v) => v },
  ANOMALY: { label: () => t("unit.stddev"), toInput: (v) => v, fromInput: (v) => v },
  SLO_BURN: { label: () => t("unit.budget"), toInput: (v) => v, fromInput: (v) => v },
  UPTIME: { label: () => t("unit.failuresShort"), toInput: (v) => v, fromInput: (v) => Math.round(v) },
  CUSTOM: { label: () => "", toInput: (v) => v, fromInput: (v) => v },
};

export default function RulesPage() {
  const { user } = useAuth();
  const rules = useQuery({ queryKey: ["rules"], queryFn: () => api<AlertRule[]>("/api/rules") });

  return (
    <>
      <div className="page-header">
        <div>
          <h1>{t("nav.rules")}</h1>
          <div className="meta">{t("rules.subtitle")}</div>
        </div>
      </div>
      {rules.isError && <div className="error-box">{rules.error.message}</div>}
      {rules.isPending && <SkeletonCards count={4} height={170} />}
      <div className="grid charts-grid">
        {rules.data
          ?.filter((rule) => rule.type !== "CUSTOM")
          .map((rule) =>
            user?.role === "ADMIN" ? <RuleEditor key={rule.id} rule={rule} /> : <RuleView key={rule.id} rule={rule} />,
          )}
      </div>
      {rules.data && <CustomRules rules={rules.data.filter((r) => r.type === "CUSTOM")} canEdit={user?.role === "ADMIN"} />}
    </>
  );
}

function RuleView({ rule }: { rule: AlertRule }) {
  return (
    <div className="card grid" style={{ gap: 8 }}>
      <RuleHeader rule={rule} />
      <div>
        {t("rules.threshold")} <strong>{formatThreshold(rule.type, rule.threshold)}</strong>
        {rule.type !== "SILENT_SERVICE" &&
          t("rules.window", { n: rule.windowSeconds / 60, count: formatCount(rule.minRequests) })}
      </div>
      <RunbookPreview runbook={rule.runbook} />
    </div>
  );
}

function RunbookPreview({ runbook }: { runbook: string }) {
  const steps = runbookSteps(runbook);
  if (steps.length === 0) return <div className="meta">{t("runbook.noneShort")}</div>;
  return (
    <details className="runbook-preview">
      <summary>{t("runbook.steps", { count: steps.length })}</summary>
      <ol>
        {steps.map((s, i) => (
          <li key={i}>{s}</li>
        ))}
      </ol>
    </details>
  );
}

function RuleHeader({ rule }: { rule: AlertRule }) {
  return (
    <>
      <div className="row">
        <h2 style={{ margin: 0 }}>{ruleName(rule.type)}</h2>
        <span className="spacer" />
        <span className={`badge sev-${rule.severity}`}>{severityLabel(rule.severity)}</span>
        {!rule.enabled && <span className="badge disabled">{t("rules.disabledBadge")}</span>}
      </div>
      <div className="meta">{t(`ruleDesc.${rule.type}` as const)}</div>
      <RuleActivity type={rule.type} />
    </>
  );
}

/** How many incidents the rule opened in the last 30 days, against the busiest rule. */
function RuleActivity({ type }: { type: RuleType }) {
  const stats = useQuery({
    queryKey: ["incident-stats", 30],
    queryFn: () => api<IncidentStats>("/api/incidents/stats", { query: { days: 30 } }),
  });
  if (!stats.data) return null;
  const count = stats.data.byRule.find((r) => r.ruleType === type)?.incidents ?? 0;
  const max = Math.max(1, ...stats.data.byRule.map((r) => r.incidents));
  return (
    <div className="rule-activity" title={t("rules.activity", { count })}>
      <span className="hbar-track">
        <span className="hbar-fill" style={{ width: `${(count / max) * 100}%` }} />
      </span>
      <span className="meta">{t("rules.activity", { count })}</span>
    </div>
  );
}

function RuleEditor({ rule }: { rule: AlertRule }) {
  const queryClient = useQueryClient();
  const unit = UNIT[rule.type];
  const [form, setForm] = useState({
    threshold: unit.toInput(rule.threshold),
    windowSeconds: rule.windowSeconds,
    minRequests: rule.minRequests,
    severity: rule.severity,
    enabled: rule.enabled,
    runbook: rule.runbook,
  });
  const [saved, setSaved] = useState(false);

  const save = useMutation({
    mutationFn: () =>
      api<AlertRule>(`/api/rules/${rule.id}`, {
        method: "PUT",
        body: { ...form, threshold: unit.fromInput(form.threshold) },
      }),
    onSuccess: () => {
      setSaved(true);
      toast.success(t("rules.saved"));
      void queryClient.invalidateQueries({ queryKey: ["rules"] });
    },
  });

  function submit(event: FormEvent) {
    event.preventDefault();
    setSaved(false);
    save.mutate();
  }

  const silent = rule.type === "SILENT_SERVICE" || rule.type === "UPTIME";
  return (
    <form className="card grid" style={{ gap: 12 }} onSubmit={submit}>
      <RuleHeader rule={rule} />
      <div className="toolbar">
        <label>
          {t("rules.thresholdUnit", { unit: unit.label() })}
          <input
            type="number"
            required
            min={0.01}
            step="any"
            max={rule.type === "HIGH_ERROR_RATE" ? 99.99 : rule.type === "ANOMALY" || rule.type === "UPTIME" ? 10 : rule.type === "SLO_BURN" ? 1000 : undefined}
            value={form.threshold}
            onChange={(e) => setForm({ ...form, threshold: Number(e.target.value) })}
            style={{ width: 110 }}
          />
        </label>
        {!silent && (
          <>
            <label>
              {t("rules.windowSeconds")}
              <input
                type="number"
                required
                min={30}
                max={3600}
                value={form.windowSeconds}
                onChange={(e) => setForm({ ...form, windowSeconds: Number(e.target.value) })}
                style={{ width: 100 }}
              />
            </label>
            <label>
              {t("rules.minRequests")}
              <input
                type="number"
                required
                min={1}
                value={form.minRequests}
                onChange={(e) => setForm({ ...form, minRequests: Number(e.target.value) })}
                style={{ width: 100 }}
              />
            </label>
          </>
        )}
        <label>
          {t("rules.severity")}
          <select value={form.severity} onChange={(e) => setForm({ ...form, severity: e.target.value as Severity })}>
            <option value="CRITICAL">{severityLabel("CRITICAL")}</option>
            <option value="WARNING">{severityLabel("WARNING")}</option>
          </select>
        </label>
        <label className="row" style={{ alignSelf: "center", color: "var(--text)" }}>
          <input
            type="checkbox"
            checked={form.enabled}
            onChange={(e) => setForm({ ...form, enabled: e.target.checked })}
          />
          {t("rules.enabled")}
        </label>
      </div>
      <label>
        {t("runbook.label")}
        <textarea
          rows={4}
          maxLength={4000}
          value={form.runbook}
          onChange={(e) => setForm({ ...form, runbook: e.target.value })}
          placeholder={t("runbook.placeholder")}
        />
        <span className="meta">
          {runbookSteps(form.runbook).length === 0
            ? t("runbook.hintEmpty")
            : t("runbook.hint", { count: runbookSteps(form.runbook).length })}
        </span>
      </label>
      <div className="row">
        <button className="primary" type="submit" disabled={save.isPending}>
          {t("common.save")}
        </button>
        {saved && <span className="meta">{t("rules.saved")}</span>}
        {save.isError && <span className="error-box">{save.error.message}</span>}
      </div>
    </form>
  );
}
