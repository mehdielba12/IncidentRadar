import { useQuery } from "@tanstack/react-query";
import { useEffect, useRef, useState } from "react";
import { Link } from "react-router";
import { api } from "../api/client";
import type { Incident } from "../api/types";
import { t } from "../i18n";
import { incidentTitle, severityLabel } from "../lib/incident";
import { pollInterval } from "../lib/live";
import { getAlertPreferences, playAlertSound } from "../preferences/alerts";

const TOAST_MS = 12_000;

/** Open incidents, polled for the navigation badge and the in-app notifications. */
export function useOpenIncidents() {
  return useQuery({
    queryKey: ["incidents", "open-nav"],
    queryFn: () => api<Incident[]>("/api/incidents", { query: { open: "true", limit: 100 } }),
    // Live events refresh this list as soon as an incident opens; polling is the safety net.
    refetchInterval: () => pollInterval(),
  });
}

/**
 * Shows a notification for every incident opened while the user is in the application, and puts the
 * number of open incidents in the tab title. Incidents already open when the page loads are not announced.
 */
export default function IncidentNotifier() {
  const open = useOpenIncidents();
  const seen = useRef<Set<number> | null>(null);
  const [toasts, setToasts] = useState<Incident[]>([]);

  useEffect(() => {
    const count = open.data?.length ?? 0;
    document.title = count > 0 ? `(${count}) IncidentRadar` : "IncidentRadar";
  }, [open.data]);

  useEffect(() => {
    if (!open.data) return;
    if (seen.current === null) {
      seen.current = new Set(open.data.map((i) => i.id));
      return;
    }
    const fresh = open.data.filter((i) => !seen.current!.has(i.id));
    fresh.forEach((i) => seen.current!.add(i.id));
    if (fresh.length === 0) return;
    announce(fresh);
    setToasts((current) => [...fresh, ...current].slice(0, 4));
    const ids = new Set(fresh.map((i) => i.id));
    const timer = setTimeout(() => setToasts((current) => current.filter((t) => !ids.has(t.id))), TOAST_MS);
    return () => clearTimeout(timer);
  }, [open.data]);

  if (toasts.length === 0) return null;
  return (
    <div className="toasts" role="status" aria-live="polite">
      {toasts.map((incident) => (
        <div key={incident.id} className={`toast incident-toast sev-border-${incident.severity}`}>
          <div className="row">
            <span className={`badge sev-${incident.severity}`}>{severityLabel(incident.severity)}</span>
            <strong>{t("toast.newIncident")}</strong>
            <span className="spacer" />
            <button
              className="link"
              aria-label={t("toast.closeNotification")}
              onClick={() => setToasts((current) => current.filter((x) => x.id !== incident.id))}
            >
              ✕
            </button>
          </div>
          <div>{incidentTitle(incident)}</div>
          <Link to={`/incidents/${incident.id}`}>{t("toast.viewIncident")}</Link>
        </div>
      ))}
    </div>
  );
}

/** Desktop notification and sound, as chosen in the profile, for incidents opened while the app is open. */
function announce(incidents: Incident[]) {
  const preferences = getAlertPreferences();
  if (preferences.sound) playAlertSound();
  if (!preferences.desktop || typeof Notification === "undefined" || Notification.permission !== "granted") return;
  for (const incident of incidents) {
    const notification = new Notification(`${severityLabel(incident.severity)} · ${t("toast.newIncident")}`, {
      body: incidentTitle(incident),
      tag: `incident-${incident.id}`,
    });
    notification.onclick = () => {
      window.focus();
      window.location.assign(`/incidents/${incident.id}`);
    };
  }
}
