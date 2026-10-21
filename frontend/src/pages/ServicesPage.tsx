import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useState, type FormEvent } from "react";
import { api } from "../api/client";
import type { CreatedKey, Environment, IngestionKey, Service } from "../api/types";
import { Skeleton } from "../components/Feedback";
import { CopyBox } from "../components/Onboarding";
import { EmptyState } from "../components/EmptyState";
import { t } from "../i18n";
import { formatDateTime } from "../lib/format";
import { toast } from "../lib/toast";

export default function ServicesPage() {
  const queryClient = useQueryClient();
  const services = useQuery({ queryKey: ["services"], queryFn: () => api<Service[]>("/api/services") });
  const [openId, setOpenId] = useState<number | null>(null);

  const toggle = useMutation({
    mutationFn: (s: Service) => api<Service>(`/api/services/${s.id}`, { method: "PATCH", body: { active: !s.active } }),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: ["services"] }),
  });

  return (
    <>
      <div className="page-header">
        <h1>{t("nav.services")}</h1>
      </div>
      <CreateServiceForm />
      <div className="card" style={{ marginTop: 14 }}>
        <div className="table-wrap">
          <table>
            <thead>
              <tr>
                <th>{t("common.name")}</th>
                <th>{t("common.environment")}</th>
                <th>{t("common.state")}</th>
                <th>{t("common.createdAt")}</th>
                <th />
              </tr>
            </thead>
            <tbody>
              {services.data?.map((s) => (
                <ServiceRow
                  key={s.id}
                  service={s}
                  open={openId === s.id}
                  onToggleKeys={() => setOpenId(openId === s.id ? null : s.id)}
                  onToggleActive={() => toggle.mutate(s)}
                />
              ))}
            </tbody>
          </table>
        </div>
        {services.isPending && <Skeleton height={120} />}
        {services.isSuccess && services.data.length === 0 && (
          <EmptyState kind="box" title={t("services.noneDeclared")} text={t("services.noneText")} />
        )}
      </div>
    </>
  );
}

function ServiceRow(props: { service: Service; open: boolean; onToggleKeys: () => void; onToggleActive: () => void }) {
  const { service: s } = props;
  return (
    <>
      <tr>
        <td>
          <strong>{s.name}</strong>
          {s.description && <div className="meta">{s.description}</div>}
        </td>
        <td>{t(`env.${s.environment}` as const)}</td>
        <td>
          <span className={`badge ${s.active ? "ok" : "disabled"}`}>
            {s.active ? t("common.active") : t("common.disabled")}
          </span>
        </td>
        <td className="mono">{formatDateTime(s.createdAt)}</td>
        <td style={{ textAlign: "right", whiteSpace: "nowrap" }}>
          <button onClick={props.onToggleKeys}>{props.open ? t("services.hideKeys") : t("services.keys")}</button>{" "}
          <button className={s.active ? "danger" : ""} onClick={props.onToggleActive}>
            {s.active ? t("common.disable") : t("common.enable")}
          </button>
        </td>
      </tr>
      {props.open && (
        <tr>
          <td colSpan={5} style={{ background: "var(--surface-2)" }}>
            <KeysPanel serviceId={s.id} />
          </td>
        </tr>
      )}
    </>
  );
}

function KeysPanel({ serviceId }: { serviceId: number }) {
  const queryClient = useQueryClient();
  const keys = useQuery({
    queryKey: ["keys", serviceId],
    queryFn: () => api<IngestionKey[]>(`/api/services/${serviceId}/keys`),
  });
  const [created, setCreated] = useState<CreatedKey | null>(null);
  const refresh = () => queryClient.invalidateQueries({ queryKey: ["keys", serviceId] });

  const create = useMutation({
    mutationFn: () => api<CreatedKey>(`/api/services/${serviceId}/keys`, { method: "POST" }),
    onSuccess: (key) => {
      setCreated(key);
      void refresh();
    },
  });
  const revoke = useMutation({
    mutationFn: (keyId: number) => api(`/api/services/${serviceId}/keys/${keyId}/revoke`, { method: "POST" }),
    onSuccess: () => void refresh(),
  });

  return (
    <div className="grid" style={{ gap: 10 }}>
      {created && (
        <div className="notice">
          <strong>{t("services.copyKeyNow")}</strong> {t("services.copyKeyNowText")}
          <div style={{ marginTop: 8 }}>
            <CopyBox value={created.key} />
          </div>
        </div>
      )}
      <div className="row">
        <span className="meta">{t("services.keyHeader")}</span>
        <span className="spacer" />
        <button className="primary" onClick={() => create.mutate()} disabled={create.isPending}>
          {t("services.generateKey")}
        </button>
      </div>
      <table>
        <thead>
          <tr>
            <th>{t("services.prefix")}</th>
            <th>{t("services.keyCreatedAt")}</th>
            <th>{t("common.state")}</th>
            <th />
          </tr>
        </thead>
        <tbody>
          {keys.data?.map((k) => (
            <tr key={k.id}>
              <td className="mono">ir_{k.prefix}_…</td>
              <td className="mono">{formatDateTime(k.createdAt)}</td>
              <td>
                {k.revokedAt ? (
                  <span className="badge disabled">{t("services.revokedOn", { date: formatDateTime(k.revokedAt) })}</span>
                ) : (
                  <span className="badge ok">{t("services.keyActive")}</span>
                )}
              </td>
              <td style={{ textAlign: "right" }}>
                {!k.revokedAt && (
                  <button
                    className="danger"
                    onClick={() => {
                      if (confirm(t("services.revokeConfirm", { prefix: k.prefix }))) {
                        revoke.mutate(k.id);
                      }
                    }}
                  >
                    {t("services.revoke")}
                  </button>
                )}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
      {keys.isSuccess && keys.data.length === 0 && <div className="meta">{t("services.noKeys")}</div>}
    </div>
  );
}

function CreateServiceForm() {
  const queryClient = useQueryClient();
  const [name, setName] = useState("");
  const [description, setDescription] = useState("");
  const [environment, setEnvironment] = useState<Environment>("PRODUCTION");

  const create = useMutation({
    mutationFn: () => api<Service>("/api/services", { method: "POST", body: { name, description, environment } }),
    onSuccess: (service) => {
      toast.success(t("services.added", { name: service.name }));
      setName("");
      setDescription("");
      void queryClient.invalidateQueries({ queryKey: ["services"] });
    },
  });

  function submit(event: FormEvent) {
    event.preventDefault();
    create.mutate();
  }

  return (
    <form className="card toolbar" onSubmit={submit}>
      <label>
        {t("common.name")}
        <input
          required
          value={name}
          onChange={(e) => setName(e.target.value)}
          pattern="[a-z0-9][a-z0-9\-]{1,59}"
          title={t("services.namePattern")}
          placeholder={t("services.namePlaceholder")}
        />
      </label>
      <label style={{ flex: "1 1 220px" }}>
        {t("common.description")}
        <input value={description} onChange={(e) => setDescription(e.target.value)} maxLength={500} />
      </label>
      <label>
        {t("common.environment")}
        <select value={environment} onChange={(e) => setEnvironment(e.target.value as Environment)}>
          {(["PRODUCTION", "STAGING", "DEVELOPMENT"] as const).map((env) => (
            <option key={env} value={env}>
              {t(`env.${env}` as const)}
            </option>
          ))}
        </select>
      </label>
      <button className="primary" type="submit" disabled={create.isPending}>
        {t("services.add")}
      </button>
      {create.isError && <div className="error-box">{create.error.message}</div>}
    </form>
  );
}
