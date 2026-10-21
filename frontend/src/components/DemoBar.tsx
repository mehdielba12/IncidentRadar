import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { Link } from "react-router";
import { ApiError, api } from "../api/client";
import type { DemoRun, DemoScenario, DemoStatus } from "../api/types";
import { t } from "../i18n";
import { formatCountdown as countdown } from "../lib/format";
import { useNow } from "../lib/hooks";

const SCENARIOS: DemoScenario[] = ["ERRORS", "LATENCY", "SUBTLE"];

/**
 * Public demo only: lets any visitor break the demo catalogue for two minutes and follow the detection.
 * Hidden when the platform is not in demo mode.
 */
export default function DemoBar() {
  const queryClient = useQueryClient();
  const status = useQuery({
    queryKey: ["demo"],
    queryFn: () => api<DemoStatus>("/api/demo"),
    refetchInterval: 5_000,
  });
  const now = useNow();
  const [message, setMessage] = useState<string | null>(null);
  const start = useMutation({
    mutationFn: (scenario: DemoScenario) => api<DemoRun>("/api/demo/failures", { method: "POST", body: { scenario } }),
    onSuccess: () => setMessage(null),
    onError: (e) => setMessage(e instanceof ApiError && e.status === 429 ? t("demo.busy") : t("demo.down")),
    onSettled: () => void queryClient.invalidateQueries({ queryKey: ["demo"] }),
  });

  const demo = status.data;
  if (!demo?.enabled) return null;

  const current = demo.current && Date.parse(demo.current.endsAt) > now ? demo.current : null;
  const waitSeconds = demo.nextAvailableAt ? (Date.parse(demo.nextAvailableAt) - now) / 1000 : 0;

  return (
    <section className="demo-bar" aria-label={t("demo.aria")}>
      <div className="demo-bar-text">
        <strong>{t("demo.public")}</strong>{" "}
        {current ? (
          <>
            <span data-testid="demo-status">
              {t("demo.running", {
                scenario: t(`demo.${current.scenario}` as const),
                countdown: countdown((Date.parse(current.endsAt) - now) / 1000),
                expected: t(`demo.${current.scenario}.expected` as const),
              })}
            </span>{" "}
            <Link to="/map">{t("nav.map")}</Link> · <Link to="/incidents">{t("nav.incidents")}</Link>
          </>
        ) : waitSeconds > 0 ? (
          <>{t("demo.next", { countdown: countdown(waitSeconds) })}</>
        ) : (
          <>{t("demo.idle")}</>
        )}
        {message && <div className="demo-bar-error">{message}</div>}
      </div>
      {!current && waitSeconds <= 0 && (
        <div className="demo-bar-actions" role="group" aria-label={t("demo.trigger")}>
          {SCENARIOS.map((s) => (
            <button
              key={s}
              disabled={start.isPending}
              onClick={() => start.mutate(s)}
              title={t(`demo.${s}.expected` as const)}
            >
              {t(`demo.${s}` as const)}
            </button>
          ))}
        </div>
      )}
    </section>
  );
}
