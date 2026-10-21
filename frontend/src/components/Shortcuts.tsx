import { useEffect, useRef, useState } from "react";
import { useNavigate } from "react-router";
import { t, type MessageKey } from "../i18n";
import { openPalette } from "./CommandPalette";

/** "g" then a letter: go to a page, as in GitHub or Gmail. */
const GO: Record<string, { to: string; label: MessageKey }> = {
  d: { to: "/", label: "nav.dashboard" },
  i: { to: "/incidents", label: "nav.incidents" },
  m: { to: "/map", label: "nav.map" },
  s: { to: "/slo", label: "nav.slo" },
  l: { to: "/logs", label: "nav.logs" },
  e: { to: "/errors", label: "nav.errors" },
  r: { to: "/rules", label: "nav.rules" },
  t: { to: "/traces", label: "nav.traces" },
  u: { to: "/uptime", label: "nav.uptime" },
  b: { to: "/business", label: "nav.business" },
  v: { to: "/dashboards", label: "nav.boards" },
  a: { to: "/silences", label: "nav.silences" },
  o: { to: "/oncall", label: "nav.oncall" },
  p: { to: "/profile", label: "nav.profile" },
};

const typing = (target: EventTarget | null) =>
  target instanceof HTMLElement &&
  (target.isContentEditable || ["INPUT", "TEXTAREA", "SELECT"].includes(target.tagName));

/**
 * Keyboard shortcuts of the whole application: `g` + letter to navigate, `/` to search, `?` for this list.
 * Ignored while typing in a field, and with Ctrl/Alt/⌘ held (browser shortcuts stay untouched).
 */
export default function Shortcuts() {
  const navigate = useNavigate();
  const [help, setHelp] = useState(false);
  const pendingG = useRef<number | null>(null);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.ctrlKey || e.metaKey || e.altKey || typing(e.target)) return;
      if (e.key === "Escape") {
        setHelp(false);
        return;
      }
      if (pendingG.current !== null) {
        window.clearTimeout(pendingG.current);
        pendingG.current = null;
        const target = GO[e.key.toLowerCase()];
        if (target) {
          e.preventDefault();
          navigate(target.to);
        }
        return;
      }
      if (e.key === "g") {
        pendingG.current = window.setTimeout(() => (pendingG.current = null), 1200);
      } else if (e.key === "/") {
        e.preventDefault();
        openPalette();
      } else if (e.key === "?") {
        e.preventDefault();
        setHelp((h) => !h);
      }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [navigate]);

  if (!help) return null;
  return (
    <div className="palette-backdrop" onMouseDown={() => setHelp(false)}>
      <div
        className="palette shortcuts-help"
        role="dialog"
        aria-modal="true"
        aria-label={t("shortcuts.title")}
        onMouseDown={(e) => e.stopPropagation()}
      >
        <div className="row" style={{ padding: "14px 16px", borderBottom: "1px solid var(--border)" }}>
          <h2 style={{ margin: 0 }}>{t("shortcuts.title")}</h2>
          <span className="spacer" />
          <button className="link" onClick={() => setHelp(false)} autoFocus>
            {t("common.close")}
          </button>
        </div>
        <dl className="shortcut-list">
          <dt>
            <kbd>Ctrl</kbd> <kbd>K</kbd> · <kbd>/</kbd>
          </dt>
          <dd>{t("shortcuts.search")}</dd>
          {Object.entries(GO).map(([key, target]) => (
            <div key={key} style={{ display: "contents" }}>
              <dt>
                <kbd>g</kbd> <kbd>{key}</kbd>
              </dt>
              <dd>{t(target.label)}</dd>
            </div>
          ))}
          <dt>
            <kbd>?</kbd>
          </dt>
          <dd>{t("shortcuts.help")}</dd>
          <dt>
            <kbd>Esc</kbd>
          </dt>
          <dd>{t("shortcuts.close")}</dd>
        </dl>
      </div>
    </div>
  );
}
