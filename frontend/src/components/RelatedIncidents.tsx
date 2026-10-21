import { useQuery } from "@tanstack/react-query";
import { Link } from "react-router";
import { api } from "../api/client";
import type { RelatedIncident } from "../api/types";
import { t } from "../i18n";
import { pollInterval } from "../lib/live";
import { formatAgo } from "../lib/format";
import { incidentTitle, statusLabel } from "../lib/incident";

/**
 * Incidents of the same moment that are probably linked: same service, or failures on the same requests
 * (the request id propagated between services). Shown as an investigation lead, not a proof.
 */
export default function RelatedIncidents({ incidentId }: { incidentId: number }) {
  const related = useQuery({
    queryKey: ["related", incidentId],
    queryFn: () => api<RelatedIncident[]>(`/api/incidents/${incidentId}/related`),
    refetchInterval: () => pollInterval(),
  });
  if (!related.data || related.data.length === 0) return null;
  const origin = related.data.find((r) => r.probableOrigin);

  return (
    <div className="card grid" style={{ gap: 10 }}>
      <h2 style={{ margin: 0 }}>{t("related.title")}</h2>
      {origin && (
        <div className="notice">
          <strong>{t("related.origin", { id: origin.id, service: origin.serviceName })}</strong>{" "}
          {t("related.originText", { count: origin.sharedRequests, service: origin.serviceName })}
        </div>
      )}
      <ul className="ai-list">
        {related.data.map((r) => (
          <li key={r.id}>
            <Link to={`/incidents/${r.id}`}>
              #{r.id} {incidentTitle(r)}
            </Link>{" "}
            <span className={`badge status-${r.status}`}>{statusLabel(r.status)}</span>
            <div className="meta">
              {r.sameService ? t("related.sameService") : t("related.shared", { count: r.sharedRequests })}
              {r.probableOrigin && t("related.isOrigin")}
              {r.probableConsequence && t("related.isConsequence")}
              {t("related.opened", { ago: formatAgo(r.firstDetectedAt) })}
            </div>
          </li>
        ))}
      </ul>
    </div>
  );
}
