import { useIsFetching, useQueryClient } from "@tanstack/react-query";
import { useEffect, useState } from "react";
import { LANGS, setLang, t, useLang, type Lang } from "../i18n";
import { formatAgo } from "../lib/format";
import { useNow } from "../lib/hooks";
import { useLiveStatus } from "../lib/live";
import { effectiveTheme, toggleTheme, useTheme } from "../preferences/theme";
import { openPalette } from "./CommandPalette";
import { NavIcon } from "./Icons";

/** Search (command palette), live status, language and theme: the same on every page. */
export default function Topbar() {
  return (
    <div className="topbar">
      <button className="search-button" onClick={openPalette} aria-label={t("nav.openPalette")}>
        <NavIcon name="search" size={16} />
        <span>{t("nav.search")}</span>
        <kbd>{navigator.platform?.toLowerCase().includes("mac") ? "⌘ K" : t("palette.shortcut")}</kbd>
      </button>
      <span className="spacer" />
      <LiveIndicator />
      <LanguageSwitch />
      <ThemeToggle />
    </div>
  );
}

/**
 * "Live · updated 3 s ago": when data last arrived from the API, pulsing while a refresh runs. Turns red when
 * the last refresh failed (API unreachable), so a frozen screen is never mistaken for a quiet platform.
 */
function LiveIndicator() {
  const client = useQueryClient();
  const stream = useLiveStatus();
  const fetching = useIsFetching() > 0;
  const now = useNow(1000);
  const [lastSuccess, setLastSuccess] = useState<number | null>(null);
  const [failing, setFailing] = useState(false);

  useEffect(
    () =>
      client.getQueryCache().subscribe((event) => {
        if (event.type !== "updated") return;
        if (event.action.type === "success") {
          setLastSuccess(Date.now());
          setFailing(false);
        } else if (event.action.type === "error") {
          setFailing(true);
        }
      }),
    [client],
  );

  const updated = lastSuccess ? t("live.updated", { ago: formatAgo(new Date(lastSuccess).toISOString(), now) }) : "";
  const label = failing ? t("live.paused") : stream === "live" ? t("live.label") : updated || t("live.label");
  const title = stream === "live" ? `${t("live.streaming")} · ${updated}` : t("live.polling");
  return (
    <span
      className={`live ${failing ? "failing" : ""} ${fetching ? "fetching" : ""} ${stream === "live" ? "streaming" : ""}`}
      title={title}
    >
      <span className="live-dot" aria-hidden="true" />
      <span className="live-text">{label}</span>
    </span>
  );
}

function LanguageSwitch() {
  const lang = useLang();
  return (
    <label className="icon-select" title={t("lang.label")}>
      <NavIcon name="globe" size={16} />
      <select aria-label={t("lang.label")} value={lang} onChange={(e) => setLang(e.target.value as Lang)}>
        {LANGS.map((l) => (
          <option key={l.id} value={l.id}>
            {l.label}
          </option>
        ))}
      </select>
    </label>
  );
}

function ThemeToggle() {
  useTheme(); // re-render when it changes
  const dark = effectiveTheme() === "dark";
  const label = t("theme.current", { theme: dark ? t("theme.dark") : t("theme.light") });
  return (
    <button className="icon-button" onClick={toggleTheme} aria-label={label} title={label}>
      <NavIcon name={dark ? "moon" : "sun"} size={17} />
    </button>
  );
}
