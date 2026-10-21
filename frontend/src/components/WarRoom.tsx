import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useEffect, useRef, useState, type FormEvent } from "react";
import { api } from "../api/client";
import type { Assignee, PublicUpdateStatus, WarRoom as Room } from "../api/types";
import { useAuth } from "../auth/AuthContext";
import { t } from "../i18n";
import { formatAgo, formatTime } from "../lib/format";
import { useNow } from "../lib/hooks";
import { pollInterval } from "../lib/live";
import { toast } from "../lib/toast";

const STATUSES: PublicUpdateStatus[] = ["INVESTIGATING", "IDENTIFIED", "MONITORING", "RESOLVED"];

/**
 * The war room of an incident: live chat, the commander and communications roles, and the updates published on the
 * public status page. Messages arrive by the event stream; polling is the safety net.
 */
export default function WarRoom({ incidentId, canAct }: { incidentId: number; canAct: boolean }) {
  const { user } = useAuth();
  const queryClient = useQueryClient();
  const room = useQuery({
    queryKey: ["war-room", incidentId],
    queryFn: () => api<Room>(`/api/incidents/${incidentId}/war-room`),
    refetchInterval: () => Math.min(pollInterval(), 20_000),
  });
  const refresh = () => void queryClient.invalidateQueries({ queryKey: ["war-room", incidentId] });

  if (room.isError) return <div className="error-box">{room.error.message}</div>;
  if (!room.data) return <div className="card" aria-busy="true" style={{ minHeight: 300 }} />;
  const data = room.data;
  return (
    <div className="war-room">
      <Chat incidentId={incidentId} room={data} myId={user?.id ?? 0} canAct={canAct} onSent={refresh} />
      <div className="grid" style={{ alignContent: "start" }}>
        <Roles incidentId={incidentId} room={data} myId={user?.id ?? 0} canAct={canAct} />
        <PublicUpdates incidentId={incidentId} room={data} canAct={canAct} statusPage={user?.organization.statusPageEnabled ? user.organization.statusPageSlug : null} />
      </div>
    </div>
  );
}

function Chat(props: { incidentId: number; room: Room; myId: number; canAct: boolean; onSent: () => void }) {
  const { room } = props;
  const [text, setText] = useState("");
  const list = useRef<HTMLOListElement>(null);
  const now = useNow(30_000);
  const send = useMutation({
    mutationFn: (body: string) =>
      api(`/api/incidents/${props.incidentId}/war-room/messages`, { method: "POST", body: { text: body } }),
    onSuccess: () => {
      setText("");
      props.onSent();
    },
    onError: (e) => toast.error(e.message),
  });
  useEffect(() => {
    list.current?.scrollTo({ top: list.current.scrollHeight });
  }, [room.messages.length]);

  function submit(event: FormEvent) {
    event.preventDefault();
    if (text.trim()) send.mutate(text.trim());
  }

  return (
    <section className="card war-chat" aria-label={t("warroom.chat")}>
      <div className="row" style={{ marginBottom: 8 }}>
        <h2 style={{ margin: 0 }}>{t("warroom.chat")}</h2>
        <span className="spacer" />
        <div className="war-avatars" aria-label={t("warroom.participants", { count: room.participants.length })}>
          {room.participants.slice(0, 6).map((p) => (
            <span key={p.id} className="avatar small" title={p.name}>
              {p.name.slice(0, 1).toUpperCase()}
            </span>
          ))}
        </div>
      </div>
      <ol className="war-messages" ref={list} aria-live="polite">
        {room.messages.length === 0 && <li className="meta war-empty">{t("warroom.noMessage")}</li>}
        {room.messages.map((m, i) => {
          const mine = m.authorId === props.myId;
          const grouped = i > 0 && room.messages[i - 1]!.authorId === m.authorId;
          return (
            <li key={m.id} className={`war-msg${mine ? " mine" : ""}${grouped ? " grouped" : ""}`}>
              {!grouped && (
                <div className="war-msg-head">
                  <strong>{mine ? t("warroom.you") : m.authorName}</strong>
                  <span className="meta" title={m.createdAt}>
                    {formatTime(m.createdAt)} · {formatAgo(m.createdAt, now)}
                  </span>
                </div>
              )}
              <div className="war-msg-text">{m.text}</div>
            </li>
          );
        })}
      </ol>
      {props.canAct ? (
        <form className="war-input" onSubmit={submit}>
          <textarea
            rows={2}
            maxLength={2000}
            value={text}
            onChange={(e) => setText(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === "Enter" && !e.shiftKey) {
                e.preventDefault();
                if (text.trim()) send.mutate(text.trim());
              }
            }}
            placeholder={t("warroom.placeholder")}
            aria-label={t("warroom.placeholder")}
          />
          <button className="primary" type="submit" disabled={send.isPending || !text.trim()}>
            {t("assistant.send")}
          </button>
        </form>
      ) : (
        <p className="meta">{t("incident.readOnly")}</p>
      )}
    </section>
  );
}

function Roles(props: { incidentId: number; room: Room; myId: number; canAct: boolean }) {
  const queryClient = useQueryClient();
  const people = useQuery({
    queryKey: ["assignees"],
    queryFn: () => api<Assignee[]>("/api/incidents/assignees"),
    enabled: props.canAct,
  });
  const save = useMutation({
    mutationFn: (roles: { commanderId: number | null; commsId: number | null }) =>
      api<Room>(`/api/incidents/${props.incidentId}/war-room/roles`, { method: "PUT", body: roles }),
    onSuccess: (room) => {
      queryClient.setQueryData(["war-room", props.incidentId], room);
      void queryClient.invalidateQueries({ queryKey: ["timeline", props.incidentId] });
    },
    onError: (e) => toast.error(e.message),
  });
  const commander = props.room.commander?.id ?? null;
  const comms = props.room.comms?.id ?? null;

  const role = (key: "commander" | "comms", current: number | null) => (
    <div className="war-role">
      <div className="kpi-label">{t(`warroom.role.${key}` as const)}</div>
      <div className="meta">{t(`warroom.roleHelp.${key}` as const)}</div>
      {props.canAct ? (
        <div className="row" style={{ marginTop: 6 }}>
          <select
            value={current ?? ""}
            disabled={save.isPending}
            aria-label={t(`warroom.role.${key}` as const)}
            onChange={(e) => {
              const id = e.target.value ? Number(e.target.value) : null;
              save.mutate(key === "commander" ? { commanderId: id, commsId: comms } : { commanderId: commander, commsId: id });
            }}
          >
            <option value="">{t("incident.nobody")}</option>
            {people.data?.map((p) => (
              <option key={p.id} value={p.id}>
                {p.fullName}
              </option>
            ))}
          </select>
          {current !== props.myId && (
            <button
              disabled={save.isPending}
              onClick={() =>
                save.mutate(
                  key === "commander" ? { commanderId: props.myId, commsId: comms } : { commanderId: commander, commsId: props.myId },
                )
              }
            >
              {t("warroom.takeRole")}
            </button>
          )}
        </div>
      ) : (
        <strong>{(key === "commander" ? props.room.commander : props.room.comms)?.name ?? t("incident.nobody")}</strong>
      )}
    </div>
  );

  return (
    <section className="card grid" style={{ gap: 12 }}>
      <h2 style={{ margin: 0 }}>{t("warroom.roles")}</h2>
      {role("commander", commander)}
      {role("comms", comms)}
    </section>
  );
}

function PublicUpdates(props: { incidentId: number; room: Room; canAct: boolean; statusPage: string | null }) {
  const queryClient = useQueryClient();
  const now = useNow(30_000);
  const latest = props.room.updates[0]?.status;
  const next = latest ? STATUSES[Math.min(STATUSES.indexOf(latest) + 1, STATUSES.length - 1)]! : "INVESTIGATING";
  const [status, setStatus] = useState<PublicUpdateStatus>(next);
  const [message, setMessage] = useState("");
  const publish = useMutation({
    mutationFn: () =>
      api(`/api/incidents/${props.incidentId}/war-room/status-updates`, {
        method: "POST",
        body: { status, message: message.trim() },
      }),
    onSuccess: () => {
      toast.success(t("warroom.published"));
      setMessage("");
      void queryClient.invalidateQueries({ queryKey: ["war-room", props.incidentId] });
      void queryClient.invalidateQueries({ queryKey: ["timeline", props.incidentId] });
    },
    onError: (e) => toast.error(e.message),
  });

  function submit(event: FormEvent) {
    event.preventDefault();
    publish.mutate();
  }

  return (
    <section className="card grid" style={{ gap: 10 }}>
      <div className="row">
        <h2 style={{ margin: 0 }}>{t("warroom.publicUpdates")}</h2>
        <span className="spacer" />
        {props.statusPage && (
          <a className="meta" href={`/status/${props.statusPage}`} target="_blank" rel="noreferrer">
            {t("warroom.openStatusPage")}
          </a>
        )}
      </div>
      {!props.statusPage && <p className="meta" style={{ margin: 0 }}>{t("warroom.noStatusPage")}</p>}
      {props.canAct && (
        <form className="grid" style={{ gap: 8 }} onSubmit={submit}>
          <div className="segmented" role="group" aria-label={t("warroom.publicStatus")}>
            {STATUSES.map((s) => (
              <button key={s} type="button" aria-pressed={status === s} onClick={() => setStatus(s)}>
                {t(`status.update.${s}` as const)}
              </button>
            ))}
          </div>
          <textarea
            rows={3}
            maxLength={1000}
            required
            value={message}
            onChange={(e) => setMessage(e.target.value)}
            placeholder={t(`warroom.updateHint.${status}` as const)}
            aria-label={t("warroom.updateMessage")}
          />
          <button className="primary" type="submit" disabled={publish.isPending || !message.trim()}>
            {t("warroom.publish")}
          </button>
        </form>
      )}
      <ol className="war-updates">
        {props.room.updates.map((u) => (
          <li key={u.id}>
            <div className="row" style={{ gap: 8 }}>
              <span className={`badge update-${u.status}`}>{t(`status.update.${u.status}` as const)}</span>
              <span className="meta">
                {formatAgo(u.createdAt, now)} · {u.authorName}
              </span>
            </div>
            <div className="war-update-text">{u.message}</div>
          </li>
        ))}
      </ol>
    </section>
  );
}
