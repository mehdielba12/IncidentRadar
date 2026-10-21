import { useQuery } from "@tanstack/react-query";
import { Link, useSearchParams } from "react-router";
import { api } from "../api/client";
import type { ErrorGroup, ErrorStatus, Service } from "../api/types";
import { EmptyState } from "../components/EmptyState";
import ErrorBars from "../components/ErrorBars";
import ErrorTitle from "../components/ErrorTitle";
import { Skeleton } from "../components/Feedback";
import { t } from "../i18n";
import { formatAgo, formatCount } from "../lib/format";
import { useNow } from "../lib/hooks";
import { isNewError, isRegression } from "../lib/errors";

const STATUSES: (ErrorStatus | "ALL")[] = ["UNRESOLVED", "RESOLVED", "IGNORED", "ALL"];
const SORTS = ["recent", "frequent", "new"] as const;

/** Error groups to triage: what fails, where in the code, how often, since which version. */
export default function ErrorsPage() {
  const [params, setParams] = useSearchParams();
  const status = STATUSES.find((s) => s === params.get("status")) ?? "UNRESOLVED";
  const sort = SORTS.find((s) => s === params.get("sort")) ?? "recent";
  const serviceId = params.get("serviceId") ?? "";
  const q = params.get("q") ?? "";
  const update = (changes: Record<string, string>) => {
    const next = new URLSearchParams(params);
    for (const [k, v] of Object.entries(changes)) {
      if (v) next.set(k, v);
      else next.delete(k);
    }
    setParams(next, { replace: true });
  };

  const services = useQuery({ queryKey: ["services"], queryFn: () => api<Service[]>("/api/services") });
  const errors = useQuery({
    queryKey: ["errors", status, sort, serviceId, q],
    queryFn: () => api<ErrorGroup[]>("/api/errors", { query: { status, sort, serviceId, q } }),
    refetchInterval: 30_000,
  });
  const filtered = Boolean(serviceId || q);

  return (
    <>
      <div className="page-header">
        <div>
          <h1>{t("nav.errors")}</h1>
          <div className="meta">{t("errors.subtitle")}</div>
        </div>
      </div>
      <div className="card toolbar" style={{ marginBottom: 14 }}>
        <div className="segmented" role="group" aria-label={t("common.state")}>
          {STATUSES.map((s) => (
            <button key={s} aria-pressed={status === s} onClick={() => update({ status: s === "UNRESOLVED" ? "" : s })}>
              {t(`errors.status.${s}` as const)}
            </button>
          ))}
        </div>
        <label>
          {t("common.service")}
          <select value={serviceId} onChange={(e) => update({ serviceId: e.target.value })}>
            <option value="">{t("common.all")}</option>
            {services.data?.map((s) => (
              <option key={s.id} value={s.id}>
                {s.name}
              </option>
            ))}
          </select>
        </label>
        <label>
          {t("traces.sort")}
          <select value={sort} onChange={(e) => update({ sort: e.target.value === "recent" ? "" : e.target.value })}>
            {SORTS.map((s) => (
              <option key={s} value={s}>
                {t(`errors.sort.${s}` as const)}
              </option>
            ))}
          </select>
        </label>
        <label style={{ flex: 1, minWidth: 200 }}>
          {t("common.search")}
          <input
            type="search"
            defaultValue={q}
            placeholder={t("errors.search")}
            onKeyDown={(e) => e.key === "Enter" && update({ q: e.currentTarget.value.trim() })}
            onBlur={(e) => e.currentTarget.value.trim() !== q && update({ q: e.currentTarget.value.trim() })}
          />
        </label>
      </div>
      {errors.isError && <div className="error-box">{errors.error.message}</div>}
      <div className="card">
        {errors.isPending && <Skeleton height={200} />}
        {errors.isSuccess && errors.data.length === 0 && (
          <EmptyState
            kind={filtered ? "search" : "quiet"}
            title={filtered ? t("errors.noneFiltered") : t("errors.none")}
            text={filtered ? undefined : t("errors.noneText")}
          />
        )}
        {errors.isSuccess && errors.data.length > 0 && (
          <ul className="error-list">
            {errors.data.map((e) => (
              <ErrorRow key={e.id} error={e} />
            ))}
          </ul>
        )}
      </div>
    </>
  );
}

function ErrorRow({ error: e }: { error: ErrorGroup }) {
  const now = useNow(30_000);
  return (
    <li>
      <Link to={`/errors/${e.id}`} className="error-row">
        <div className="error-main">
          <div className="row" style={{ gap: 6, flexWrap: "wrap" }}>
            {isRegression(e) && <span className="badge silent">{t("errors.regression")}</span>}
            {isNewError(e, now) && <span className="badge degraded">{t("errors.new")}</span>}
            {e.status !== "UNRESOLVED" && <span className="badge neutral">{t(`errors.state.${e.status}` as const)}</span>}
            <strong className="error-title">
              <ErrorTitle title={e.title} />
            </strong>
          </div>
          <div className="meta">
            <span className="mono">{e.culprit ?? e.exceptionType ?? ""}</span>
            {(e.culprit || e.exceptionType) && " · "}
            {e.serviceName}
            {e.lastVersion && ` · ${e.firstVersion && e.firstVersion !== e.lastVersion ? t("errors.versions", { first: e.firstVersion, last: e.lastVersion }) : e.lastVersion}`}
          </div>
          <div className="meta">{t("errors.seen", { last: formatAgo(e.lastSeen, now), first: formatAgo(e.firstSeen, now) })}</div>
        </div>
        <ErrorBars counts={e.lastDay} label={t("errors.lastDayLabel", { title: e.title })} />
        <div className="error-count">
          <strong>{formatCount(e.occurrences)}</strong>
          <span className="meta">{t("errors.count", { count: e.occurrences }).replace(/^[\d\s ,.]+/, "")}</span>
        </div>
      </Link>
    </li>
  );
}
