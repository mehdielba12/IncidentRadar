import { useMutation, useQuery } from "@tanstack/react-query";
import { useState, type FormEvent } from "react";
import { Link, useNavigate } from "react-router";
import { api } from "../api/client";
import type { CustomDashboard, DashboardSummary } from "../api/types";
import { useAuth } from "../auth/AuthContext";
import { EmptyState } from "../components/EmptyState";
import { SkeletonCards } from "../components/Feedback";
import { t } from "../i18n";
import { formatAgo } from "../lib/format";
import { toast } from "../lib/toast";

/** The organization's custom dashboards; developers and administrators create them. */
export default function BoardsPage() {
  const { user } = useAuth();
  const canEdit = user?.role === "DEVELOPER" || user?.role === "ADMIN";
  const navigate = useNavigate();
  const boards = useQuery({ queryKey: ["dashboards"], queryFn: () => api<DashboardSummary[]>("/api/dashboards") });
  const [name, setName] = useState("");
  const create = useMutation({
    mutationFn: () => api<CustomDashboard>("/api/dashboards", { method: "POST", body: { name: name.trim(), widgets: [] } }),
    onSuccess: (board) => navigate(`/dashboards/${board.id}?edit=1`),
    onError: (e) => toast.error(e.message),
  });

  function submit(event: FormEvent) {
    event.preventDefault();
    create.mutate();
  }

  return (
    <>
      <div className="page-header">
        <div>
          <h1>{t("boards.title")}</h1>
          <div className="meta">{t("boards.subtitle")}</div>
        </div>
        {canEdit && (
          <form className="row" onSubmit={submit}>
            <input
              required
              maxLength={100}
              value={name}
              onChange={(e) => setName(e.target.value)}
              placeholder={t("boards.namePlaceholder")}
              aria-label={t("boards.name")}
            />
            <button className="primary" type="submit" disabled={create.isPending || !name.trim()}>
              {t("boards.create")}
            </button>
          </form>
        )}
      </div>
      {boards.isError && <div className="error-box">{boards.error.message}</div>}
      {boards.isPending && <SkeletonCards count={3} height={110} />}
      {boards.isSuccess && boards.data.length === 0 && (
        <div className="card">
          <EmptyState kind="chart" title={t("boards.none")} text={canEdit ? t("boards.noneText") : t("boards.noneViewer")} />
        </div>
      )}
      <div className="grid boards-grid">
        {boards.data?.map((b) => (
          <Link key={b.id} to={`/dashboards/${b.id}`} className="card board-link">
            <strong>{b.name}</strong>
            <span className="meta">{t("boards.widgets", { count: b.widgetCount })}</span>
            <span className="meta">
              {t("boards.updated", { ago: formatAgo(b.updatedAt) })}
              {b.createdBy && ` · ${t("boards.by", { name: b.createdBy })}`}
            </span>
          </Link>
        ))}
      </div>
    </>
  );
}
