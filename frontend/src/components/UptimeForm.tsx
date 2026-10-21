import { useMutation, useQuery } from "@tanstack/react-query";
import { useState, type FormEvent } from "react";
import { api } from "../api/client";
import type { Service, UptimeCheck } from "../api/types";
import { t } from "../i18n";
import { formatDuration } from "../lib/format";

const INTERVALS = [30, 60, 120, 300, 600, 1800, 3600];

/** Creates a check, or edits `initial`. */
export default function UptimeForm({ initial, onSaved }: { initial?: UptimeCheck; onSaved: (check: UptimeCheck) => void }) {
  const services = useQuery({ queryKey: ["services"], queryFn: () => api<Service[]>("/api/services") });
  const [form, setForm] = useState({
    serviceId: initial?.serviceId ?? 0,
    name: initial?.name ?? "",
    url: initial?.url ?? "https://",
    method: initial?.method ?? "GET",
    expectedStatus: initial?.expectedStatus?.toString() ?? "",
    keyword: initial?.keyword ?? "",
    intervalSeconds: initial?.intervalSeconds ?? 60,
    timeoutMs: initial?.timeoutMs ?? 5000,
  });
  const active = services.data?.filter((s) => s.active || s.id === form.serviceId) ?? [];
  const serviceId = form.serviceId || active[0]?.id || 0;

  const save = useMutation({
    mutationFn: () =>
      api<UptimeCheck>(initial ? `/api/uptime/${initial.id}` : "/api/uptime", {
        method: initial ? "PUT" : "POST",
        body: {
          ...form,
          serviceId,
          name: form.name.trim(),
          url: form.url.trim(),
          expectedStatus: form.expectedStatus ? Number(form.expectedStatus) : null,
          keyword: form.method === "HEAD" ? "" : form.keyword.trim(),
          enabled: initial?.enabled ?? true,
        },
      }),
    onSuccess: onSaved,
  });

  function submit(event: FormEvent) {
    event.preventDefault();
    save.mutate();
  }

  const set = <K extends keyof typeof form>(key: K, value: (typeof form)[K]) => setForm({ ...form, [key]: value });
  return (
    <form className="grid" style={{ gap: 12 }} onSubmit={submit}>
      <div className="toolbar">
        <label>
          {t("common.service")}
          <select required value={serviceId} onChange={(e) => set("serviceId", Number(e.target.value))}>
            {active.map((s) => (
              <option key={s.id} value={s.id}>
                {s.name}
              </option>
            ))}
          </select>
        </label>
        <label>
          {t("uptime.name")}
          <input required maxLength={100} value={form.name} onChange={(e) => set("name", e.target.value)} placeholder="Accueil" />
        </label>
        <label style={{ flex: 1, minWidth: 240 }}>
          {t("uptime.url")}
          <input
            required
            type="url"
            maxLength={500}
            value={form.url}
            onChange={(e) => set("url", e.target.value)}
            placeholder="https://boutique.example/health"
          />
        </label>
      </div>
      <div className="toolbar">
        <label>
          {t("uptime.method")}
          <select value={form.method} onChange={(e) => set("method", e.target.value === "HEAD" ? "HEAD" : "GET")}>
            <option value="GET">GET</option>
            <option value="HEAD">HEAD</option>
          </select>
        </label>
        <label>
          {t("uptime.expectedStatus")}
          <input
            type="number"
            min={100}
            max={599}
            value={form.expectedStatus}
            onChange={(e) => set("expectedStatus", e.target.value)}
            placeholder={t("uptime.anyStatus")}
            style={{ width: 150 }}
          />
        </label>
        {form.method === "GET" && (
          <label>
            {t("uptime.keyword")}
            <input
              maxLength={200}
              value={form.keyword}
              onChange={(e) => set("keyword", e.target.value)}
              placeholder={t("uptime.keywordPlaceholder")}
            />
          </label>
        )}
        <label>
          {t("uptime.interval")}
          <select value={form.intervalSeconds} onChange={(e) => set("intervalSeconds", Number(e.target.value))}>
            {INTERVALS.map((s) => (
              <option key={s} value={s}>
                {formatDuration(s)}
              </option>
            ))}
          </select>
        </label>
        <label>
          {t("uptime.timeout")}
          <input
            type="number"
            min={500}
            max={30000}
            step={500}
            required
            value={form.timeoutMs}
            onChange={(e) => set("timeoutMs", Number(e.target.value))}
            style={{ width: 110 }}
          />
        </label>
        <button className="primary" type="submit" disabled={save.isPending || !serviceId}>
          {initial ? t("common.save") : t("uptime.create")}
        </button>
      </div>
      {save.isError && <div className="error-box">{save.error.message}</div>}
    </form>
  );
}
