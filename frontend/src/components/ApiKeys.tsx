import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useState, type FormEvent } from "react";
import { api } from "../api/client";
import type { ApiKey, CreatedApiKey } from "../api/types";
import { t } from "../i18n";
import { formatAgo, formatDateMinute } from "../lib/format";
import { toast } from "../lib/toast";

/** The organization's API keys: create (the key is shown once), see their last use, revoke. */
export default function ApiKeys() {
  const queryClient = useQueryClient();
  const keys = useQuery({ queryKey: ["api-keys"], queryFn: () => api<ApiKey[]>("/api/api-keys") });
  const [name, setName] = useState("");
  const [scope, setScope] = useState<"READ" | "WRITE">("WRITE");
  const [expires, setExpires] = useState("");
  const [created, setCreated] = useState<string | null>(null);
  const [copied, setCopied] = useState(false);

  const create = useMutation({
    mutationFn: () =>
      api<CreatedApiKey>("/api/api-keys", {
        method: "POST",
        body: { name: name.trim(), scope, expiresInDays: expires ? Number(expires) : null },
      }),
    onSuccess: (result) => {
      setCreated(result.key);
      setCopied(false);
      setName("");
      void queryClient.invalidateQueries({ queryKey: ["api-keys"] });
    },
    onError: (e) => toast.error(e.message),
  });
  const revoke = useMutation({
    mutationFn: (id: number) => api(`/api/api-keys/${id}`, { method: "DELETE" }),
    onSuccess: () => {
      toast.success(t("apikeys.revoked"));
      void queryClient.invalidateQueries({ queryKey: ["api-keys"] });
    },
  });

  function submit(event: FormEvent) {
    event.preventDefault();
    create.mutate();
  }

  return (
    <section className="card grid" style={{ gap: 12 }}>
      <div>
        <h2 style={{ margin: 0 }}>{t("apikeys.title")}</h2>
        <p className="meta" style={{ margin: "4px 0 0" }}>
          {t("apikeys.text")}
        </p>
      </div>
      <form className="toolbar" onSubmit={submit}>
        <label style={{ flex: 1, minWidth: 180 }}>
          {t("apikeys.name")}
          <input required maxLength={100} value={name} onChange={(e) => setName(e.target.value)} placeholder="CI GitHub Actions" />
        </label>
        <label>
          {t("apikeys.scope")}
          <select value={scope} onChange={(e) => setScope(e.target.value === "READ" ? "READ" : "WRITE")}>
            <option value="WRITE">{t("apikeys.scope.WRITE")}</option>
            <option value="READ">{t("apikeys.scope.READ")}</option>
          </select>
        </label>
        <label>
          {t("apikeys.expires")}
          <select value={expires} onChange={(e) => setExpires(e.target.value)}>
            <option value="">{t("apikeys.never")}</option>
            <option value="30">30 j</option>
            <option value="90">90 j</option>
            <option value="365">365 j</option>
          </select>
        </label>
        <button className="primary" type="submit" disabled={create.isPending || !name.trim()}>
          {t("apikeys.create")}
        </button>
      </form>
      {created && (
        <div className="notice">
          <strong>{t("apikeys.copyNow")}</strong>
          <div className="row" style={{ marginTop: 6 }}>
            <code className="mono" style={{ overflowWrap: "anywhere", flex: 1 }}>
              {created}
            </code>
            <button
              type="button"
              onClick={() => {
                void navigator.clipboard?.writeText(created);
                setCopied(true);
              }}
            >
              {copied ? t("common.copied") : t("common.copy")}
            </button>
          </div>
          <pre className="code-sample" style={{ margin: "8px 0 0" }}>{`curl -H "Authorization: Bearer ${created}" \\\n  ${window.location.origin}/api/incidents?open=true`}</pre>
        </div>
      )}
      {keys.data && keys.data.length > 0 && (
        <div className="table-wrap">
          <table>
            <thead>
              <tr>
                <th>{t("common.name")}</th>
                <th>{t("apikeys.scope")}</th>
                <th>{t("apikeys.lastUsed")}</th>
                <th />
              </tr>
            </thead>
            <tbody>
              {keys.data.map((k) => (
                <tr key={k.id} className={k.revokedAt ? "revoked" : ""}>
                  <td>
                    <strong>{k.name}</strong>
                    <div className="meta mono">irk_{k.prefix}_…</div>
                    <div className="meta">
                      {t("apikeys.createdBy", { name: k.createdBy, date: formatDateMinute(k.createdAt) })}
                      {k.expiresAt && ` · ${t("apikeys.expiresOn", { date: formatDateMinute(k.expiresAt) })}`}
                    </div>
                  </td>
                  <td>
                    <span className="badge neutral plain">{t(`apikeys.scope.${k.scope}` as const)}</span>
                  </td>
                  <td className="meta">{k.lastUsedAt ? formatAgo(k.lastUsedAt) : t("common.never")}</td>
                  <td style={{ textAlign: "right" }}>
                    {k.revokedAt ? (
                      <span className="badge disabled">{t("apikeys.revokedBadge")}</span>
                    ) : (
                      <button
                        className="danger"
                        disabled={revoke.isPending}
                        onClick={() => window.confirm(t("apikeys.revokeConfirm", { name: k.name })) && revoke.mutate(k.id)}
                      >
                        {t("apikeys.revoke")}
                      </button>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </section>
  );
}
