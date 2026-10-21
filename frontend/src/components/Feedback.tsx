// Loading placeholders and the corner confirmations.
import type { CSSProperties } from "react";
import { t } from "../i18n";
import { dismissToast, useToasts } from "../lib/toast";

/** A grey block shimmering while data loads, the size of what will replace it. */
export function Skeleton({ height = 16, width = "100%", style }: { height?: number; width?: number | string; style?: CSSProperties }) {
  return <span className="skeleton" style={{ height, width, ...style }} aria-hidden="true" />;
}

/** Cards in a grid, for pages loading a list. */
export function SkeletonCards({ count = 3, height = 150 }: { count?: number; height?: number }) {
  return (
    <div className="grid services-grid" role="status" aria-label={t("common.loading")}>
      {Array.from({ length: count }, (_, i) => (
        <div key={i} className="card">
          <Skeleton height={14} width="40%" />
          <Skeleton height={height - 60} style={{ marginTop: 14 }} />
          <Skeleton height={12} width="70%" style={{ marginTop: 12 }} />
        </div>
      ))}
    </div>
  );
}

/** A page-sized placeholder for routes that load before anything can be shown. */
export function PageSkeleton() {
  return (
    <div role="status" aria-label={t("common.loading")} className="grid" style={{ gap: 18 }}>
      <Skeleton height={26} width={260} />
      <SkeletonCards />
      <div className="card">
        <Skeleton height={220} />
      </div>
    </div>
  );
}

export function Toaster() {
  const toasts = useToasts();
  if (toasts.length === 0) return null;
  return (
    <div className="toasts toasts-top" role="status" aria-live="polite">
      {toasts.map((toast) => (
        <div key={toast.id} className={`toast toast-${toast.kind}`}>
          <span className="toast-icon" aria-hidden="true">
            {toast.kind === "success" ? "✓" : toast.kind === "error" ? "!" : "i"}
          </span>
          <span>{toast.text}</span>
          <button className="link" aria-label={t("common.close")} onClick={() => dismissToast(toast.id)}>
            ✕
          </button>
        </div>
      ))}
    </div>
  );
}
