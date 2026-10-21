import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useState, type FormEvent } from "react";
import { api } from "../api/client";
import type { RuleType, Service, Silence } from "../api/types";
import { useAuth } from "../auth/AuthContext";
import { EmptyState } from "../components/EmptyState";
import { Skeleton } from "../components/Feedback";
import { t } from "../i18n";
import { formatDateMinute, formatDuration } from "../lib/format";
import { useNow } from "../lib/hooks";
import { ruleName } from "../lib/incident";
import { toast } from "../lib/toast";

const RULES: RuleType[] = ["HIGH_ERROR_RATE", "HIGH_LATENCY", "SILENT_SERVICE", "ANOMALY", "SLO_BURN", "UPTIME", "CUSTOM"];
const DURATIONS = [30, 60, 120, 240, 480, 1440];

/** Maintenance windows: while one is active, the matching rules open no incident. */
export default function SilencesPage() {
  const { user } = useAuth();
  const canEdit = user?.role === "DEVELOPER" || user?.role === "ADMIN";
  const silences = useQuery({
    queryKey: ["silences"],
    queryFn: () => api<Silence[]>("/api/silences"),
    refetchInterval: 30_000,
  });
  const current = silences.data?.filter((s) => s.state === "ACTIVE" || s.state === "SCHEDULED") ?? [];
  const past = silences.data?.filter((s) => s.state === "ENDED" || s.state === "CANCELLED") ?? [];

  return (
    <>
      <div className="page-header">
        <div>
          <h1>{t("nav.silences")}</h1>
          <div className="meta">{t("silences.subtitle")}</div>
        </div>
      </div>
      {canEdit && <SilenceForm />}
      {silences.isError && <div className="error-box">{silences.error.message}</div>}
      <div className="card" style={{ marginTop: 14 }}>
        <h2 style={{ marginTop: 0 }}>{t("silences.current")}</h2>
        {silences.isPending && <Skeleton height={90} />}
        {silences.isSuccess && current.length === 0 && (
          <EmptyState compact kind="quiet" title={t("silences.none")} text={t("silences.noneText")} />
        )}
        {current.length > 0 && <SilenceTable silences={current} canEdit={canEdit} />}
      </div>
      {past.length > 0 && (
        <div className="card" style={{ marginTop: 14 }}>
          <h2 style={{ marginTop: 0 }}>{t("silences.past")}</h2>
          <SilenceTable silences={past} canEdit={false} />
        </div>
      )}
    </>
  );
}

function SilenceTable({ silences, canEdit }: { silences: Silence[]; canEdit: boolean }) {
  const queryClient = useQueryClient();
  const now = useNow(15_000);
  const cancel = useMutation({
    mutationFn: (id: number) => api<Silence>(`/api/silences/${id}`, { method: "DELETE" }),
    onSuccess: () => {
      toast.success(t("silences.cancelled"));
      void queryClient.invalidateQueries({ queryKey: ["silences"] });
    },
    onError: (error) => toast.error(error.message),
  });

  return (
    <div className="table-wrap">
      <table>
        <thead>
          <tr>
            <th>{t("common.state")}</th>
            <th>{t("silences.scope")}</th>
            <th>{t("silences.window")}</th>
            <th>{t("silences.reason")}</th>
            {canEdit && <th />}
          </tr>
        </thead>
        <tbody>
          {silences.map((s) => {
            const end = Date.parse(s.endsAt);
            const start = Date.parse(s.startsAt);
            const progress = s.state === "ACTIVE" ? Math.min(1, Math.max(0, (now - start) / (end - start))) : null;
            return (
              <tr key={s.id}>
                <td>
                  <span className={`badge silence-${s.state}${s.state === "ACTIVE" ? " pulse" : ""}`}>
                    {t(`silences.state.${s.state}` as const)}
                  </span>
                </td>
                <td>
                  <strong>{s.serviceName ?? t("silences.allServices")}</strong>
                  <div className="meta">{s.ruleType ? ruleName(s.ruleType) : t("silences.allRules")}</div>
                </td>
                <td>
                  <div className="mono">
                    {formatDateMinute(s.startsAt)} → {formatDateMinute(s.cancelledAt ?? s.endsAt)}
                  </div>
                  {progress !== null && (
                    <div className="silence-progress" title={t("silences.remaining", { d: formatDuration((end - now) / 1000) })}>
                      <span className="hbar-track">
                        <span className="hbar-fill" style={{ width: `${progress * 100}%` }} />
                      </span>
                      <span className="meta">{t("silences.remaining", { d: formatDuration(Math.max(0, (end - now) / 1000)) })}</span>
                    </div>
                  )}
                  {s.state === "SCHEDULED" && (
                    <div className="meta">{t("silences.startsIn", { d: formatDuration(Math.max(0, (start - now) / 1000)) })}</div>
                  )}
                </td>
                <td>
                  {s.reason || <span className="meta">{t("common.none")}</span>}
                  <div className="meta">{t("silences.by", { name: s.createdBy })}</div>
                </td>
                {canEdit && (
                  <td style={{ textAlign: "right" }}>
                    <button disabled={cancel.isPending} onClick={() => cancel.mutate(s.id)}>
                      {s.state === "ACTIVE" ? t("silences.end") : t("common.cancel")}
                    </button>
                  </td>
                )}
              </tr>
            );
          })}
        </tbody>
      </table>
    </div>
  );
}

/** A datetime-local value (local time, no seconds) for an instant. */
function localInput(ms: number): string {
  const d = new Date(ms - new Date(ms).getTimezoneOffset() * 60_000);
  return d.toISOString().slice(0, 16);
}

function SilenceForm() {
  const queryClient = useQueryClient();
  const services = useQuery({ queryKey: ["services"], queryFn: () => api<Service[]>("/api/services") });
  const [serviceId, setServiceId] = useState("");
  const [ruleType, setRuleType] = useState("");
  const [later, setLater] = useState(false);
  const [startsAt, setStartsAt] = useState(() => localInput(Date.now() + 3_600_000));
  const [duration, setDuration] = useState(60);
  const [reason, setReason] = useState("");

  const create = useMutation({
    mutationFn: () =>
      api<Silence>("/api/silences", {
        method: "POST",
        body: {
          serviceId: serviceId ? Number(serviceId) : null,
          ruleType: ruleType || null,
          startsAt: later ? new Date(startsAt).toISOString() : null,
          durationMinutes: duration,
          reason: reason.trim(),
        },
      }),
    onSuccess: () => {
      toast.success(t("silences.created"));
      setReason("");
      void queryClient.invalidateQueries({ queryKey: ["silences"] });
    },
  });

  function submit(event: FormEvent) {
    event.preventDefault();
    create.mutate();
  }

  return (
    <form className="card grid" style={{ gap: 12 }} onSubmit={submit}>
      <h2 style={{ margin: 0 }}>{t("silences.new")}</h2>
      <div className="toolbar">
        <label>
          {t("common.service")}
          <select value={serviceId} onChange={(e) => setServiceId(e.target.value)}>
            <option value="">{t("silences.allServices")}</option>
            {services.data
              ?.filter((s) => s.active)
              .map((s) => (
                <option key={s.id} value={s.id}>
                  {s.name}
                </option>
              ))}
          </select>
        </label>
        <label>
          {t("silences.rule")}
          <select value={ruleType} onChange={(e) => setRuleType(e.target.value)}>
            <option value="">{t("silences.allRules")}</option>
            {RULES.map((r) => (
              <option key={r} value={r}>
                {ruleName(r)}
              </option>
            ))}
          </select>
        </label>
        <label>
          {t("silences.duration")}
          <select value={duration} onChange={(e) => setDuration(Number(e.target.value))}>
            {DURATIONS.map((m) => (
              <option key={m} value={m}>
                {formatDuration(m * 60)}
              </option>
            ))}
          </select>
        </label>
        <label className="row" style={{ alignSelf: "center", color: "var(--text)" }}>
          <input type="checkbox" checked={later} onChange={(e) => setLater(e.target.checked)} />
          {t("silences.later")}
        </label>
        {later && (
          <label>
            {t("silences.startsAt")}
            <input type="datetime-local" required value={startsAt} onChange={(e) => setStartsAt(e.target.value)} />
          </label>
        )}
        <label style={{ flex: 1, minWidth: 200 }}>
          {t("silences.reason")}
          <input
            maxLength={300}
            value={reason}
            onChange={(e) => setReason(e.target.value)}
            placeholder={t("silences.reasonPlaceholder")}
          />
        </label>
        <button className="primary" type="submit" disabled={create.isPending}>
          {t("silences.create")}
        </button>
      </div>
      {create.isError && <div className="error-box">{create.error.message}</div>}
    </form>
  );
}
