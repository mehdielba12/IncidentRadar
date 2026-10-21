// Live updates from the API (Server-Sent Events): an incident change refreshes, at once, the queries that show
// it. Polling stays as a slower safety net, faster while the stream is down.
import { useQueryClient } from "@tanstack/react-query";
import { useEffect, useSyncExternalStore } from "react";
import type { LiveIncidentEvent } from "../api/types";

export type LiveStatus = "connecting" | "live" | "offline";

let status: LiveStatus = "connecting";
const listeners = new Set<() => void>();

function setStatus(next: LiveStatus) {
  if (next === status) return;
  status = next;
  listeners.forEach((listener) => listener());
}

export function getLiveStatus(): LiveStatus {
  return status;
}

export function useLiveStatus(): LiveStatus {
  return useSyncExternalStore(
    (listener) => {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    getLiveStatus,
    getLiveStatus,
  );
}

/** Poll interval of incident data: rare while the stream delivers changes, frequent while it is down. */
export function pollInterval(): number {
  return status === "live" ? 60_000 : 15_000;
}

/** Opens the event stream for the signed-in user (once, in the layout). */
export function useLiveEvents() {
  const queryClient = useQueryClient();
  useEffect(() => {
    if (typeof EventSource === "undefined") {
      setStatus("offline");
      return;
    }
    // Several changes in a burst (the worker updates every open incident each 10 s) refresh once.
    let pending: number | null = null;
    const ids = new Set<number>();
    const refresh = () => {
      pending = null;
      void queryClient.invalidateQueries({ queryKey: ["incidents"] });
      void queryClient.invalidateQueries({ queryKey: ["incident-groups"] });
      void queryClient.invalidateQueries({ queryKey: ["overview"] });
      ids.forEach((id) => {
        void queryClient.invalidateQueries({ queryKey: ["timeline", id] });
        void queryClient.invalidateQueries({ queryKey: ["related", id] });
        // Roles and public updates are history entries of the incident: its war room refreshes too.
        void queryClient.invalidateQueries({ queryKey: ["war-room", id] });
      });
      ids.clear();
    };
    const onChange = (raw: Event) => {
      const event = JSON.parse((raw as MessageEvent<string>).data) as LiveIncidentEvent;
      ids.add(event.id);
      if (pending === null) pending = window.setTimeout(refresh, 400);
    };

    const source = new EventSource("/api/events");
    source.addEventListener("ready", () => setStatus("live"));
    // A new incident: the open incidents list refreshes, and the notifier announces it.
    source.addEventListener("incident-changed", onChange);
    source.addEventListener("incident-opened", onChange);
    // A war room message: the people in that war room see it at once.
    source.addEventListener("war-room", (raw) => {
      const event = JSON.parse((raw as MessageEvent<string>).data) as { id: number };
      void queryClient.invalidateQueries({ queryKey: ["war-room", event.id] });
    });
    source.addEventListener("resync", () => void queryClient.invalidateQueries());
    // The browser reconnects by itself; meanwhile polling takes over.
    source.onerror = () => setStatus(source.readyState === EventSource.CLOSED ? "offline" : "connecting");
    return () => {
      source.close();
      if (pending !== null) window.clearTimeout(pending);
      setStatus("connecting");
    };
  }, [queryClient]);
}
