import type { DashboardWidget, ServiceMetric, WidgetType } from "../api/types";
import { t, type MessageKey } from "../i18n";

/** The widget kinds, in the order the "add a widget" form offers them. */
export const WIDGET_TYPES: WidgetType[] = ["SERVICE_CHART", "BUSINESS_METRIC", "INCIDENTS", "UPTIME", "SLO", "NOTE"];
export const SERVICE_METRICS: ServiceMetric[] = ["requests", "errorRate", "p95"];

const METRIC_TITLES: Record<ServiceMetric, MessageKey> = {
  requests: "chart.requests",
  errorRate: "chart.errorRate",
  p95: "chart.p95",
};

/** Whether the widget cannot be shown without a service (the others take one as an optional filter). */
export function needsService(type: WidgetType): boolean {
  return type === "SERVICE_CHART" || type === "BUSINESS_METRIC" || type === "SLO";
}

/** A new id, unique within a dashboard (the API only accepts letters, digits, "-" and "_"). */
export function newWidgetId(): string {
  return Math.random().toString(36).slice(2, 10);
}

/** The list with the widget at `from` moved to `to` (both clamped to the list). */
export function moveWidget<T>(widgets: T[], from: number, to: number): T[] {
  const target = Math.max(0, Math.min(widgets.length - 1, to));
  if (from === target || from < 0 || from >= widgets.length) return widgets;
  const next = [...widgets];
  const [moved] = next.splice(from, 1);
  next.splice(target, 0, moved!);
  return next;
}

/** The title the team set, else one made from what the widget shows: "Taux d'erreurs 5xx · paiements". */
export function widgetTitle(
  widget: DashboardWidget,
  serviceName: (id: number) => string | undefined,
  metricLabel: (serviceId: number, name: string) => string | undefined = () => undefined,
): string {
  if (widget.title?.trim()) return widget.title.trim();
  const service = widget.serviceId === null ? undefined : serviceName(widget.serviceId);
  const withService = (label: string) => (service ? `${label} · ${service}` : label);
  switch (widget.type) {
    case "SERVICE_CHART":
      return withService(t(METRIC_TITLES[(widget.metric ?? "requests") as ServiceMetric] ?? "chart.requests"));
    case "BUSINESS_METRIC":
      return withService((widget.serviceId !== null && metricLabel(widget.serviceId, widget.metric ?? "")) || (widget.metric ?? ""));
    case "INCIDENTS":
      return withService(t("boards.type.INCIDENTS"));
    case "UPTIME":
      return withService(t("boards.type.UPTIME"));
    case "SLO":
      return withService(t("boards.type.SLO"));
    case "NOTE":
      return "";
  }
}
