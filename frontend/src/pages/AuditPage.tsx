import { useQuery } from "@tanstack/react-query";
import { useState } from "react";
import { Link, useSearchParams } from "react-router";
import { api } from "../api/client";
import type { AuditPage as Page } from "../api/types";
import { EmptyState } from "../components/EmptyState";
import { Skeleton } from "../components/Feedback";
import { t, type MessageKey } from "../i18n";
import { auditAction, auditTarget } from "../lib/audit";
import { downloadFile, toCsv } from "../lib/export";
import { formatDateTime } from "../lib/format";

const RESOURCES = ["rules", "services", "users", "invitations", "organization", "incidents", "silences", "oncall", "uptime", "errors", "slos", "reports", "business-metrics", "dashboards", "api-keys"];
const SIZE = 50;

/** Who changed what, and when: every successful change made through the API in the organization. */
export default function AuditPage() {
  const [params, setParams] = useSearchParams();
  const actor = params.get("actor") ?? "";
  const resource = params.get("resource") ?? "";
  const [page, setPage] = useState(0);
  const update = (key: string, value: string) => {
    const next = new URLSearchParams(params);
    if (value) next.set(key, value);
    else next.delete(key);
    setParams(next, { replace: true });
    setPage(0);
  };
  const audit = useQuery({
    queryKey: ["audit", actor, resource, page],
    queryFn: () => api<Page>("/api/audit", { query: { actor, resource, page, size: SIZE } }),
  });

  async function exportCsv() {
    const all = await api<Page>("/api/audit", { query: { actor, resource, page: 0, size: 200 } });
    downloadFile(
      "audit.csv",
      toCsv(
        [t("common.date"), t("audit.who"), t("audit.action"), t("audit.target"), t("audit.address")],
        all.items.map((e) => [e.at, e.actorName, auditAction(e), auditTarget(e)?.label ?? "", e.address ?? ""]),
      ),
    );
  }

  const data = audit.data;
  return (
    <>
      <div className="page-header">
        <div>
          <h1>{t("nav.audit")}</h1>
          <div className="meta">{t("audit.subtitle")}</div>
        </div>
        <button onClick={() => void exportCsv()} disabled={!data || data.total === 0}>
          {t("audit.export")}
        </button>
      </div>
      <div className="card toolbar" style={{ marginBottom: 14 }}>
        <label>
          {t("audit.who")}
          <select value={actor} onChange={(e) => update("actor", e.target.value)}>
            <option value="">{t("common.all")}</option>
            {data?.actors.map((a) => (
              <option key={`${a.kind}:${a.id}`} value={`${a.kind}:${a.id}`}>
                {a.name}
              </option>
            ))}
          </select>
        </label>
        <label>
          {t("audit.resource")}
          <select value={resource} onChange={(e) => update("resource", e.target.value)}>
            <option value="">{t("common.all")}</option>
            {RESOURCES.map((r) => (
              <option key={r} value={r}>
                {t(`audit.r.${r}` as MessageKey)}
              </option>
            ))}
          </select>
        </label>
      </div>
      {audit.isError && <div className="error-box">{audit.error.message}</div>}
      <div className="card">
        {audit.isPending && <Skeleton height={240} />}
        {data && data.total === 0 && <EmptyState kind="search" title={t("audit.none")} text={t("audit.noneText")} />}
        {data && data.total > 0 && (
          <>
            <div className="table-wrap">
              <table>
                <thead>
                  <tr>
                    <th>{t("common.date")}</th>
                    <th>{t("audit.who")}</th>
                    <th>{t("audit.action")}</th>
                    <th>{t("audit.target")}</th>
                  </tr>
                </thead>
                <tbody>
                  {data.items.map((e) => {
                    const target = auditTarget(e);
                    return (
                      <tr key={e.id}>
                        <td className="mono" style={{ whiteSpace: "nowrap" }}>
                          {formatDateTime(e.at)}
                        </td>
                        <td>
                          {e.actorName}
                          {e.actorKind === "API_KEY" && <span className="badge neutral plain" style={{ marginLeft: 6 }}>{t("audit.apiKey")}</span>}
                          {e.address && <div className="meta mono">{e.address}</div>}
                        </td>
                        <td>{auditAction(e)}</td>
                        <td>{target ? target.to ? <Link to={target.to}>{target.label || t("audit.open")}</Link> : target.label : t("common.none")}</td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
            <div className="pager">
              <span>{t("audit.count", { count: data.total })}</span>
              <div className="row">
                <button disabled={page === 0} onClick={() => setPage(page - 1)}>
                  {t("audit.previous")}
                </button>
                <button disabled={(page + 1) * SIZE >= data.total} onClick={() => setPage(page + 1)}>
                  {t("audit.next")}
                </button>
              </div>
            </div>
          </>
        )}
      </div>
    </>
  );
}
