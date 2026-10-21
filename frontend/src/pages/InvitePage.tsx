import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useState, type FormEvent } from "react";
import { useNavigate, useParams } from "react-router";
import { ApiError, api } from "../api/client";
import type { InvitationPreview } from "../api/types";
import { useAuth } from "../auth/AuthContext";
import { RadarIcon } from "../components/Layout";
import { t } from "../i18n";
import { formatDateTime } from "../lib/format";

/** Where an invitation link lands: choose a name and a password, and join the organization. */
export default function InvitePage() {
  const token = useParams().token ?? "";
  const { refresh } = useAuth();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const invitation = useQuery({
    queryKey: ["invitation", token],
    queryFn: () => api<InvitationPreview>(`/api/invitations/accept/${encodeURIComponent(token)}`),
    retry: false,
  });
  const [fullName, setFullName] = useState("");
  const [password, setPassword] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);

  async function submit(event: FormEvent) {
    event.preventDefault();
    setSubmitting(true);
    setError(null);
    try {
      await api("/api/invitations/accept", { method: "POST", body: { token, fullName, password } });
      queryClient.clear();
      await refresh();
      navigate("/", { replace: true });
    } catch (e) {
      setError(e instanceof ApiError && e.status === 409 ? t("login.emailTaken") : t("invite.failed"));
    } finally {
      setSubmitting(false);
    }
  }

  return (
    <div className="login-page single">
      <div className="login-side">
        <form className="card login-card" onSubmit={submit}>
          <div className="row" style={{ fontSize: 18, fontWeight: 700 }}>
            <RadarIcon size={28} /> IncidentRadar
          </div>
          {invitation.isPending && <p className="meta">{t("common.loading")}</p>}
          {invitation.isError && (
            <div className="error-box" role="alert">
              {t("invite.invalid")}
            </div>
          )}
          {invitation.data && (
            <>
              <p style={{ margin: 0 }}>
                {t("invite.join", {
                  organization: invitation.data.organizationName,
                  role: t(`role.${invitation.data.role}` as const),
                })}
              </p>
              <p className="meta" style={{ margin: 0 }}>
                {invitation.data.email} · {t("invite.expires", { date: formatDateTime(invitation.data.expiresAt) })}
              </p>
              <label>
                {t("common.fullName")}
                <input
                  required
                  autoFocus
                  maxLength={120}
                  autoComplete="name"
                  value={fullName}
                  onChange={(e) => setFullName(e.target.value)}
                />
              </label>
              <label>
                {t("common.password")}
                <input
                  required
                  type="password"
                  minLength={12}
                  maxLength={128}
                  autoComplete="new-password"
                  value={password}
                  onChange={(e) => setPassword(e.target.value)}
                />
                <span className="meta">{t("login.passwordHint")}</span>
              </label>
              {error && (
                <div className="error-box" role="alert">
                  {error}
                </div>
              )}
              <button className="primary" type="submit" disabled={submitting}>
                {t("invite.accept")}
              </button>
            </>
          )}
        </form>
      </div>
    </div>
  );
}
