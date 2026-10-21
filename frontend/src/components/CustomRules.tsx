import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useState, type FormEvent } from "react";
import { api } from "../api/client";
import type { AlertRule, BusinessMetric, CustomKind, Service, Severity } from "../api/types";
import { t } from "../i18n";
import { formatMs, formatPercent } from "../lib/format";
import { severityLabel } from "../lib/incident";
import { toast } from "../lib/toast";
import { EmptyState } from "./EmptyState";

const KINDS: CustomKind[] = ["LOG_PATTERN", "ROUTE_LATENCY", "ROUTE_ERROR_RATE", "NEW_ERROR", "METRIC_BELOW", "METRIC_ABOVE", "METRIC_DROP"];
const WINDOWS = [60, 120, 300, 600, 900, 1800, 3600];

/** The organization's own rules: a short sentence each, and a form for administrators. */
export default function CustomRules({ rules, canEdit }: { rules: AlertRule[]; canEdit: boolean }) {
  const [editing, setEditing] = useState<AlertRule | "new" | null>(null);
  const services = useQuery({ queryKey: ["services"], queryFn: () => api<Service[]>("/api/services") });
  const serviceName = (id: number | null | undefined) =>
    id ? (services.data?.find((s) => s.id === id)?.name ?? `#${id}`) : t("custom.allServices");

  return (
    <section style={{ marginTop: 22 }}>
      <div className="page-header" style={{ marginBottom: 12 }}>
        <div>
          <h2 style={{ margin: 0 }}>{t("custom.title")}</h2>
          <div className="meta">{t("custom.subtitle")}</div>
        </div>
        {canEdit && editing === null && rules.length > 0 && (
          <button className="primary" onClick={() => setEditing("new")}>
            {t("custom.new")}
          </button>
        )}
      </div>
      {editing !== null && (
        <CustomRuleForm
          initial={editing === "new" ? undefined : editing}
          services={services.data ?? []}
          onDone={() => setEditing(null)}
        />
      )}
      {rules.length === 0 && editing === null && (
        <div className="card">
          <EmptyState
            compact
            kind="target"
            title={t("custom.none")}
            text={t("custom.noneText")}
            action={
              canEdit && (
                <button className="primary" onClick={() => setEditing("new")}>
                  {t("custom.new")}
                </button>
              )
            }
          />
        </div>
      )}
      {rules.length > 0 && (
        <div className="grid charts-grid">
          {rules.map((rule) => (
            <CustomRuleCard
              key={rule.id}
              rule={rule}
              service={serviceName(rule.serviceId)}
              canEdit={canEdit}
              onEdit={() => setEditing(rule)}
            />
          ))}
        </div>
      )}
    </section>
  );
}

/** "≥ 2 logs « OutOfMemory » in 5 min" */
export function customSummary(rule: AlertRule): string {
  const kind = rule.customKind ?? "LOG_PATTERN";
  const threshold =
    kind === "ROUTE_LATENCY"
      ? formatMs(rule.threshold)
      : kind === "ROUTE_ERROR_RATE" || kind === "METRIC_DROP"
        ? formatPercent(rule.threshold)
        : rule.threshold;
  return t(`custom.summary.${kind}` as const, {
    threshold,
    count: rule.threshold,
    pattern: rule.pattern ?? "",
    window: Math.round(rule.windowSeconds / 60),
  });
}

function CustomRuleCard(props: { rule: AlertRule; service: string; canEdit: boolean; onEdit: () => void }) {
  const { rule } = props;
  const queryClient = useQueryClient();
  const remove = useMutation({
    mutationFn: () => api<void>(`/api/rules/custom/${rule.id}`, { method: "DELETE" }),
    onSuccess: () => {
      toast.success(t("custom.deleted"));
      void queryClient.invalidateQueries({ queryKey: ["rules"] });
    },
    onError: (e) => toast.error(e.message),
  });
  return (
    <div className="card grid custom-rule" style={{ gap: 8 }}>
      <div className="row">
        <h3 style={{ margin: 0 }}>{rule.name}</h3>
        <span className="spacer" />
        <span className={`badge sev-${rule.severity}`}>{severityLabel(rule.severity)}</span>
        {!rule.enabled && <span className="badge disabled">{t("rules.disabledBadge")}</span>}
      </div>
      <div className="row" style={{ gap: 6, flexWrap: "wrap" }}>
        <span className="badge neutral plain">{t(`custom.kind.${rule.customKind ?? "LOG_PATTERN"}` as const)}</span>
        <span className="meta">{t("custom.on", { service: props.service })}</span>
      </div>
      <div className="custom-summary">{customSummary(rule)}</div>
      {props.canEdit && (
        <div className="row">
          <button onClick={props.onEdit}>{t("custom.edit")}</button>
          <button
            className="danger"
            disabled={remove.isPending}
            onClick={() => window.confirm(t("custom.deleteConfirm", { name: rule.name })) && remove.mutate()}
          >
            {t("custom.delete")}
          </button>
        </div>
      )}
    </div>
  );
}

function CustomRuleForm({ initial, services, onDone }: { initial?: AlertRule; services: Service[]; onDone: () => void }) {
  const queryClient = useQueryClient();
  const [kind, setKind] = useState<CustomKind>(initial?.customKind ?? "LOG_PATTERN");
  const percent = kind === "ROUTE_ERROR_RATE" || kind === "METRIC_DROP";
  const metrics = useQuery({
    queryKey: ["business-metrics"],
    queryFn: () => api<BusinessMetric[]>("/api/business-metrics"),
  });
  const [form, setForm] = useState({
    name: initial?.name ?? "",
    serviceId: initial?.serviceId?.toString() ?? "",
    pattern: initial?.pattern ?? "",
    logLevel: initial?.logLevel ?? "",
    threshold: initial
      ? initial.customKind === "ROUTE_ERROR_RATE" || initial.customKind === "METRIC_DROP"
        ? +(initial.threshold * 100).toFixed(2)
        : initial.threshold
      : 1,
    windowSeconds: initial?.windowSeconds ?? 300,
    minRequests: initial?.minRequests ?? 20,
    severity: initial?.severity ?? ("WARNING" as Severity),
    enabled: initial?.enabled ?? true,
    runbook: initial?.runbook ?? "",
  });
  const set = <K extends keyof typeof form>(key: K, value: (typeof form)[K]) => setForm({ ...form, [key]: value });

  function changeKind(next: CustomKind) {
    setKind(next);
    // A sensible starting threshold for each kind.
    setForm({
      ...form,
      threshold: next === "ROUTE_LATENCY" ? 1000 : next === "ROUTE_ERROR_RATE" ? 5 : next === "METRIC_DROP" ? 50 : 1,
      minRequests: next === "METRIC_DROP" ? 20 : form.minRequests,
      pattern: next === "ROUTE_LATENCY" || next === "ROUTE_ERROR_RATE" ? "/" : "",
      logLevel: "",
    });
  }

  const save = useMutation({
    mutationFn: () =>
      api<AlertRule>(initial ? `/api/rules/custom/${initial.id}` : "/api/rules/custom", {
        method: initial ? "PUT" : "POST",
        body: {
          ...form,
          kind,
          name: form.name.trim(),
          serviceId: form.serviceId ? Number(form.serviceId) : null,
          logLevel: kind === "LOG_PATTERN" && form.logLevel ? form.logLevel : null,
          threshold: percent ? form.threshold / 100 : form.threshold,
        },
      }),
    onSuccess: () => {
      toast.success(t("custom.saved"));
      void queryClient.invalidateQueries({ queryKey: ["rules"] });
      onDone();
    },
  });

  function submit(event: FormEvent) {
    event.preventDefault();
    save.mutate();
  }

  const route = kind === "ROUTE_LATENCY" || kind === "ROUTE_ERROR_RATE";
  const metric = kind === "METRIC_BELOW" || kind === "METRIC_ABOVE" || kind === "METRIC_DROP";
  return (
    <form className="card grid" style={{ gap: 12, marginBottom: 14 }} onSubmit={submit}>
      <div className="row">
        <h3 style={{ margin: 0 }}>{initial ? initial.name : t("custom.new")}</h3>
        <span className="spacer" />
        <button type="button" className="link" onClick={onDone}>
          {t("common.cancel")}
        </button>
      </div>
      <div className="segmented" role="group" aria-label={t("custom.kind")}>
        {KINDS.map((k) => (
          <button key={k} type="button" aria-pressed={kind === k} disabled={Boolean(initial)} onClick={() => changeKind(k)}>
            {t(`custom.kind.${k}` as const)}
          </button>
        ))}
      </div>
      <p className="meta" style={{ margin: 0 }}>
        {t(`custom.kindHelp.${kind}` as const)}
      </p>
      <div className="toolbar">
        <label>
          {t("common.name")}
          <input required maxLength={100} value={form.name} onChange={(e) => set("name", e.target.value)} />
        </label>
        <label>
          {t("common.service")}
          <select value={form.serviceId} onChange={(e) => set("serviceId", e.target.value)}>
            <option value="">{t("custom.allServices")}</option>
            {services.map((s) => (
              <option key={s.id} value={s.id}>
                {s.name}
              </option>
            ))}
          </select>
        </label>
        <label style={{ flex: 1, minWidth: 200 }}>
          {t(`custom.pattern.${kind}` as const)}
          <input
            required={kind !== "NEW_ERROR"}
            maxLength={200}
            value={form.pattern}
            onChange={(e) => set("pattern", e.target.value)}
            placeholder={route ? "/api/orders/{id}" : kind === "LOG_PATTERN" ? "OutOfMemoryError" : metric ? "orders" : ""}
            className={route || metric ? "mono" : undefined}
            list={metric ? "metric-names" : undefined}
          />
        </label>
        {metric && (
          <datalist id="metric-names">
            {[...new Set(metrics.data?.map((m) => m.name))].map((n) => (
              <option key={n} value={n} />
            ))}
          </datalist>
        )}
        {kind === "LOG_PATTERN" && (
          <label>
            {t("custom.level")}
            <select value={form.logLevel} onChange={(e) => set("logLevel", e.target.value)}>
              <option value="">{t("custom.anyLevel")}</option>
              <option value="WARN">{t("custom.levelWarn")}</option>
              <option value="ERROR">{t("custom.levelError")}</option>
            </select>
          </label>
        )}
      </div>
      <div className="toolbar">
        <label>
          {t(`custom.threshold.${kind}` as const)}
          <input
            type="number"
            required
            min={percent ? 0.01 : 1}
            max={percent ? 99.99 : undefined}
            step={percent ? "any" : 1}
            value={form.threshold}
            onChange={(e) => set("threshold", Number(e.target.value))}
            style={{ width: 120 }}
          />
        </label>
        <label>
          {t("rules.windowSeconds")}
          <select value={form.windowSeconds} onChange={(e) => set("windowSeconds", Number(e.target.value))}>
            {WINDOWS.map((w) => (
              <option key={w} value={w}>
                {w}
              </option>
            ))}
          </select>
        </label>
        {(route || kind === "METRIC_DROP") && (
          <label>
            {kind === "METRIC_DROP" ? t("custom.minBaseline") : t("rules.minRequests")}
            <input
              type="number"
              required
              min={1}
              value={form.minRequests}
              onChange={(e) => set("minRequests", Number(e.target.value))}
              style={{ width: 100 }}
            />
          </label>
        )}
        <label>
          {t("rules.severity")}
          <select value={form.severity} onChange={(e) => set("severity", e.target.value as Severity)}>
            <option value="CRITICAL">{severityLabel("CRITICAL")}</option>
            <option value="WARNING">{severityLabel("WARNING")}</option>
          </select>
        </label>
        <label className="row" style={{ alignSelf: "center", color: "var(--text)" }}>
          <input type="checkbox" checked={form.enabled} onChange={(e) => set("enabled", e.target.checked)} />
          {t("rules.enabled")}
        </label>
      </div>
      <label>
        {t("runbook.label")}
        <textarea rows={3} maxLength={4000} value={form.runbook} onChange={(e) => set("runbook", e.target.value)} />
      </label>
      <div className="row">
        <button className="primary" type="submit" disabled={save.isPending}>
          {t("common.save")}
        </button>
      </div>
      {save.isError && <div className="error-box">{save.error.message}</div>}
    </form>
  );
}
