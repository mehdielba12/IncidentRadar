import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useState, type FormEvent } from "react";
import { api } from "../api/client";
import type { NotificationSettings, Organization } from "../api/types";
import { useAuth } from "../auth/AuthContext";
import ApiKeys from "../components/ApiKeys";
import { Skeleton } from "../components/Feedback";
import { t } from "../i18n";
import { formatDateTime } from "../lib/format";
import { toast } from "../lib/toast";

export default function OrganizationPage() {
  const { user } = useAuth();
  return (
    <>
      <div className="page-header">
        <h1>{t("org.title")}</h1>
      </div>
      <p className="meta" style={{ marginTop: 0 }}>
        {t("org.visibility")} <strong>{user?.organization.name}</strong>{" "}
        {user && t("org.createdOn", { date: formatDateTime(user.organization.createdAt) })}.
      </p>
      <div className="grid" style={{ gap: 14 }}>
        <RenameForm />
        <SsoDomainForm />
        <StatusPageForm />
        <NotificationsForm />
        <ApiKeys />
      </div>
    </>
  );
}

function RenameForm() {
  const { user, refresh } = useAuth();
  const [name, setName] = useState(user?.organization.name ?? "");
  const rename = useMutation({
    mutationFn: () => api<Organization>("/api/organization", { method: "PUT", body: { name } }),
    onSuccess: () => {
      toast.success(t("common.saved"));
      return refresh();
    },
  });

  function submit(event: FormEvent) {
    event.preventDefault();
    rename.mutate();
  }

  return (
    <form className="card toolbar" onSubmit={submit}>
      <label style={{ flex: 1 }}>
        {t("common.name")}
        <input required maxLength={100} value={name} onChange={(e) => setName(e.target.value)} />
      </label>
      <button className="primary" type="submit" disabled={rename.isPending || name.trim() === user?.organization.name}>
        {t("org.rename")}
      </button>
      {rename.isError && <div className="error-box">{rename.error.message}</div>}
    </form>
  );
}

function SsoDomainForm() {
  const { user, refresh } = useAuth();
  const saved = user?.organization.ssoDomain ?? "";
  const [domain, setDomain] = useState(saved);
  const claim = useMutation({
    mutationFn: () => api<Organization>("/api/organization/sso-domain", { method: "PUT", body: { domain: domain.trim() } }),
    onSuccess: () => {
      toast.success(t("common.saved"));
      return refresh();
    },
  });

  function submit(event: FormEvent) {
    event.preventDefault();
    claim.mutate();
  }

  return (
    <form className="card grid" style={{ gap: 10 }} onSubmit={submit}>
      <div>
        <h2 style={{ margin: 0 }}>{t("org.sso")}</h2>
        <p className="meta" style={{ margin: "4px 0 0" }}>
          {t("org.ssoText")}
        </p>
      </div>
      <div className="toolbar">
        <label style={{ flex: 1 }}>
          {t("org.domain")}
          <input placeholder="example.com" maxLength={255} value={domain} onChange={(e) => setDomain(e.target.value)} />
        </label>
        {/* Releasing only makes sense for a domain the organization holds; nothing changed, nothing to send. */}
        <button className="primary" type="submit" disabled={claim.isPending || domain.trim() === saved}>
          {!domain.trim() && saved ? t("org.release") : t("org.claim")}
        </button>
      </div>
      {claim.isError && <div className="error-box">{claim.error.message}</div>}
    </form>
  );
}

function StatusPageForm() {
  const { user, refresh } = useAuth();
  const org = user?.organization;
  const [enabled, setEnabled] = useState(org?.statusPageEnabled ?? false);
  const [slug, setSlug] = useState(org?.statusPageSlug ?? "");
  const save = useMutation({
    mutationFn: () =>
      api<Organization>("/api/organization/status-page", { method: "PUT", body: { enabled, slug: slug.trim() } }),
    onSuccess: () => {
      toast.success(t("common.saved"));
      return refresh();
    },
  });

  function submit(event: FormEvent) {
    event.preventDefault();
    save.mutate();
  }

  const url = `${window.location.origin}/status/${slug.trim()}`;
  return (
    <form className="card grid" style={{ gap: 10 }} onSubmit={submit}>
      <div>
        <h2 style={{ margin: 0 }}>{t("org.statusPage")}</h2>
        <p className="meta" style={{ margin: "4px 0 0" }}>
          {t("org.statusPageText")}
        </p>
      </div>
      <div className="toolbar">
        <label style={{ flex: 1 }}>
          {t("org.slug")}
          <input
            placeholder="boutique-atlas"
            maxLength={60}
            pattern="[a-z0-9][a-z0-9\-]{2,59}"
            value={slug}
            onChange={(e) => setSlug(e.target.value.toLowerCase())}
          />
        </label>
        <label className="row" style={{ alignSelf: "center", color: "var(--text)" }}>
          <input type="checkbox" checked={enabled} onChange={(e) => setEnabled(e.target.checked)} />
          {t("org.statusPagePublic")}
        </label>
        <button className="primary" type="submit" disabled={save.isPending || (enabled && !slug.trim())}>
          {t("org.statusPageSave")}
        </button>
      </div>
      {org?.statusPageEnabled && org.statusPageSlug && (
        <div className="meta">
          {t("org.statusPageLive")}{" "}
          <a href={`/status/${org.statusPageSlug}`} target="_blank" rel="noreferrer" className="mono">
            {`${window.location.origin}/status/${org.statusPageSlug}`}
          </a>
        </div>
      )}
      {!org?.statusPageEnabled && slug.trim() && <div className="meta mono">{url}</div>}
      {save.isError && <div className="error-box">{save.error.message}</div>}
    </form>
  );
}

function NotificationsForm() {
  const settings = useQuery({
    queryKey: ["organization-notifications"],
    queryFn: () => api<NotificationSettings>("/api/organization/notifications"),
  });
  if (settings.isError) return <div className="error-box">{settings.error.message}</div>;
  if (!settings.data) {
    return (
      <div className="card">
        <Skeleton height={180} />
      </div>
    );
  }
  return <NotificationsEditor initial={settings.data} />;
}

function NotificationsEditor({ initial }: { initial: NotificationSettings }) {
  const queryClient = useQueryClient();
  const [stored, setStored] = useState(initial);
  const [webhookUrl, setWebhookUrl] = useState(initial.webhookUrl ?? "");
  // null: keep the stored secret; "": remove it.
  const [secret, setSecret] = useState<string | null>(null);
  const [slackSecret, setSlackSecret] = useState<string | null>(null);
  const [emails, setEmails] = useState(initial.emails.join(", "));
  const [saved, setSaved] = useState(false);

  const save = useMutation({
    mutationFn: () =>
      api<NotificationSettings>("/api/organization/notifications", {
        method: "PUT",
        body: {
          webhookUrl: webhookUrl.trim(),
          webhookSecret: secret,
          slackSigningSecret: slackSecret,
          emails: emails
            .split(/[,;\s]+/)
            .map((e) => e.trim())
            .filter(Boolean),
        },
      }),
    onSuccess: (data) => {
      setStored(data);
      setSecret(null);
      setSlackSecret(null);
      setSaved(true);
      toast.success(t("common.saved"));
      queryClient.setQueryData(["organization-notifications"], data);
    },
  });

  function submit(event: FormEvent) {
    event.preventDefault();
    setSaved(false);
    save.mutate();
  }

  return (
    <form className="card" style={{ display: "grid", gap: 14 }} onSubmit={submit}>
      <div>
        <h2 style={{ margin: 0 }}>{t("org.notifications")}</h2>
        <p className="meta" style={{ margin: "4px 0 0" }}>
          {t("org.notificationsText")}
        </p>
      </div>
      <label>
        {t("org.webhook")}
        <input
          type="url"
          placeholder="https://hooks.slack.com/services/…"
          maxLength={500}
          value={webhookUrl}
          onChange={(e) => setWebhookUrl(e.target.value)}
        />
        <span className="meta">{t("org.webhookHint")}</span>
      </label>
      <label>
        {t("org.secret")}
        <input
          type="password"
          autoComplete="off"
          maxLength={200}
          placeholder={stored.webhookSecretSet ? t("org.secretKeep") : t("org.secretNone")}
          value={secret ?? ""}
          onChange={(e) => setSecret(e.target.value)}
        />
        {stored.webhookSecretSet && (
          <button type="button" className="link" style={{ justifySelf: "start" }} onClick={() => setSecret("")}>
            {t("org.secretRemove")}
          </button>
        )}
      </label>
      <label>
        {t("org.slackSecret")}
        <input
          type="password"
          autoComplete="off"
          maxLength={200}
          placeholder={stored.slackSigningSecretSet ? t("org.secretKeep") : t("org.secretNone")}
          value={slackSecret ?? ""}
          onChange={(e) => setSlackSecret(e.target.value)}
        />
        <span className="meta">
          {t("org.slackHint")} <code>{`${window.location.origin}/api/integrations/slack/actions`}</code>
        </span>
        {stored.slackSigningSecretSet && !/^https:\/\/hooks\.slack\.com\//.test(webhookUrl.trim()) && (
          <span className="meta warn-text">{t("org.slackNeedsWebhook")}</span>
        )}
        {stored.slackSigningSecretSet && (
          <button type="button" className="link" style={{ justifySelf: "start" }} onClick={() => setSlackSecret("")}>
            {t("org.secretRemove")}
          </button>
        )}
      </label>
      <label>
        {t("org.emails")}
        <input value={emails} onChange={(e) => setEmails(e.target.value)} placeholder="oncall@example.com" />
      </label>
      <div className="row">
        <button className="primary" type="submit" disabled={save.isPending}>
          {t("common.save")}
        </button>
        {saved && <span className="meta">{t("common.saved")}</span>}
      </div>
      {save.isError && <div className="error-box">{save.error.message}</div>}
    </form>
  );
}
