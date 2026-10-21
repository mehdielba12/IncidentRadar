import type { ReactNode } from "react";

export type EmptyKind = "quiet" | "search" | "chart" | "target" | "map" | "team" | "box";

/** Small line illustrations in the theme's colours: an empty page should say what to do, not look broken. */
function Illustration({ kind }: { kind: EmptyKind }) {
  const common = { fill: "none", stroke: "currentColor", strokeWidth: 2, strokeLinecap: "round", strokeLinejoin: "round" } as const;
  return (
    <svg viewBox="0 0 120 96" width="120" height="96" aria-hidden="true" className={`empty-art empty-art-${kind}`}>
      <ellipse cx="60" cy="86" rx="40" ry="5" className="empty-shadow" />
      {kind === "quiet" && (
        <g {...common}>
          <circle cx="60" cy="44" r="30" className="accent-soft" />
          <circle cx="60" cy="44" r="18" />
          <path d="m50 44 7 7 14-15" className="accent-ok" strokeWidth={3} />
        </g>
      )}
      {kind === "search" && (
        <g {...common}>
          <rect x="22" y="16" width="56" height="64" rx="6" />
          <path d="M32 32h36M32 44h28M32 56h20" />
          <circle cx="80" cy="56" r="14" className="accent" />
          <path d="m90 66 10 10" className="accent" strokeWidth={3} />
        </g>
      )}
      {kind === "chart" && (
        <g {...common}>
          <path d="M20 78V16M20 78h82" />
          <path d="M28 64 46 48l14 10 22-26 14 8" className="accent" strokeWidth={3} strokeDasharray="5 5" />
        </g>
      )}
      {kind === "target" && (
        <g {...common}>
          <circle cx="58" cy="46" r="32" />
          <circle cx="58" cy="46" r="20" />
          <circle cx="58" cy="46" r="6" className="accent" />
          <path d="m58 46 34-30M84 10l8 6-6 8" className="accent" />
        </g>
      )}
      {kind === "map" && (
        <g {...common}>
          <circle cx="26" cy="46" r="10" />
          <circle cx="92" cy="22" r="10" />
          <circle cx="92" cy="70" r="10" />
          <path d="m35 41 47-15M35 51l47 15" strokeDasharray="4 4" className="accent" />
        </g>
      )}
      {kind === "team" && (
        <g {...common}>
          <circle cx="46" cy="34" r="12" />
          <path d="M24 76c2-14 11-22 22-22s20 8 22 22" />
          <circle cx="82" cy="40" r="9" className="accent" />
          <path d="M70 76c1-10 6-16 12-16s11 6 12 16" className="accent" />
        </g>
      )}
      {kind === "box" && (
        <g {...common}>
          <path d="M60 14 26 30v34l34 16 34-16V30L60 14Z" />
          <path d="m26 30 34 16 34-16M60 46v34" />
          <path d="M60 4v6M44 8l3 5M76 8l-3 5" className="accent" />
        </g>
      )}
    </svg>
  );
}

/** An empty list or page: an illustration, what it means, and what to do next. */
export function EmptyState({
  kind,
  title,
  text,
  action,
  compact = false,
}: {
  kind: EmptyKind;
  title: string;
  text?: string;
  action?: ReactNode;
  compact?: boolean;
}) {
  return (
    <div className={`empty-state${compact ? " compact" : ""}`}>
      <Illustration kind={kind} />
      <div className="empty-title">{title}</div>
      {text && <div className="empty-text">{text}</div>}
      {action && <div className="empty-action">{action}</div>}
    </div>
  );
}
