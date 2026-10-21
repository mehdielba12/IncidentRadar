import { useQuery } from "@tanstack/react-query";
import { useEffect } from "react";
import { useParams } from "react-router";
import { ApiError, api } from "../api/client";
import type { PublicStatus, StatusPage as Status } from "../api/types";
import { RadarIcon } from "../components/Layout";
import { getLang, LANGS, setLang, t } from "../i18n";
import { formatDateTime, formatDuration, formatPercent } from "../lib/format";
import { ruleName } from "../lib/incident";

const TONE: Record<PublicStatus, string> = {
  OPERATIONAL: "ok",
  DEGRADED: "degraded",
  OUTAGE: "silent",
  MAINTENANCE: "maintenance",
};

/** Colour of one day: green from 99.9 %, amber from 99 %, red below; grey without traffic. */
function dayTone(availability: number | null): string {
  if (availability === null) return "none";
  if (availability >= 0.999) return "ok";
  if (availability >= 0.99) return "warn";
  return "bad";
}

/** The public status page of an organization: no sign-in, no metrics beyond availability, no people. */
export default function StatusPage() {
  const slug = useParams().slug ?? "";
  const status = useQuery({
    queryKey: ["status-page", slug],
    queryFn: () => api<Status>(`/api/status/${encodeURIComponent(slug)}`),
    refetchInterval: 60_000,
    retry: false,
  });

  useEffect(() => {
    if (status.data) document.title = `${status.data.organizationName} · ${t("status.title")}`;
  }, [status.data]);

  const notFound = status.error instanceof ApiError && status.error.status === 404;
  return (
    <div className="status-page">
      <header className="status-top">
        <span className="row" style={{ gap: 8 }}>
          <RadarIcon size={20} />
          <strong>{status.data?.organizationName ?? "IncidentRadar"}</strong>
        </span>
        <span className="spacer" />
        <select
          value={getLang()}
          onChange={(e) => setLang(e.target.value === "en" ? "en" : "fr")}
          aria-label={t("status.language")}
        >
          {LANGS.map((l) => (
            <option key={l.id} value={l.id}>
              {l.label}
            </option>
          ))}
        </select>
      </header>
      <main className="status-main">
        {status.isPending && <div className="status-banner neutral" aria-busy="true">{t("common.loading")}</div>}
        {status.isError && (
          <div className="status-banner neutral">{notFound ? t("status.notFound") : status.error.message}</div>
        )}
        {status.data && <Content data={status.data} />}
      </main>
      <footer className="status-footer meta">
        {t("status.poweredBy")} <strong>IncidentRadar</strong>
      </footer>
    </div>
  );
}

function Content({ data }: { data: Status }) {
  const open = data.incidents.filter((i) => i.status !== "RESOLVED");
  const past = data.incidents.filter((i) => i.status === "RESOLVED");
  return (
    <>
      <div className={`status-banner ${TONE[data.status]}`} role="status">
        <span className={`status-dot ${TONE[data.status]}`} aria-hidden="true" />
        <div>
          <div className="status-headline">{t(`status.overall.${data.status}` as const)}</div>
          <div className="meta">{t("status.updated", { date: formatDateTime(data.generatedAt) })}</div>
        </div>
      </div>

      {open.length > 0 && (
        <section className="card">
          <h2 style={{ marginTop: 0 }}>{t("status.ongoing")}</h2>
          <IncidentList incidents={open} />
        </section>
      )}

      <section className="card">
        <div className="row">
          <h2 style={{ margin: 0 }}>{t("status.services")}</h2>
          <span className="spacer" />
          <span className="meta">{t("status.last30")}</span>
        </div>
        {data.services.length === 0 && <p className="meta">{t("status.noServices")}</p>}
        {data.services.map((s) => (
          <div key={s.name} className="status-service">
            <div className="row">
              <strong>{s.name}</strong>
              <span className="spacer" />
              <span className="meta">{t("status.uptime", { value: formatPercent(s.availability) })}</span>
              <span className={`badge ${TONE[s.status]}`}>{t(`status.service.${s.status}` as const)}</span>
            </div>
            <div className="uptime-bars" role="img" aria-label={t("status.barsLabel", { name: s.name })}>
              {s.days.map((d) => (
                <span
                  key={d.day}
                  className={`uptime-day ${dayTone(d.availability)}`}
                  title={`${new Date(d.day).toLocaleDateString()} · ${
                    d.availability === null ? t("status.noData") : formatPercent(d.availability)
                  }`}
                />
              ))}
            </div>
            <div className="row meta uptime-axis">
              <span>{t("status.daysAgo", { count: s.days.length })}</span>
              <span className="spacer" />
              <span>{t("status.today")}</span>
            </div>
          </div>
        ))}
      </section>

      <section className="card">
        <h2 style={{ marginTop: 0 }}>{t("status.history")}</h2>
        {past.length === 0 ? <p className="meta">{t("status.noHistory")}</p> : <IncidentList incidents={past} />}
      </section>
    </>
  );
}

function IncidentList({ incidents }: { incidents: Status["incidents"] }) {
  return (
    <ol className="status-incidents">
      {incidents.map((i, index) => (
        <li key={`${i.serviceName}-${i.startedAt}-${index}`}>
          <div className="row">
            {/* What the team last published wins over the status computed from the incident. */}
            {i.updates[0] && i.status !== "RESOLVED" ? (
              <span className={`badge update-${i.updates[0].status}`}>{t(`status.update.${i.updates[0].status}` as const)}</span>
            ) : (
              <span className={`badge ${i.status === "RESOLVED" ? "ok" : i.severity === "CRITICAL" ? "silent" : "degraded"}`}>
                {t(`status.incident.${i.status}` as const)}
              </span>
            )}
            <strong>
              {i.serviceName} — {ruleName(i.ruleType)}
            </strong>
          </div>
          <div className="meta">
            {formatDateTime(i.startedAt)}
            {i.resolvedAt &&
              ` → ${formatDateTime(i.resolvedAt)} (${formatDuration((Date.parse(i.resolvedAt) - Date.parse(i.startedAt)) / 1000)})`}
          </div>
          {i.updates.length > 0 && (
            <ol className="status-updates">
              {i.updates.map((u) => (
                <li key={u.at}>
                  <span className={`badge update-${u.status}`}>{t(`status.update.${u.status}` as const)}</span>{" "}
                  <span className="meta">{formatDateTime(u.at)}</span>
                  <div>{u.message}</div>
                </li>
              ))}
            </ol>
          )}
        </li>
      ))}
    </ol>
  );
}
