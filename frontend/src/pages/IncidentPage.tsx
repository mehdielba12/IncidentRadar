import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useState, type FormEvent } from "react";
import { Link, useParams, useSearchParams } from "react-router";
import { ApiError, api } from "../api/client";
import type { Assignee, IncidentDetail, Timeline } from "../api/types";
import { useAuth } from "../auth/AuthContext";
import AnalysisPanel from "../components/AnalysisPanel";
import MetricChart, { type Point } from "../components/MetricChart";
import IncidentReplay from "../components/IncidentReplay";
import RelatedIncidents from "../components/RelatedIncidents";
import Runbook from "../components/Runbook";
import WarRoom from "../components/WarRoom";
import { PageSkeleton } from "../components/Feedback";
import { t } from "../i18n";
import { pollInterval } from "../lib/live";
import { formatAgo, formatCount, formatDateTime, formatMs, formatPercent } from "../lib/format";
import { ERROR_RATE_THRESHOLD, P95_THRESHOLD_MS } from "../lib/health";
import { useNow } from "../lib/hooks";
import { describeTrigger, incidentTitle, isOpen, ruleLabel, severityLabel, statusLabel } from "../lib/incident";
import { buildTimeline, type TimelineItemKind } from "../lib/timeline";
import { toast } from "../lib/toast";

const KINDS: TimelineItemKind[] = ["event", "deployment", "log"];
const TABS = ["overview", "warroom", "timeline", "replay", "analysis"] as const;
type Tab = (typeof TABS)[number];
const LOGS_SHOWN = 40;

/** Investigation page: what happened, the evidence around it, and the actions to take. */
export default function IncidentPage() {
  const id = Number(useParams().id);
  const { user } = useAuth();
  const canAct = user?.role === "DEVELOPER" || user?.role === "ADMIN";
  const [showAllLogs, setShowAllLogs] = useState(false);
  const now = useNow();
  // The tab is in the URL: a link can open the replay or the timeline directly.
  const [params, setParams] = useSearchParams();
  const tab: Tab = TABS.find((t) => t === params.get("tab")) ?? "overview";
  const selectTab = (next: Tab) => {
    const updated = new URLSearchParams(params);
    if (next === "overview") updated.delete("tab");
    else updated.set("tab", next);
    setParams(updated, { replace: true });
  };

  const timeline = useQuery({
    queryKey: ["timeline", id],
    queryFn: () => api<Timeline>(`/api/incidents/${id}/timeline`),
    refetchInterval: () => pollInterval(),
  });

  if (timeline.isError) {
    const notFound = timeline.error instanceof ApiError && timeline.error.status === 404;
    return <div className="error-box">{notFound ? t("incident.notFound") : timeline.error.message}</div>;
  }
  if (!timeline.data) return <PageSkeleton />;

  const { incident } = timeline.data.detail;
  return (
    <>
      <div className="meta" style={{ marginBottom: 8 }}>
        <Link to="/incidents">{t("incident.back")}</Link>
      </div>
      <div className="page-header">
        <div>
          <div className="row">
            <h1>{incidentTitle(incident)}</h1>
            <span className={`badge sev-${incident.severity}`}>{severityLabel(incident.severity)}</span>
            <span className={`badge status-${incident.status}`}>{statusLabel(incident.status)}</span>
          </div>
          <div className="meta">
            {t("incident.meta", {
              id: incident.id,
              service: incident.serviceName,
              rule: ruleLabel(incident),
              ago: formatAgo(incident.firstDetectedAt, now),
            })}
            {incident.assigneeName && t("incident.metaAssignee", { name: incident.assigneeName })}
          </div>
        </div>
        <Link className="btn" to={`/incidents/${incident.id}/postmortem`}>
          {t("incident.postmortem")}
        </Link>
      </div>

      <div className="tabs" role="tablist" aria-label={t("incident.tabs")}>
        {TABS.map((id) => (
          <button
            key={id}
            role="tab"
            id={`tab-${id}`}
            aria-selected={tab === id}
            aria-controls={`panel-${id}`}
            className={tab === id ? "tab active" : "tab"}
            onClick={() => selectTab(id)}
          >
            {t(`incident.tab.${id}` as const)}
            {id === "timeline" && <span className="tab-count">{timelineCount(timeline.data)}</span>}
            {id === "analysis" && hasAnalysis(timeline.data) && <span className="tab-dot" aria-hidden="true" />}
          </button>
        ))}
      </div>

      <div className="grid incident-layout">
        <div className="grid" style={{ alignContent: "start" }} role="tabpanel" id={`panel-${tab}`} aria-labelledby={`tab-${tab}`}>
          {tab === "overview" && (
            <>
              <Summary timeline={timeline.data} />
              <RelatedIncidents incidentId={incident.id} />
              <Charts timeline={timeline.data} />
            </>
          )}
          {tab === "timeline" && (
            <TimelineList timeline={timeline.data} showAllLogs={showAllLogs} onShowAllLogs={() => setShowAllLogs(true)} />
          )}
          {tab === "replay" && <IncidentReplay incidentId={incident.id} />}
          {tab === "warroom" && <WarRoom incidentId={incident.id} canAct={canAct} />}
          {tab === "analysis" && (
            <AnalysisPanel
              timeline={timeline.data}
              canRequest={canAct}
              onShowEvidence={() => {
                // Evidence lives in the timeline: show it, every log included, then scroll to the cited item.
                setShowAllLogs(true);
                selectTab("timeline");
                window.setTimeout(() => {
                  const target = document.getElementById(window.location.hash.slice(1));
                  target?.scrollIntoView({ behavior: "smooth", block: "center" });
                }, 80);
              }}
            />
          )}
        </div>
        <div className="grid" style={{ alignContent: "start" }}>
          {canAct && isOpen(incident) && <Actions detail={timeline.data.detail} myId={user!.id} />}
          <Runbook detail={timeline.data.detail} canAct={canAct && isOpen(incident)} />
          {canAct && <CommentForm incidentId={incident.id} />}
          {!canAct && <div className="card meta">{t("incident.readOnly")}</div>}
        </div>
      </div>
    </>
  );
}

function timelineCount(timeline: Timeline): number {
  return timeline.detail.events.length + timeline.deployments.length + timeline.logs.length;
}

function hasAnalysis(timeline: Timeline): boolean {
  return timeline.detail.events.some((e) => e.type === "AI_ANALYSIS");
}

function Summary({ timeline }: { timeline: Timeline }) {
  const { incident } = timeline.detail;
  const hints = timeline.deployments.filter((d) => d.minutesBeforeDetection !== null);
  return (
    <div className="card grid" style={{ gap: 10 }}>
      <h2 style={{ margin: 0 }}>{t("incident.summary")}</h2>
      <div className="finding">{describeTrigger(incident.ruleType, incident.triggerValues)}</div>
      <div className="meta">
        {t("incident.detections", {
          first: formatDateTime(incident.firstDetectedAt),
          last: formatDateTime(incident.lastDetectedAt),
          count: incident.detectionCount,
        })}
        {isOpen(incident) && (
          <>
            {" "}
            ·{" "}
            <span className={`badge ${incident.conditionActive ? "silent pulse" : "ok"}`}>
              {incident.conditionActive ? t("incidents.ongoing") : t("incidents.cleared")}
            </span>
          </>
        )}
      </div>
      {hints.map((h) => (
        <div key={h.deployment.id} className="notice">
          <strong>{t("incident.hintLabel")}</strong>{" "}
          {t("incident.hint", {
            version: h.deployment.version,
            when:
              h.minutesBeforeDetection === 0
                ? t("incident.hintLessThanMinute")
                : t("incident.hintMinutes", { n: h.minutesBeforeDetection ?? 0 }),
          })}
        </div>
      ))}
      {incident.ruleType === "SILENT_SERVICE" && (
        <div className="meta">{t("incident.silentNote")}</div>
      )}
    </div>
  );
}

function Charts({ timeline }: { timeline: Timeline }) {
  const { incident } = timeline.detail;
  const points: Point[] = timeline.metrics.buckets.map((b) => ({
    t: Date.parse(b.time),
    requests: b.requests,
    errorRate: b.errorRate,
    p95: b.p95Ms,
  }));
  const deployments = timeline.deployments.map((d) => d.deployment);
  const markers = [{ x: Date.parse(incident.firstDetectedAt), label: t("chart.detection"), color: "var(--bad)" }];
  if (incident.resolvedAt) {
    markers.push({ x: Date.parse(incident.resolvedAt), label: t("chart.resolved"), color: "var(--ok)" });
  }
  const subtitle = `${formatDateTime(timeline.from)} → ${formatDateTime(timeline.to)}`;

  return (
    <div className="grid charts-grid">
      <MetricChart
        title={t("chart.errorRate")}
        subtitle={subtitle}
        data={points}
        dataKey="errorRate"
        kind="line"
        color="var(--chart-2)"
        format={formatPercent}
        deployments={deployments}
        threshold={{ value: ERROR_RATE_THRESHOLD, label: t("chart.threshold5") }}
        markers={markers}
        syncId="incident"
      />
      <MetricChart
        title={t("chart.p95")}
        data={points}
        dataKey="p95"
        kind="line"
        color="var(--chart-3)"
        format={formatMs}
        deployments={deployments}
        threshold={{ value: P95_THRESHOLD_MS, label: t("chart.threshold1s") }}
        markers={markers}
        syncId="incident"
      />
      <MetricChart
        title={t("chart.requests")}
        data={points}
        dataKey="requests"
        kind="bar"
        color="var(--chart-1)"
        format={(v) => (v === null ? "—" : formatCount(v))}
        deployments={deployments}
        markers={markers}
        syncId="incident"
      />
    </div>
  );
}

function TimelineList(props: { timeline: Timeline; showAllLogs: boolean; onShowAllLogs: () => void }) {
  const { timeline, showAllLogs } = props;
  const [include, setInclude] = useState<Record<TimelineItemKind, boolean>>({ event: true, deployment: true, log: true });
  const items = buildTimeline(timeline, include);
  const logCount = items.filter((i) => i.kind === "log").length;
  let logsSeen = 0;

  return (
    <div className="card">
      <div className="row" style={{ marginBottom: 12 }}>
        <h2 style={{ margin: 0 }}>{t("incident.timeline")}</h2>
        <span className="spacer" />
        {KINDS.map((kind) => (
          <label key={kind} className="row" style={{ color: "var(--text)" }}>
            <input
              type="checkbox"
              checked={include[kind]}
              onChange={(e) => setInclude({ ...include, [kind]: e.target.checked })}
            />
            {t(`incident.kind.${kind}` as const)}
          </label>
        ))}
      </div>
      <ol className="history timeline">
        {items.map((item) => {
          if (item.kind === "log" && !showAllLogs && ++logsSeen > LOGS_SHOWN) return null;
          return (
            <li key={item.key} id={`ev-${item.evidenceId}`} className={`tl-${item.kind}${item.hint ? " tl-hint" : ""}`}>
              <span className="mono meta">{formatDateTime(item.at)}</span>
              <div className="row" style={{ gap: 6 }}>
                {item.kind === "log" && <span className={`badge ${item.level}`}>{item.level}</span>}
                {item.kind === "deployment" && <span className="badge neutral plain">{t("incident.deploymentBadge")}</span>}
                <span className={item.kind === "log" ? "mono" : ""} style={{ wordBreak: "break-word" }}>
                  {item.title}
                </span>
              </div>
              {item.detail && <div className="tl-detail">{item.detail}</div>}
              {item.author && <div className="meta">{item.author}</div>}
              {item.requestId && (
                <span className="row" style={{ gap: 10 }}>
                  <Link className="meta mono" to={`/logs?requestId=${encodeURIComponent(item.requestId)}&period=24h`}>
                    {t("incident.request", { id: item.requestId })}
                  </Link>
                  <Link className="meta" to={`/traces/${encodeURIComponent(item.requestId)}`}>
                    {t("logs.viewTrace")}
                  </Link>
                </span>
              )}
            </li>
          );
        })}
      </ol>
      {logCount > LOGS_SHOWN && !showAllLogs && (
        <button className="link" onClick={props.onShowAllLogs}>
          {t("incident.showAllLogs", { count: logCount })}
        </button>
      )}
      {timeline.logsTruncated && (
        <p className="meta">{t("incident.logsTruncated")}</p>
      )}
    </div>
  );
}

function useIncidentMutation<T>(incidentId: number, fn: (body: T) => Promise<IncidentDetail>, done: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: fn,
    onSuccess: () => {
      toast.success(done);
      void queryClient.invalidateQueries({ queryKey: ["timeline", incidentId] });
      void queryClient.invalidateQueries({ queryKey: ["incidents"] });
    },
  });
}

function Actions({ detail, myId }: { detail: IncidentDetail; myId: number }) {
  const { incident } = detail;
  const assignees = useQuery({ queryKey: ["assignees"], queryFn: () => api<Assignee[]>("/api/incidents/assignees") });
  const [resolveNote, setResolveNote] = useState("");

  const assign = useIncidentMutation(
    incident.id,
    (assigneeId: number | null) =>
      api<IncidentDetail>(`/api/incidents/${incident.id}/assign`, { method: "POST", body: { assigneeId } }),
    t("incident.assignedToast"),
  );
  const resolve = useIncidentMutation(
    incident.id,
    (comment: string) =>
      api<IncidentDetail>(`/api/incidents/${incident.id}/status`, {
        method: "POST",
        body: { status: "RESOLVED", comment: comment || undefined },
      }),
    t("incident.resolvedToast"),
  );
  const error = assign.error ?? resolve.error;

  function submitResolve(event: FormEvent) {
    event.preventDefault();
    resolve.mutate(resolveNote.trim());
  }

  return (
    <div className="card grid" style={{ gap: 12 }}>
      <h2 style={{ margin: 0 }}>{t("incident.actions")}</h2>
      {incident.assigneeId !== myId && (
        <button className="primary" disabled={assign.isPending} onClick={() => assign.mutate(null)}>
          {t("incident.take")}
        </button>
      )}
      <label>
        {t("incident.assignTo")}
        <select
          value={incident.assigneeId ?? ""}
          onChange={(e) => e.target.value && assign.mutate(Number(e.target.value))}
          disabled={assign.isPending}
        >
          <option value="">{t("incident.nobody")}</option>
          {assignees.data?.map((a) => (
            <option key={a.id} value={a.id}>
              {a.fullName}
            </option>
          ))}
        </select>
      </label>
      <form className="grid" style={{ gap: 8 }} onSubmit={submitResolve}>
        <label>
          {t("incident.resolveNote")}
          <textarea
            rows={2}
            maxLength={2000}
            value={resolveNote}
            onChange={(e) => setResolveNote(e.target.value)}
            placeholder={t("incident.resolveNotePlaceholder")}
          />
        </label>
        <button type="submit" disabled={resolve.isPending}>
          {t("incident.resolve")}
        </button>
      </form>
      <p className="meta" style={{ margin: 0 }}>
        {incident.conditionActive ? t("incident.stillActive") : t("incident.noLongerActive")}
      </p>
      {error && <div className="error-box">{error.message}</div>}
    </div>
  );
}

function CommentForm({ incidentId }: { incidentId: number }) {
  const [text, setText] = useState("");
  const comment = useIncidentMutation(
    incidentId,
    (body: string) =>
      api<IncidentDetail>(`/api/incidents/${incidentId}/comments`, { method: "POST", body: { text: body } }),
    t("incident.commentedToast"),
  );

  function submit(event: FormEvent) {
    event.preventDefault();
    comment.mutate(text.trim(), { onSuccess: () => setText("") });
  }

  return (
    <form className="card grid" style={{ gap: 8 }} onSubmit={submit}>
      <h2 style={{ margin: 0 }}>{t("incident.comment")}</h2>
      <textarea
        rows={4}
        required
        maxLength={2000}
        value={text}
        onChange={(e) => setText(e.target.value)}
        placeholder={t("incident.commentPlaceholder")}
        aria-label={t("incident.commentLabel")}
      />
      <button className="primary" type="submit" disabled={comment.isPending || !text.trim()}>
        {t("incident.addComment")}
      </button>
      {comment.isError && <div className="error-box">{comment.error.message}</div>}
    </form>
  );
}
