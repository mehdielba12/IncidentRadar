import { useQuery } from "@tanstack/react-query";
import { Link, useParams } from "react-router";
import { api } from "../api/client";
import type { Impact, RelatedIncident, Timeline } from "../api/types";
import { PageSkeleton } from "../components/Feedback";
import { t } from "../i18n";
import { buildPostmortem, toMarkdown } from "../lib/postmortem";

/** A post-mortem drafted from the incident's data, to print as PDF or download as Markdown and complete. */
export default function PostmortemPage() {
  const id = Number(useParams().id);
  const timeline = useQuery({ queryKey: ["timeline", id], queryFn: () => api<Timeline>(`/api/incidents/${id}/timeline`) });
  const impact = useQuery({ queryKey: ["impact", id], queryFn: () => api<Impact>(`/api/incidents/${id}/impact`) });
  const related = useQuery({
    queryKey: ["related", id],
    queryFn: () => api<RelatedIncident[]>(`/api/incidents/${id}/related`),
  });

  const error = timeline.error ?? impact.error ?? related.error;
  if (error) return <div className="error-box">{t("pm.unavailable", { error: error.message })}</div>;
  if (!timeline.data || !impact.data || !related.data) return <PageSkeleton />;

  const pm = buildPostmortem({ timeline: timeline.data, impact: impact.data, related: related.data });

  const download = () => {
    const blob = new Blob([toMarkdown(pm)], { type: "text/markdown;charset=utf-8" });
    const url = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = url;
    a.download = `postmortem-incident-${id}.md`;
    a.click();
    URL.revokeObjectURL(url);
  };

  return (
    <article className="postmortem">
      <div className="no-print row" style={{ justifyContent: "space-between", marginBottom: 16 }}>
        <Link to={`/incidents/${id}`}>{t("pm.back", { id })}</Link>
        <div className="row">
          <button onClick={() => window.print()}>{t("pm.print")}</button>
          <button className="primary" onClick={download}>
            {t("pm.download")}
          </button>
        </div>
      </div>

      <div className="card grid postmortem-doc" style={{ gap: 18 }}>
        <header>
          <h1 style={{ margin: 0 }}>{pm.title}</h1>
          <div className="meta">
            {t("pm.status", { status: pm.status })} · {t("pm.draft")}
          </div>
        </header>

        <section>
          <h2>{t("pm.summary")}</h2>
          <p>{pm.summary}</p>
          <dl className="pm-figures">
            {pm.keyFigures.map((f) => (
              <div key={f.label}>
                <dt>{f.label}</dt>
                <dd>{f.value}</dd>
              </div>
            ))}
          </dl>
        </section>

        <section>
          <h2>{t("pm.impact")}</h2>
          <div className="table-wrap">
            <table>
              <thead>
                <tr>
                  <th>{t("common.service")}</th>
                  <th>{t("pm.col.role")}</th>
                  <th>{t("pm.col.requests")}</th>
                  <th>{t("pm.col.failed")}</th>
                  <th>{t("pm.col.errorRate")}</th>
                  <th>{t("pm.col.p95")}</th>
                </tr>
              </thead>
              <tbody>
                {pm.impact.map((r) => (
                  <tr key={r.service}>
                    <td>{r.service}</td>
                    <td>{r.role}</td>
                    <td>{r.requests}</td>
                    <td>{r.failed}</td>
                    <td>{r.errorRate}</td>
                    <td>{r.worstP95}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </section>

        <section>
          <h2>{t("pm.chronology")}</h2>
          <ul className="pm-timeline">
            {pm.timeline.map((t, i) => (
              <li key={i}>
                <span className="mono">{t.at}</span> {t.text}
              </li>
            ))}
          </ul>
        </section>

        <section>
          <h2>{t("pm.leads")}</h2>
          <ul>
            {pm.leads.map((l, i) => (
              <li key={i}>
                <strong>{l.source}</strong> — {l.text}
              </li>
            ))}
          </ul>
        </section>

        <section>
          <h2>{t("pm.resolution")}</h2>
          <p>{pm.resolution}</p>
        </section>

        <section>
          <h2>{t("pm.followUps")}</h2>
          <ul className="pm-actions">
            {pm.followUps.map((f) => (
              <li key={f}>☐ {f}</li>
            ))}
          </ul>
        </section>
      </div>
    </article>
  );
}
