import { useQuery } from "@tanstack/react-query";
import { useEffect, useMemo, useRef, useState } from "react";
import { useNavigate } from "react-router";
import { api } from "../api/client";
import type { Service } from "../api/types";
import { useAuth } from "../auth/AuthContext";
import { getLang, setLang, t } from "../i18n";
import { incidentTitle } from "../lib/incident";
import { toggleTheme } from "../preferences/theme";
import { openAssistant } from "./Assistant";
import { NavIcon, type IconName } from "./Icons";
import { useOpenIncidents } from "./IncidentNotifier";
import { NAV_ITEMS, PROFILE_ITEM } from "./navigation";

interface Command {
  id: string;
  group: string;
  label: string;
  hint?: string;
  icon: IconName;
  run: () => void;
}

let openListener: (() => void) | null = null;

/** Opens the palette from anywhere (the top bar's search button). */
export function openPalette() {
  openListener?.();
}

const normalize = (s: string) =>
  s
    .normalize("NFD")
    .replace(/\p{Diacritic}/gu, "")
    .toLowerCase();

/**
 * Ctrl+K (⌘K on a Mac): jump to any page, service or open incident, or switch theme and language, from the
 * keyboard. Lists only what the user's role may open.
 */
export default function CommandPalette() {
  const [open, setOpen] = useState(false);

  useEffect(() => {
    openListener = () => setOpen(true);
    const onKey = (e: KeyboardEvent) => {
      if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === "k") {
        e.preventDefault();
        setOpen((o) => !o);
      }
    };
    window.addEventListener("keydown", onKey);
    return () => {
      openListener = null;
      window.removeEventListener("keydown", onKey);
    };
  }, []);

  if (!open) return null;
  return <Palette onClose={() => setOpen(false)} />;
}

function Palette({ onClose }: { onClose: () => void }) {
  const { user, logout } = useAuth();
  const navigate = useNavigate();
  const services = useQuery({ queryKey: ["services"], queryFn: () => api<Service[]>("/api/services") });
  const incidents = useOpenIncidents();
  const [query, setQuery] = useState("");
  const [active, setActive] = useState(0);
  const input = useRef<HTMLInputElement>(null);
  const list = useRef<HTMLUListElement>(null);

  useEffect(() => input.current?.focus(), []);

  const commands = useMemo<Command[]>(() => {
    const go = (to: string) => () => navigate(to);
    return [
      ...[...NAV_ITEMS, PROFILE_ITEM].filter((item) => !item.role || item.role === user?.role).map((item) => ({
        id: `page:${item.to}`,
        group: t("palette.pages"),
        label: t(item.label),
        icon: item.icon,
        run: go(item.to),
      })),
      ...(incidents.data ?? []).map((i) => ({
        id: `incident:${i.id}`,
        group: t("palette.incidents"),
        label: incidentTitle(i),
        hint: `#${i.id}`,
        icon: "incidents" as const,
        run: go(`/incidents/${i.id}`),
      })),
      ...(services.data ?? []).map((s) => ({
        id: `service:${s.id}`,
        group: t("palette.services"),
        label: s.name,
        hint: t("nav.logs"),
        icon: "services" as const,
        run: go(`/logs?serviceId=${s.id}`),
      })),
      { id: "assistant", group: t("palette.actions"), label: t("assistant.open"), icon: "assistant", run: openAssistant },
      { id: "theme", group: t("palette.actions"), label: t("palette.toggleTheme"), icon: "moon", run: toggleTheme },
      {
        id: "lang",
        group: t("palette.actions"),
        label: t("palette.switchLang"),
        icon: "globe",
        run: () => setLang(getLang() === "fr" ? "en" : "fr"),
      },
      { id: "logout", group: t("palette.actions"), label: t("nav.logout"), icon: "logout", run: () => void logout() },
    ];
  }, [incidents.data, services.data, user?.role, navigate, logout]);

  const results = useMemo(() => {
    const q = normalize(query.trim());
    if (!q) return commands;
    return commands.filter((c) => normalize(`${c.label} ${c.hint ?? ""} ${c.group}`).includes(q));
  }, [commands, query]);
  const selected = Math.min(active, Math.max(0, results.length - 1));

  useEffect(() => {
    list.current?.querySelector<HTMLElement>(`[data-index="${selected}"]`)?.scrollIntoView({ block: "nearest" });
  }, [selected]);

  function run(command: Command | undefined) {
    if (!command) return;
    onClose();
    command.run();
  }

  function onKeyDown(e: React.KeyboardEvent) {
    if (e.key === "ArrowDown") {
      e.preventDefault();
      setActive((selected + 1) % Math.max(1, results.length));
    } else if (e.key === "ArrowUp") {
      e.preventDefault();
      setActive((selected - 1 + results.length) % Math.max(1, results.length));
    } else if (e.key === "Enter") {
      e.preventDefault();
      run(results[selected]);
    } else if (e.key === "Escape") {
      onClose();
    }
  }

  let lastGroup = "";
  return (
    <div className="palette-backdrop" onMouseDown={onClose}>
      <div
        className="palette"
        role="dialog"
        aria-modal="true"
        aria-label={t("palette.title")}
        onMouseDown={(e) => e.stopPropagation()}
        onKeyDown={onKeyDown}
      >
        <div className="palette-input">
          <NavIcon name="search" />
          <input
            ref={input}
            value={query}
            onChange={(e) => {
              setQuery(e.target.value);
              setActive(0);
            }}
            placeholder={t("palette.placeholder")}
            aria-label={t("palette.placeholder")}
            role="combobox"
            aria-expanded="true"
            aria-controls="palette-results"
            aria-activedescendant={results[selected] ? `cmd-${selected}` : undefined}
          />
          <kbd>Esc</kbd>
        </div>
        <ul className="palette-results" id="palette-results" role="listbox" ref={list}>
          {results.length === 0 && <li className="palette-empty">{t("palette.empty")}</li>}
          {results.map((command, index) => {
            const header = command.group !== lastGroup ? command.group : null;
            lastGroup = command.group;
            return (
              <li key={command.id} role="presentation">
                {header && <div className="palette-group">{header}</div>}
                <div
                  id={`cmd-${index}`}
                  role="option"
                  aria-selected={index === selected}
                  data-index={index}
                  className={`palette-item${index === selected ? " active" : ""}`}
                  onMouseMove={() => setActive(index)}
                  onClick={() => run(command)}
                >
                  <NavIcon name={command.icon} size={16} />
                  <span className="palette-label">{command.label}</span>
                  {command.hint && <span className="palette-hint">{command.hint}</span>}
                </div>
              </li>
            );
          })}
        </ul>
        <div className="palette-footer">{t("palette.hint")}</div>
      </div>
    </div>
  );
}
