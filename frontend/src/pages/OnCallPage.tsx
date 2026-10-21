import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useState, type FormEvent } from "react";
import { api } from "../api/client";
import type { Assignee, OnCall } from "../api/types";
import { useAuth } from "../auth/AuthContext";
import { EmptyState } from "../components/EmptyState";
import { SkeletonCards } from "../components/Feedback";
import { t } from "../i18n";
import { formatDateMinute, formatDuration } from "../lib/format";
import { useNow } from "../lib/hooks";
import { toast } from "../lib/toast";

/** Who is called first when an incident opens, the rotation ahead, and the escalation policy. */
export default function OnCallPage() {
  const { user } = useAuth();
  const oncall = useQuery({ queryKey: ["oncall"], queryFn: () => api<OnCall>("/api/oncall") });

  return (
    <>
      <div className="page-header">
        <div>
          <h1>{t("nav.oncall")}</h1>
          <div className="meta">{t("oncall.subtitle")}</div>
        </div>
      </div>
      {oncall.isError && <div className="error-box">{oncall.error.message}</div>}
      {oncall.isPending && <SkeletonCards count={2} height={160} />}
      {oncall.data && (
        <div className="grid oncall-layout">
          <div className="grid" style={{ alignContent: "start" }}>
            <Current oncall={oncall.data} />
            <Schedule oncall={oncall.data} />
            <Policy oncall={oncall.data} />
          </div>
          {user?.role === "ADMIN" && <RotationEditor initial={oncall.data} />}
        </div>
      )}
    </>
  );
}

function Current({ oncall }: { oncall: OnCall }) {
  const now = useNow(30_000);
  if (!oncall.current) {
    return (
      <div className="card">
        <EmptyState compact kind="team" title={t("oncall.none")} text={t("oncall.noneText")} />
      </div>
    );
  }
  const from = Date.parse(oncall.current.from);
  const to = Date.parse(oncall.current.to);
  const progress = Math.min(1, Math.max(0, (now - from) / (to - from)));
  return (
    <div className="card oncall-current">
      <div className="kpi-label">{t("oncall.now")}</div>
      <div className="row" style={{ gap: 12 }}>
        <span className="avatar large" aria-hidden="true">
          {oncall.current.fullName.slice(0, 1).toUpperCase()}
        </span>
        <div>
          <div className="oncall-name">{oncall.current.fullName}</div>
          <div className="meta">
            {t("oncall.until", { date: formatDateMinute(oncall.current.to), d: formatDuration((to - now) / 1000) })}
          </div>
        </div>
      </div>
      <span className="hbar-track" style={{ marginTop: 12 }}>
        <span className="hbar-fill" style={{ width: `${progress * 100}%` }} />
      </span>
    </div>
  );
}

/** The next shifts, as a strip: one block per shift, the current one highlighted. */
function Schedule({ oncall }: { oncall: OnCall }) {
  if (oncall.upcoming.length === 0) return null;
  const colors = new Map(oncall.members.map((m, i) => [m.userId, i % 6]));
  return (
    <div className="card">
      <h2 style={{ marginTop: 0 }}>{t("oncall.schedule")}</h2>
      <ol className="shift-list">
        {oncall.upcoming.map((s, i) => (
          <li key={s.from} className={i === 0 ? "current" : ""}>
            <span className={`shift-dot c${colors.get(s.userId) ?? 0}`} aria-hidden="true" />
            <strong>{s.fullName}</strong>
            <span className="meta mono">
              {formatDateMinute(s.from)} → {formatDateMinute(s.to)}
            </span>
            {i === 0 && <span className="badge ok">{t("oncall.nowBadge")}</span>}
          </li>
        ))}
      </ol>
    </div>
  );
}

function Policy({ oncall }: { oncall: OnCall }) {
  const steps = [
    t("oncall.step1"),
    ...(oncall.escalationEnabled
      ? [t("oncall.step2", { n: oncall.escalationMinutes }), t("oncall.step3", { n: oncall.escalationMinutes * 2 })]
      : []),
  ];
  return (
    <div className="card">
      <h2 style={{ marginTop: 0 }}>{t("oncall.policy")}</h2>
      <ol className="escalation-steps">
        {steps.map((s, i) => (
          <li key={i}>
            <span className="step-number">{i + 1}</span>
            {s}
          </li>
        ))}
      </ol>
      <p className="meta" style={{ marginBottom: 0 }}>
        {oncall.escalationEnabled ? t("oncall.stopHint") : t("oncall.noEscalation")}
      </p>
    </div>
  );
}

/** A datetime-local value (local time, no seconds) for an ISO instant. */
function localInput(iso: string): string {
  const ms = Date.parse(iso);
  return new Date(ms - new Date(ms).getTimezoneOffset() * 60_000).toISOString().slice(0, 16);
}

function RotationEditor({ initial }: { initial: OnCall }) {
  const queryClient = useQueryClient();
  const people = useQuery({ queryKey: ["assignees"], queryFn: () => api<Assignee[]>("/api/incidents/assignees") });
  const [members, setMembers] = useState(initial.members.map((m) => ({ id: m.userId, name: m.fullName })));
  const [rotationDays, setRotationDays] = useState(initial.rotationDays);
  const [anchor, setAnchor] = useState(localInput(initial.anchor));
  const [escalationEnabled, setEscalationEnabled] = useState(initial.escalationEnabled);
  const [escalationMinutes, setEscalationMinutes] = useState(initial.escalationMinutes);
  const [adding, setAdding] = useState("");

  const save = useMutation({
    mutationFn: () =>
      api<OnCall>("/api/oncall", {
        method: "PUT",
        body: {
          rotationDays,
          anchor: new Date(anchor).toISOString(),
          escalationEnabled,
          escalationMinutes,
          memberIds: members.map((m) => m.id),
        },
      }),
    onSuccess: (data) => {
      toast.success(t("common.saved"));
      queryClient.setQueryData(["oncall"], data);
    },
  });

  function move(index: number, delta: number) {
    const next = [...members];
    const [item] = next.splice(index, 1);
    next.splice(index + delta, 0, item!);
    setMembers(next);
  }

  function submit(event: FormEvent) {
    event.preventDefault();
    save.mutate();
  }

  const candidates = people.data?.filter((p) => !members.some((m) => m.id === p.id)) ?? [];
  return (
    <form className="card grid" style={{ gap: 14, alignContent: "start" }} onSubmit={submit}>
      <h2 style={{ margin: 0 }}>{t("oncall.edit")}</h2>
      <div>
        <div className="field-label">{t("oncall.members")}</div>
        {members.length === 0 && <p className="meta">{t("oncall.noMembers")}</p>}
        <ol className="member-order">
          {members.map((m, i) => (
            <li key={m.id}>
              <span className="step-number">{i + 1}</span>
              <span style={{ flex: 1 }}>{m.name}</span>
              <button type="button" className="icon-button" disabled={i === 0} onClick={() => move(i, -1)} aria-label={t("oncall.up", { name: m.name })}>
                ↑
              </button>
              <button
                type="button"
                className="icon-button"
                disabled={i === members.length - 1}
                onClick={() => move(i, 1)}
                aria-label={t("oncall.down", { name: m.name })}
              >
                ↓
              </button>
              <button
                type="button"
                className="icon-button"
                onClick={() => setMembers(members.filter((x) => x.id !== m.id))}
                aria-label={t("oncall.remove", { name: m.name })}
              >
                ✕
              </button>
            </li>
          ))}
        </ol>
        {candidates.length > 0 && (
          <div className="row" style={{ marginTop: 8 }}>
            <select value={adding} onChange={(e) => setAdding(e.target.value)} aria-label={t("oncall.add")}>
              <option value="">{t("oncall.choose")}</option>
              {candidates.map((p) => (
                <option key={p.id} value={p.id}>
                  {p.fullName}
                </option>
              ))}
            </select>
            <button
              type="button"
              disabled={!adding}
              onClick={() => {
                const person = candidates.find((p) => p.id === Number(adding));
                if (person) setMembers([...members, { id: person.id, name: person.fullName }]);
                setAdding("");
              }}
            >
              {t("oncall.add")}
            </button>
          </div>
        )}
      </div>
      <div className="toolbar">
        <label>
          {t("oncall.rotationDays")}
          <input
            type="number"
            min={1}
            max={28}
            required
            value={rotationDays}
            onChange={(e) => setRotationDays(Number(e.target.value))}
            style={{ width: 90 }}
          />
        </label>
        <label>
          {t("oncall.anchor")}
          <input type="datetime-local" required value={anchor} onChange={(e) => setAnchor(e.target.value)} />
        </label>
      </div>
      <label className="row" style={{ color: "var(--text)" }}>
        <input type="checkbox" checked={escalationEnabled} onChange={(e) => setEscalationEnabled(e.target.checked)} />
        {t("oncall.escalate")}
      </label>
      {escalationEnabled && (
        <label>
          {t("oncall.escalationMinutes")}
          <input
            type="number"
            min={1}
            max={240}
            required
            value={escalationMinutes}
            onChange={(e) => setEscalationMinutes(Number(e.target.value))}
            style={{ width: 90 }}
          />
        </label>
      )}
      <button className="primary" type="submit" disabled={save.isPending}>
        {t("common.save")}
      </button>
      {save.isError && <div className="error-box">{save.error.message}</div>}
    </form>
  );
}
