import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useState, type FormEvent } from "react";
import { api } from "../api/client";
import type { CreatedInvitation, Invitation, Role, User } from "../api/types";
import { EmptyState } from "../components/EmptyState";
import { CopyBox } from "../components/Onboarding";
import { useAuth } from "../auth/AuthContext";
import { t } from "../i18n";
import { formatDateTime } from "../lib/format";
import { toast } from "../lib/toast";

const ROLES: Role[] = ["VIEWER", "DEVELOPER", "ADMIN"];

export default function UsersPage() {
  const { user: me } = useAuth();
  const queryClient = useQueryClient();
  const users = useQuery({ queryKey: ["users"], queryFn: () => api<User[]>("/api/users") });

  const update = useMutation({
    mutationFn: ({ id, body }: { id: number; body: Partial<Pick<User, "role" | "active">> }) =>
      api<User>(`/api/users/${id}`, { method: "PATCH", body }),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: ["users"] }),
  });

  return (
    <>
      <div className="page-header">
        <h1>{t("nav.users")}</h1>
      </div>
      <InviteForm />
      <Invitations />
      <details className="card disclosure" style={{ marginTop: 14 }}>
        <summary>{t("users.createDirectly")}</summary>
        <div style={{ marginTop: 12 }}>
          <CreateUserForm />
        </div>
      </details>
      {update.isError && (
        <div className="error-box" style={{ marginTop: 14 }}>
          {update.error.message}
        </div>
      )}
      <div className="card" style={{ marginTop: 14 }}>
        <div className="table-wrap">
          <table>
            <thead>
              <tr>
                <th>{t("common.name")}</th>
                <th>{t("common.role")}</th>
                <th>{t("common.state")}</th>
                <th>{t("common.createdAt")}</th>
                <th />
              </tr>
            </thead>
            <tbody>
              {users.data?.map((u) => {
                const isMe = u.id === me?.id;
                return (
                  <tr key={u.id}>
                    <td>
                      <strong>{u.fullName}</strong> {isMe && <span className="meta">{t("common.you")}</span>}
                      <div className="meta">{u.email}</div>
                    </td>
                    <td>
                      <select
                        value={u.role}
                        disabled={isMe}
                        aria-label={t("users.roleOf", { name: u.fullName })}
                        onChange={(e) => update.mutate({ id: u.id, body: { role: e.target.value as Role } })}
                      >
                        {ROLES.map((r) => (
                          <option key={r} value={r}>
                            {t(`role.${r}` as const)}
                          </option>
                        ))}
                      </select>
                    </td>
                    <td>
                      <span className={`badge ${u.active ? "ok" : "disabled"}`}>
                        {u.active ? t("common.active") : t("common.disabled")}
                      </span>
                    </td>
                    <td className="mono">{formatDateTime(u.createdAt)}</td>
                    <td style={{ textAlign: "right" }}>
                      {!isMe && (
                        <button
                          className={u.active ? "danger" : ""}
                          onClick={() => update.mutate({ id: u.id, body: { active: !u.active } })}
                        >
                          {u.active ? t("common.disable") : t("common.enable")}
                        </button>
                      )}
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      </div>
      <p className="meta">{t("users.sessionsNote")}</p>
    </>
  );
}

function CreateUserForm() {
  const queryClient = useQueryClient();
  const [form, setForm] = useState({ email: "", fullName: "", role: "VIEWER" as Role, password: "" });
  const set = (key: keyof typeof form) => (e: { target: { value: string } }) => setForm({ ...form, [key]: e.target.value });

  const create = useMutation({
    mutationFn: () => api<User>("/api/users", { method: "POST", body: form }),
    onSuccess: () => {
      toast.success(t("users.created"));
      setForm({ email: "", fullName: "", role: "VIEWER", password: "" });
      void queryClient.invalidateQueries({ queryKey: ["users"] });
    },
  });

  function submit(event: FormEvent) {
    event.preventDefault();
    create.mutate();
  }

  return (
    <form className="card toolbar" onSubmit={submit}>
      <label>
        {t("common.fullName")}
        <input required maxLength={120} value={form.fullName} onChange={set("fullName")} />
      </label>
      <label>
        {t("common.email")}
        <input required type="email" value={form.email} onChange={set("email")} />
      </label>
      <label>
        {t("common.role")}
        <select value={form.role} onChange={set("role")}>
          {ROLES.map((r) => (
            <option key={r} value={r}>
              {t(`role.${r}` as const)}
            </option>
          ))}
        </select>
      </label>
      <label>
        {t("users.initialPassword")}
        <input
          required
          type="password"
          autoComplete="new-password"
          minLength={12}
          maxLength={128}
          value={form.password}
          onChange={set("password")}
        />
      </label>
      <button className="primary" type="submit" disabled={create.isPending}>
        {t("users.create")}
      </button>
      {create.isError && <div className="error-box">{create.error.message}</div>}
    </form>
  );
}

function InviteForm() {
  const queryClient = useQueryClient();
  const [email, setEmail] = useState("");
  const [role, setRole] = useState<Role>("DEVELOPER");
  const [created, setCreated] = useState<CreatedInvitation | null>(null);
  const invite = useMutation({
    mutationFn: () => api<CreatedInvitation>("/api/invitations", { method: "POST", body: { email, role } }),
    onSuccess: (result) => {
      setCreated(result);
      setEmail("");
      toast.success(result.emailed ? t("invite.sent", { email: result.invitation.email }) : t("invite.created"));
      void queryClient.invalidateQueries({ queryKey: ["invitations"] });
    },
  });

  function submit(event: FormEvent) {
    event.preventDefault();
    invite.mutate();
  }

  return (
    <div className="card grid" style={{ gap: 12 }}>
      <div>
        <h2 style={{ margin: 0 }}>{t("invite.title")}</h2>
        <p className="meta" style={{ margin: "4px 0 0" }}>
          {t("invite.text")}
        </p>
      </div>
      <form className="toolbar" onSubmit={submit}>
        <label style={{ flex: "1 1 240px" }}>
          {t("common.email")}
          <input required type="email" value={email} onChange={(e) => setEmail(e.target.value)} />
        </label>
        <label>
          {t("common.role")}
          <select value={role} onChange={(e) => setRole(e.target.value as Role)}>
            {ROLES.map((r) => (
              <option key={r} value={r}>
                {t(`role.${r}` as const)}
              </option>
            ))}
          </select>
        </label>
        <button className="primary" type="submit" disabled={invite.isPending}>
          {t("invite.send")}
        </button>
      </form>
      {invite.isError && <div className="error-box">{invite.error.message}</div>}
      {created && (
        <div className="notice grid" style={{ gap: 8 }}>
          <div>
            <strong>{created.emailed ? t("invite.sent", { email: created.invitation.email }) : t("invite.copyLink")}</strong>{" "}
            {t("invite.linkOnce")}
          </div>
          <CopyBox value={created.link} />
        </div>
      )}
    </div>
  );
}

function Invitations() {
  const queryClient = useQueryClient();
  const invitations = useQuery({ queryKey: ["invitations"], queryFn: () => api<Invitation[]>("/api/invitations") });
  const revoke = useMutation({
    mutationFn: (id: number) => api(`/api/invitations/${id}`, { method: "DELETE" }),
    onSuccess: () => {
      toast.success(t("invite.revoked"));
      void queryClient.invalidateQueries({ queryKey: ["invitations"] });
    },
  });
  const list = invitations.data ?? [];
  if (invitations.isSuccess && list.length === 0) {
    return (
      <div className="card" style={{ marginTop: 14 }}>
        <EmptyState kind="team" title={t("invite.none")} text={t("invite.noneText")} compact />
      </div>
    );
  }
  return (
    <div className="card" style={{ marginTop: 14 }}>
      <h2>{t("invite.list")}</h2>
      <div className="table-wrap">
        <table>
          <thead>
            <tr>
              <th>{t("common.email")}</th>
              <th>{t("common.role")}</th>
              <th>{t("common.state")}</th>
              <th>{t("invite.expiresAt")}</th>
              <th />
            </tr>
          </thead>
          <tbody>
            {list.map((i) => (
              <tr key={i.id}>
                <td>
                  {i.email}
                  <div className="meta">{t("invite.by", { name: i.invitedBy })}</div>
                </td>
                <td>{t(`role.${i.role}` as const)}</td>
                <td>
                  <span className={`badge invite-${i.status}`}>{t(`invite.status.${i.status}` as const)}</span>
                </td>
                <td className="mono">{formatDateTime(i.expiresAt)}</td>
                <td style={{ textAlign: "right" }}>
                  {i.status === "PENDING" && (
                    <button className="danger" disabled={revoke.isPending} onClick={() => revoke.mutate(i.id)}>
                      {t("services.revoke")}
                    </button>
                  )}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </div>
  );
}
