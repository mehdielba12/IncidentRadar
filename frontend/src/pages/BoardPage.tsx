import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useState, type FormEvent } from "react";
import { Link, useNavigate, useParams, useSearchParams } from "react-router";
import { ApiError, api } from "../api/client";
import type { BusinessMetric, CustomDashboard, DashboardWidget as Widget, Service, WidgetType } from "../api/types";
import { useAuth } from "../auth/AuthContext";
import DashboardWidget from "../components/DashboardWidget";
import { EmptyState } from "../components/EmptyState";
import { PageSkeleton } from "../components/Feedback";
import { t } from "../i18n";
import { SERVICE_METRICS, WIDGET_TYPES, moveWidget, needsService, newWidgetId, widgetTitle } from "../lib/dashboards";
import { metricLabel } from "../lib/business";
import { formatAgo } from "../lib/format";
import { PERIODS, periodLabel, type PeriodId } from "../lib/period";
import { toast } from "../lib/toast";

/** A custom dashboard: its widgets, and for developers and administrators, an edit mode to compose it. */
export default function BoardPage() {
  const id = Number(useParams().id);
  const board = useQuery({ queryKey: ["dashboard", id], queryFn: () => api<CustomDashboard>(`/api/dashboards/${id}`) });
  if (board.isError) {
    const notFound = board.error instanceof ApiError && board.error.status === 404;
    return <div className="error-box">{notFound ? t("boards.notFound") : board.error.message}</div>;
  }
  if (!board.data) return <PageSkeleton />;
  // Keyed by the saved version: a save starts the next edit from what the server kept.
  return <Board key={board.data.updatedAt} board={board.data} />;
}

function Board({ board }: { board: CustomDashboard }) {
  const { user } = useAuth();
  const canEdit = user?.role === "DEVELOPER" || user?.role === "ADMIN";
  const queryClient = useQueryClient();
  const navigate = useNavigate();
  const [params, setParams] = useSearchParams();
  const editing = canEdit && params.get("edit") === "1";
  const [period, setPeriod] = useState<PeriodId>("1h");
  const [name, setName] = useState(board.name);
  const [widgets, setWidgets] = useState<Widget[]>(board.widgets);
  const [dragged, setDragged] = useState<number | null>(null);
  const [form, setForm] = useState<Widget | null>(null);
  const services = useQuery({ queryKey: ["services"], queryFn: () => api<Service[]>("/api/services") });
  const serviceName = (sid: number) => services.data?.find((s) => s.id === sid)?.name;
  const businessMetrics = useQuery({
    queryKey: ["business-metrics"],
    queryFn: () => api<BusinessMetric[]>("/api/business-metrics"),
    enabled: widgets.some((w) => w.type === "BUSINESS_METRIC"),
  });
  const metricName = (sid: number, name: string) => {
    const m = businessMetrics.data?.find((x) => x.serviceId === sid && x.name === name);
    return m && metricLabel(m);
  };
  const changed = name !== board.name || JSON.stringify(widgets) !== JSON.stringify(board.widgets);

  const setEditing = (on: boolean) => setParams(on ? { edit: "1" } : {}, { replace: true });
  const save = useMutation({
    mutationFn: () =>
      api<CustomDashboard>(`/api/dashboards/${board.id}`, { method: "PUT", body: { name: name.trim(), widgets } }),
    onSuccess: (saved) => {
      toast.success(t("common.saved"));
      queryClient.setQueryData(["dashboard", board.id], saved);
      void queryClient.invalidateQueries({ queryKey: ["dashboards"] });
      setEditing(false);
    },
    onError: (e) => toast.error(e.message),
  });
  const remove = useMutation({
    mutationFn: () => api(`/api/dashboards/${board.id}`, { method: "DELETE" }),
    onSuccess: () => {
      toast.success(t("boards.deleted"));
      void queryClient.invalidateQueries({ queryKey: ["dashboards"] });
      navigate("/dashboards");
    },
    onError: (e) => toast.error(e.message),
  });

  function cancel() {
    setName(board.name);
    setWidgets(board.widgets);
    setForm(null);
    setEditing(false);
  }
  function put(widget: Widget) {
    setWidgets((list) =>
      list.some((w) => w.id === widget.id) ? list.map((w) => (w.id === widget.id ? widget : w)) : [...list, widget],
    );
    setForm(null);
  }
  const move = (from: number, to: number) => setWidgets((list) => moveWidget(list, from, to));

  return (
    <>
      <div className="meta" style={{ marginBottom: 8 }}>
        <Link to="/dashboards">{t("boards.back")}</Link>
      </div>
      <div className="page-header">
        <div>
          {editing ? (
            <input
              className="board-name"
              required
              maxLength={100}
              value={name}
              onChange={(e) => setName(e.target.value)}
              aria-label={t("boards.name")}
            />
          ) : (
            <h1>{board.name}</h1>
          )}
          <div className="meta">
            {t("boards.updated", { ago: formatAgo(board.updatedAt) })}
            {board.createdBy && ` · ${t("boards.by", { name: board.createdBy })}`}
          </div>
        </div>
        <div className="row" style={{ flexWrap: "wrap" }}>
          <div className="segmented" role="group" aria-label={t("common.period")}>
            {PERIODS.map((p) => (
              <button key={p.id} aria-pressed={p.id === period} onClick={() => setPeriod(p.id)}>
                {periodLabel(p.id)}
              </button>
            ))}
          </div>
          {canEdit && !editing && <button onClick={() => setEditing(true)}>{t("boards.edit")}</button>}
          {editing && (
            <>
              <button onClick={cancel}>{t("common.cancel")}</button>
              <button className="primary" disabled={save.isPending || !name.trim() || !changed} onClick={() => save.mutate()}>
                {t("common.save")}
              </button>
            </>
          )}
        </div>
      </div>

      {editing && (
        <div className="notice row" style={{ marginBottom: 14, flexWrap: "wrap" }}>
          <span style={{ flex: 1 }}>{t("boards.editHint")}</span>
          <button className="primary" onClick={() => setForm(blankWidget())}>
            {t("boards.add")}
          </button>
          <button
            className="danger"
            disabled={remove.isPending}
            onClick={() => window.confirm(t("boards.deleteConfirm", { name: board.name })) && remove.mutate()}
          >
            {t("boards.delete")}
          </button>
        </div>
      )}

      {form && (
        <WidgetForm
          key={form.id}
          initial={form}
          isNew={!widgets.some((w) => w.id === form.id)}
          services={services.data ?? []}
          onSubmit={put}
          onCancel={() => setForm(null)}
        />
      )}

      {widgets.length === 0 ? (
        <div className="card">
          <EmptyState
            kind="chart"
            title={t("boards.empty")}
            text={canEdit ? t("boards.emptyText") : undefined}
            action={
              canEdit &&
              !editing && (
                <button
                  className="primary"
                  onClick={() => {
                    setEditing(true);
                    setForm(blankWidget());
                  }}
                >
                  {t("boards.add")}
                </button>
              )
            }
          />
        </div>
      ) : (
        <div className={`board${editing ? " editing" : ""}`}>
          {widgets.map((w, index) => {
            const title = widgetTitle(w, serviceName, metricName);
            return (
              <div
                key={w.id}
                className={`board-item w-${w.width}${dragged === index ? " dragging" : ""}`}
                draggable={editing}
                onDragStart={(e) => {
                  e.dataTransfer.effectAllowed = "move";
                  setDragged(index);
                }}
                onDragOver={(e) => editing && dragged !== null && e.preventDefault()}
                onDrop={(e) => {
                  e.preventDefault();
                  if (dragged !== null) move(dragged, index);
                  setDragged(null);
                }}
                onDragEnd={() => setDragged(null)}
              >
                {editing && (
                  <div className="widget-tools">
                    <div className="widget-tools-head">
                      <span className="drag-handle" aria-hidden="true">
                        ⠿
                      </span>
                      <span className="widget-tools-title">{title || t("boards.type.NOTE")}</span>
                    </div>
                    <button
                      className="icon-button"
                      disabled={index === 0}
                      onClick={() => move(index, index - 1)}
                      aria-label={t("boards.moveBefore", { title })}
                    >
                      ←
                    </button>
                    <button
                      className="icon-button"
                      disabled={index === widgets.length - 1}
                      onClick={() => move(index, index + 1)}
                      aria-label={t("boards.moveAfter", { title })}
                    >
                      →
                    </button>
                    <select
                      value={w.width}
                      onChange={(e) => {
                        const width = Number(e.target.value) as Widget["width"];
                        setWidgets((list) => list.map((x) => (x.id === w.id ? { ...x, width } : x)));
                      }}
                      aria-label={t("boards.width")}
                    >
                      {[1, 2, 3].map((n) => (
                        <option key={n} value={n}>
                          {t(`boards.width.${n}` as "boards.width.1")}
                        </option>
                      ))}
                    </select>
                    <button className="link" onClick={() => setForm(w)}>
                      {t("boards.configure")}
                    </button>
                    <button
                      className="link danger-link"
                      onClick={() => setWidgets((list) => list.filter((x) => x.id !== w.id))}
                    >
                      {t("boards.remove")}
                    </button>
                  </div>
                )}
                <DashboardWidget widget={w} title={title} period={period} />
              </div>
            );
          })}
        </div>
      )}
    </>
  );
}

function blankWidget(): Widget {
  return { id: newWidgetId(), type: "SERVICE_CHART", title: null, serviceId: null, metric: "requests", text: null, width: 1 };
}

/** Adds a widget or changes one: what it shows, for which service, its title and width. */
function WidgetForm({
  initial,
  isNew,
  services,
  onSubmit,
  onCancel,
}: {
  initial: Widget;
  isNew: boolean;
  services: Service[];
  onSubmit: (widget: Widget) => void;
  onCancel: () => void;
}) {
  const [w, setW] = useState<Widget>(initial);
  const metrics = useQuery({
    queryKey: ["business-metrics"],
    queryFn: () => api<BusinessMetric[]>("/api/business-metrics"),
    enabled: w.type === "BUSINESS_METRIC",
  });
  const serviceMetrics = (metrics.data ?? []).filter((m) => m.serviceId === w.serviceId);
  const update = (patch: Partial<Widget>) => setW((current) => ({ ...current, ...patch }));

  function changeType(type: WidgetType) {
    update({
      type,
      metric: type === "SERVICE_CHART" ? "requests" : null,
      text: type === "NOTE" ? (w.text ?? "") : null,
      serviceId: type === "NOTE" ? null : w.serviceId,
    });
  }
  function submit(event: FormEvent) {
    event.preventDefault();
    onSubmit({ ...w, title: w.title?.trim() || null, text: w.type === "NOTE" ? (w.text ?? "").trim() : null });
  }
  const valid =
    (!needsService(w.type) || w.serviceId !== null) &&
    (w.type !== "BUSINESS_METRIC" || !!w.metric) &&
    (w.type !== "NOTE" || !!w.text?.trim());

  return (
    <form className="card grid widget-form" style={{ gap: 12, marginBottom: 14 }} onSubmit={submit}>
      <h2 style={{ margin: 0 }}>{isNew ? t("boards.add") : t("boards.configure")}</h2>
      <div className="toolbar">
        <label>
          {t("boards.type")}
          <select value={w.type} onChange={(e) => changeType(e.target.value as WidgetType)}>
            {WIDGET_TYPES.map((type) => (
              <option key={type} value={type}>
                {t(`boards.type.${type}` as const)}
              </option>
            ))}
          </select>
        </label>
        {w.type !== "NOTE" && (
          <label>
            {t("common.service")}
            <select
              value={w.serviceId ?? ""}
              onChange={(e) =>
                update({
                  serviceId: e.target.value ? Number(e.target.value) : null,
                  metric: w.type === "BUSINESS_METRIC" ? null : w.metric,
                })
              }
              required={needsService(w.type)}
            >
              <option value="">{needsService(w.type) ? t("boards.chooseService") : t("common.all")}</option>
              {services.map((s) => (
                <option key={s.id} value={s.id}>
                  {s.name}
                </option>
              ))}
            </select>
          </label>
        )}
        {w.type === "SERVICE_CHART" && (
          <label>
            {t("boards.metric")}
            <select value={w.metric ?? "requests"} onChange={(e) => update({ metric: e.target.value })}>
              {SERVICE_METRICS.map((m) => (
                <option key={m} value={m}>
                  {t(`chart.${m}` as const)}
                </option>
              ))}
            </select>
          </label>
        )}
        {w.type === "BUSINESS_METRIC" && (
          <label>
            {t("boards.metric")}
            <select value={w.metric ?? ""} onChange={(e) => update({ metric: e.target.value || null })} required>
              <option value="">{serviceMetrics.length ? t("boards.chooseMetric") : t("boards.noMetric")}</option>
              {serviceMetrics.map((m) => (
                <option key={m.name} value={m.name}>
                  {m.label || m.name}
                </option>
              ))}
            </select>
          </label>
        )}
        <label>
          {t("boards.width")}
          <select value={w.width} onChange={(e) => update({ width: Number(e.target.value) as Widget["width"] })}>
            {[1, 2, 3].map((n) => (
              <option key={n} value={n}>
                {t(`boards.width.${n}` as "boards.width.1")}
              </option>
            ))}
          </select>
        </label>
      </div>
      <label>
        {t("boards.widgetTitle")}
        <input
          maxLength={100}
          value={w.title ?? ""}
          onChange={(e) => update({ title: e.target.value })}
          placeholder={t("boards.widgetTitlePlaceholder")}
        />
      </label>
      {w.type === "NOTE" && (
        <label>
          {t("boards.text")}
          <textarea rows={4} maxLength={2000} value={w.text ?? ""} onChange={(e) => update({ text: e.target.value })} required />
        </label>
      )}
      <div className="row">
        <button className="primary" type="submit" disabled={!valid}>
          {isNew ? t("boards.addButton") : t("boards.apply")}
        </button>
        <button type="button" onClick={onCancel}>
          {t("common.cancel")}
        </button>
      </div>
    </form>
  );
}
