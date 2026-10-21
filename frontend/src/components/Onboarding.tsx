import { useMutation, useQueryClient } from "@tanstack/react-query";
import { useMemo, useState, type FormEvent } from "react";
import { api } from "../api/client";
import type { CreatedKey, Service, ServiceOverview } from "../api/types";
import { useAuth } from "../auth/AuthContext";
import { t } from "../i18n";
import { toast } from "../lib/toast";
import { NavIcon } from "./Icons";

type Tab = "otel" | "spring" | "curl";

/**
 * First steps of a new organization, on the dashboard until a service sends data: declare a service, get its
 * key, copy the configuration for OpenTelemetry, Spring Boot or curl. The dashboard polls meanwhile, so the
 * first data replaces this panel by itself.
 */
export default function Onboarding({ services }: { services: ServiceOverview[] }) {
  const { user } = useAuth();
  const queryClient = useQueryClient();
  const [name, setName] = useState("");
  const [key, setKey] = useState<CreatedKey | null>(null);
  const [tab, setTab] = useState<Tab>("otel");
  const service = services[0];

  const create = useMutation({
    mutationFn: () =>
      api<Service>("/api/services", { method: "POST", body: { name: name.trim(), environment: "PRODUCTION" } }),
    onSuccess: (created) => {
      toast.success(t("services.added", { name: created.name }));
      void queryClient.invalidateQueries({ queryKey: ["overview"] });
      void queryClient.invalidateQueries({ queryKey: ["services"] });
    },
  });
  const generate = useMutation({
    mutationFn: () => api<CreatedKey>(`/api/services/${service!.serviceId}/keys`, { method: "POST" }),
    onSuccess: setKey,
  });

  if (user?.role !== "ADMIN") {
    return <div className="card empty">{t("onboarding.viewerText")}</div>;
  }

  function submit(event: FormEvent) {
    event.preventDefault();
    create.mutate();
  }

  const step = !service ? 1 : !key ? 2 : 3;
  return (
    <section className="card onboarding" aria-labelledby="onboarding-title">
      <div className="onboarding-head">
        <h2 id="onboarding-title">{t("onboarding.title", { org: user.organization.name })}</h2>
        <p className="meta">{t("onboarding.subtitle")}</p>
      </div>
      <ol className="steps">
        <Step index={1} current={step} title={t("onboarding.step1")} text={t("onboarding.step1Text")}>
          {service ? (
            <div className="step-done">
              <code>{service.name}</code>
            </div>
          ) : (
            <form className="toolbar" onSubmit={submit}>
              <label>
                {t("onboarding.serviceName")}
                <input
                  required
                  autoFocus
                  value={name}
                  onChange={(e) => setName(e.target.value)}
                  pattern="[a-z0-9][a-z0-9\-]{1,59}"
                  title={t("services.namePattern")}
                  placeholder={t("services.namePlaceholder")}
                />
              </label>
              <button className="primary" type="submit" disabled={create.isPending}>
                {t("onboarding.create")}
              </button>
              {create.isError && <div className="error-box">{create.error.message}</div>}
            </form>
          )}
        </Step>
        <Step index={2} current={step} title={t("onboarding.step2")} text={t("onboarding.step2Text")}>
          {step === 2 && (
            <button className="primary" onClick={() => generate.mutate()} disabled={generate.isPending}>
              {t("onboarding.generate")}
            </button>
          )}
          {key && <CopyBox value={key.key} />}
          {generate.isError && <div className="error-box">{generate.error.message}</div>}
        </Step>
        <Step index={3} current={step} title={t("onboarding.step3")} text={t("onboarding.step3Text")}>
          {step === 3 && service && key && (
            <>
              <div className="segmented" role="tablist">
                {(["otel", "spring", "curl"] as const).map((id) => (
                  <button key={id} role="tab" aria-selected={tab === id} aria-pressed={tab === id} onClick={() => setTab(id)}>
                    {t(`onboarding.tab.${id}` as const)}
                  </button>
                ))}
              </div>
              <Snippet tab={tab} service={service.name} ingestionKey={key.key} />
              <div className="waiting">
                <span className="live-dot" aria-hidden="true" /> {t("onboarding.waiting", { service: service.name })}
              </div>
            </>
          )}
        </Step>
      </ol>
    </section>
  );
}

function Step(props: { index: number; current: number; title: string; text: string; children?: React.ReactNode }) {
  const state = props.index < props.current ? "done" : props.index === props.current ? "current" : "todo";
  return (
    <li className={`step step-${state}`} aria-current={state === "current" ? "step" : undefined}>
      <span className="step-number" aria-hidden="true">
        {state === "done" ? <NavIcon name="check" size={14} /> : props.index}
      </span>
      <div className="step-body">
        <div className="step-title">{props.title}</div>
        <div className="meta">{props.text}</div>
        {props.children && <div className="step-content">{props.children}</div>}
      </div>
    </li>
  );
}

function Snippet({ tab, service, ingestionKey }: { tab: Tab; service: string; ingestionKey: string }) {
  const origin = window.location.origin;
  const code = useMemo(() => {
    if (tab === "otel") {
      return [
        `OTEL_SERVICE_NAME=${service}`,
        `OTEL_EXPORTER_OTLP_ENDPOINT=${origin}/api/ingest/otlp`,
        `OTEL_EXPORTER_OTLP_PROTOCOL=http/protobuf`,
        `OTEL_EXPORTER_OTLP_HEADERS=X-Ingestion-Key=${ingestionKey}`,
        `OTEL_METRICS_EXPORTER=none`,
      ].join("\n");
    }
    if (tab === "spring") {
      return ["incidentradar:", `  url: ${origin}`, `  ingestion-key: ${ingestionKey}`, "  version: 1.0.0"].join("\n");
    }
    const event = JSON.stringify({
      events: [{ type: "heartbeat", eventId: crypto.randomUUID(), timestamp: new Date().toISOString() }],
    });
    return [
      `curl -X POST ${origin}/api/ingest/batch \\`,
      `  -H "Content-Type: application/json" \\`,
      `  -H "X-Ingestion-Key: ${ingestionKey}" \\`,
      `  -d '${event}'`,
    ].join("\n");
  }, [tab, service, ingestionKey, origin]);
  const hint = tab === "otel" ? t("onboarding.otelHint") : tab === "spring" ? t("onboarding.springHint") : t("onboarding.curlHint");
  return (
    <div className="grid" style={{ gap: 6 }}>
      <div className="meta">{hint}</div>
      <CopyBox value={code} multiline />
    </div>
  );
}

/** A value to copy: a key or a configuration snippet. */
export function CopyBox({ value, multiline = false }: { value: string; multiline?: boolean }) {
  const [copied, setCopied] = useState(false);
  return (
    <div className={`copy-box${multiline ? " multiline" : ""}`}>
      {multiline ? <pre>{value}</pre> : <code>{value}</code>}
      <button
        className="icon-button"
        title={copied ? t("common.copied") : t("common.copy")}
        aria-label={copied ? t("common.copied") : t("common.copy")}
        onClick={() => {
          void navigator.clipboard.writeText(value).then(() => {
            setCopied(true);
            setTimeout(() => setCopied(false), 2000);
          });
        }}
      >
        <NavIcon name={copied ? "check" : "copy"} size={15} />
      </button>
    </div>
  );
}
