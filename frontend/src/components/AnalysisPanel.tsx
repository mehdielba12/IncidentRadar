import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { api } from "../api/client";
import type { AiStatus, AnalysisRecord, IncidentDetail, Timeline } from "../api/types";
import { t } from "../i18n";
import { formatDateTime, formatTime } from "../lib/format";

/** Latest AI analysis stored in the incident history, if any. */
export function latestAnalysis(detail: IncidentDetail): AnalysisRecord | null {
  const events = detail.events.filter((e) => e.type === "AI_ANALYSIS");
  const last = events[events.length - 1];
  return last ? (last.payload as unknown as AnalysisRecord) : null;
}

interface Props {
  timeline: Timeline;
  canRequest: boolean;
  /** Called before jumping to a piece of evidence, so hidden logs are shown. */
  onShowEvidence: () => void;
}

/**
 * The assistant's analysis: facts with their evidence, ranked hypotheses, checks to run and missing
 * information. Each cited id links to the item in the timeline, so a claim can always be verified.
 */
export default function AnalysisPanel({ timeline, canRequest, onShowEvidence }: Props) {
  const queryClient = useQueryClient();
  const incidentId = timeline.detail.incident.id;
  const status = useQuery({ queryKey: ["ai-status"], queryFn: () => api<AiStatus>("/api/ai/status") });
  const analyze = useMutation({
    mutationFn: () => api<AnalysisRecord>(`/api/incidents/${incidentId}/analysis`, { method: "POST" }),
    onSuccess: () => void queryClient.invalidateQueries({ queryKey: ["timeline", incidentId] }),
  });
  const record = latestAnalysis(timeline.detail);

  function evidenceLabel(id: string): string {
    if (id.startsWith("M")) return t("ai.ev.metrics", { time: formatTime(id.slice(1)) });
    if (id.startsWith("D")) {
      const d = timeline.deployments.find((x) => `D${x.deployment.id}` === id);
      return d ? t("ai.ev.deployment", { version: d.deployment.version }) : id;
    }
    if (id.startsWith("L")) return t("ai.ev.log", { id: id.slice(1) });
    return t("ai.ev.event", { id: id.slice(1) });
  }

  function Evidence({ ids }: { ids: string[] }) {
    if (ids.length === 0) return <span className="badge degraded plain">{t("ai.noEvidence")}</span>;
    return (
      <span className="row" style={{ gap: 4 }}>
        {ids.map((id) =>
          id.startsWith("M") ? (
            <span key={id} className="badge neutral plain">
              {evidenceLabel(id)}
            </span>
          ) : (
            <a key={id} className="badge neutral plain evidence" href={`#ev-${id}`} onClick={onShowEvidence}>
              {evidenceLabel(id)}
            </a>
          ),
        )}
      </span>
    );
  }

  return (
    <div className="card grid" style={{ gap: 12 }}>
      <div className="row">
        <h2 style={{ margin: 0 }}>{t("ai.title")}</h2>
        <span className="spacer" />
        {status.data?.enabled && canRequest && (
          <button className="primary" disabled={analyze.isPending} onClick={() => analyze.mutate()}>
            {analyze.isPending ? t("ai.running") : record ? t("ai.rerun") : t("ai.run")}
          </button>
        )}
      </div>

      {status.data && !status.data.enabled && (
        <p className="meta" style={{ margin: 0 }}>
          {t("ai.notConfigured")}
        </p>
      )}
      {analyze.isPending && (
        <p className="meta" style={{ margin: 0 }}>
          {t("ai.reading")}
        </p>
      )}
      {analyze.isError && <div className="error-box">{analyze.error.message}</div>}

      {record && (
        <>
          <div className="notice">
            {t("ai.disclaimer")}
            {!record.analysis.evidenceSufficient && (
              <>
                {" "}
                <strong>{t("ai.insufficient")}</strong> {t("ai.insufficientText")}
              </>
            )}
          </div>
          <p style={{ margin: 0 }}>{record.analysis.summary}</p>

          <div>
            <h3 className="ai-heading">{t("ai.facts")}</h3>
            {record.analysis.facts.length === 0 ? (
              <p className="meta">{t("ai.noFacts")}</p>
            ) : (
              <ul className="ai-list">
                {record.analysis.facts.map((f, i) => (
                  <li key={i}>
                    {f.statement} <Evidence ids={f.evidence} />
                  </li>
                ))}
              </ul>
            )}
          </div>

          <div>
            <h3 className="ai-heading">{t("ai.hypotheses")}</h3>
            <ol className="ai-list">
              {record.analysis.hypotheses.map((h) => (
                <li key={h.rank}>
                  <div>
                    {h.statement}{" "}
                    <span className={`badge plain conf-${h.confidence}`}>{t(`ai.conf.${h.confidence}` as const)}</span>
                  </div>
                  <Evidence ids={h.evidence} />
                  {h.checks.length > 0 && (
                    <ul className="meta checks">
                      {h.checks.map((c, i) => (
                        <li key={i}>{t("ai.check", { check: c })}</li>
                      ))}
                    </ul>
                  )}
                </li>
              ))}
            </ol>
          </div>

          {record.analysis.missingInformation.length > 0 && (
            <div>
              <h3 className="ai-heading">{t("ai.missing")}</h3>
              <ul className="ai-list meta">
                {record.analysis.missingInformation.map((m, i) => (
                  <li key={i}>{m}</li>
                ))}
              </ul>
            </div>
          )}

          <p className="meta" style={{ margin: 0 }}>
            {record.model} · {formatDateTime(record.generatedAt)}
            {record.removedReferences > 0 && t("ai.removed", { count: record.removedReferences })}
          </p>
        </>
      )}
    </div>
  );
}
