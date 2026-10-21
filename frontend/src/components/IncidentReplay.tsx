import { useQuery } from "@tanstack/react-query";
import { useEffect, useMemo, useState } from "react";
import { api } from "../api/client";
import type { Replay } from "../api/types";
import { t } from "../i18n";
import { formatCount, formatMs, formatPercent, formatTime } from "../lib/format";
import { edgeFailing, frameState, propagation } from "../lib/topology";
import ServiceMap, { type MapService } from "./ServiceMap";

const SPEEDS = [1, 4, 10] as const;

/**
 * Replays the incident minute by minute on the service map: one second per minute at normal speed.
 * Starts on the minute of the first detection, so the page opens on the moment that matters.
 */
export default function IncidentReplay({ incidentId }: { incidentId: number }) {
  const replay = useQuery({
    queryKey: ["replay", incidentId],
    queryFn: () => api<Replay>(`/api/incidents/${incidentId}/replay`),
  });
  if (replay.isError) return <div className="card error-box">{t("replay.unavailable", { error: replay.error.message })}</div>;
  if (!replay.data) return <div className="card empty">{t("replay.loading")}</div>;
  if (replay.data.frames.length === 0) return null;
  return <Player replay={replay.data} />;
}

function Player({ replay }: { replay: Replay }) {
  const last = replay.frames.length - 1;
  const detection = useMemo(() => {
    const opened = replay.incidents.find((i) => i.id === replay.incidentId);
    const at = opened ? Date.parse(opened.firstDetectedAt) : 0;
    const index = replay.frames.findIndex((f) => Date.parse(f.time) + 60_000 > at);
    return index < 0 ? 0 : index;
  }, [replay]);
  // Opens one minute before the first service got into trouble, so pressing play shows the failure start.
  const start = useMemo(() => {
    const first = propagation(replay)[0];
    if (!first) return detection;
    const index = replay.frames.findIndex((f) => Date.parse(f.time) === first.time);
    return Math.max(0, index - 1);
  }, [replay, detection]);
  const [index, setIndex] = useState(start);
  const [playing, setPlaying] = useState(false);
  const [speed, setSpeed] = useState<(typeof SPEEDS)[number]>(4);

  // Playback stops by itself on the last minute.
  const running = playing && index < last;
  useEffect(() => {
    if (!running) return;
    const timer = setTimeout(() => setIndex(index + 1), 1000 / speed);
    return () => clearTimeout(timer);
  }, [running, speed, index]);

  const state = frameState(replay, index);
  const spread = useMemo(() => propagation(replay), [replay]);

  const services: MapService[] = replay.services.map((s) => {
    const m = state.metrics.get(s.id);
    const open = state.openIncidents.get(s.id) ?? [];
    return {
      id: s.id,
      name: s.name,
      health: state.health.get(s.id) ?? "nodata",
      detail:
        m && m.requests > 0
          ? t("replay.perMinute", {
              requests: formatCount(m.requests),
              rate: formatPercent(m.errorRate),
              p95: formatMs(m.p95Ms),
            })
          : t("replay.noRequests"),
      incident: open.length > 0 ? open.map((i) => t("replay.open", { id: i.id })).join(" · ") : undefined,
    };
  });

  const play = () => {
    if (index >= last) {
      setIndex(start);
      setPlaying(true);
    } else {
      setPlaying(!running);
    }
  };

  return (
    <div className="card grid replay" style={{ gap: 12 }}>
      <div className="row" style={{ justifyContent: "space-between" }}>
        <h2 style={{ margin: 0 }}>{t("replay.title")}</h2>
        <span className="meta">
          {formatTime(replay.from)} → {formatTime(replay.to)}
        </span>
      </div>
      {spread.length > 0 && (
        <div className="meta" data-testid="propagation">
          {t("replay.propagation")}{" "}
          {spread.map((s, i) => (
            <span key={s.serviceId}>
              {i > 0 && " → "}
              <strong>{s.name}</strong> ({formatTime(new Date(s.time).toISOString())})
            </span>
          ))}
        </div>
      )}

      <ServiceMap services={services} edges={replay.edges} failing={(e) => edgeFailing(e, state.health)} height={300} />

      <div className="replay-controls">
        <button className="primary" onClick={play} aria-label={running ? t("replay.pause") : t("replay.play")}>
          {running ? "⏸" : "▶"}
        </button>
        <input
          type="range"
          min={0}
          max={last}
          value={index}
          onChange={(e) => {
            setPlaying(false);
            setIndex(Number(e.target.value));
          }}
          aria-label={t("replay.minute")}
        />
        <span className="replay-time" data-testid="replay-time">
          {formatTime(new Date(state.time).toISOString())}
        </span>
        <div className="segmented" role="group" aria-label={t("replay.speed")}>
          {SPEEDS.map((s) => (
            <button key={s} aria-pressed={s === speed} onClick={() => setSpeed(s)}>
              ×{s}
            </button>
          ))}
        </div>
      </div>
      <div className="replay-caption" aria-live="polite">
        {state.events.length > 0 ? state.events.join(" · ") : index === detection ? t("replay.firstDetection") : " "}
      </div>
    </div>
  );
}
