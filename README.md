# IncidentRadar

[![CI](https://github.com/mehdielba12/IncidentRadar/actions/workflows/ci.yml/badge.svg)](https://github.com/mehdielba12/IncidentRadar/actions/workflows/ci.yml) [![Security](https://github.com/mehdielba12/IncidentRadar/actions/workflows/security.yml/badge.svg)](https://github.com/mehdielba12/IncidentRadar/actions/workflows/security.yml)
![Java 21](https://img.shields.io/badge/Java-21-orange?logo=openjdk) ![Spring Boot 4.1](https://img.shields.io/badge/Spring%20Boot-4.1-6DB33F?logo=springboot&logoColor=white) ![PostgreSQL 17](https://img.shields.io/badge/PostgreSQL-17-4169E1?logo=postgresql&logoColor=white) ![React 19](https://img.shields.io/badge/React-19-61DAFB?logo=react&logoColor=black) ![TypeScript](https://img.shields.io/badge/TypeScript-5-3178C6?logo=typescript&logoColor=white) ![Helm](https://img.shields.io/badge/Helm-Kubernetes-326CE5?logo=kubernetes&logoColor=white) ![Azure](https://img.shields.io/badge/Azure-Container%20Apps-0078D4?logo=microsoftazure&logoColor=white)

Multi-tenant monitoring and incident diagnosis platform. Applications send their logs and metrics to IncidentRadar (its own Java client, or any OpenTelemetry SDK); it detects anomalies (fixed thresholds, statistical deviations, error budget burn), opens incidents without duplicates, draws the map of the calls between services on its own, points at the service where a failure started, replays its spread minute by minute, and drafts the post-mortem, with an optional AI assistant that cites its evidence.

**Try it:** a public demo mode lets anyone, without an account, break the demo shop for two minutes with one click and watch IncidentRadar detect the failure, colour the service map and open the incidents ([below](#public-demo-mode)).

![Tour of the dashboard](docs/screenshots/tour.gif)

## Highlights

- **Detection:** fixed thresholds, deviations from each service's own baseline, missing heartbeats, uptime checks and error budget burn, with no duplicate incident.
- **Diagnosis:** a service map discovered from request ids, a minute-by-minute replay, grouping of related incidents around their probable origin, traces and error tracking.
- **Response:** on-call rotation and escalation, runbooks, war room, public status page, Slack buttons, and a post-mortem drafted from the data.
- **Platform:** organizations isolated from each other, single sign-on (OpenID Connect), OpenTelemetry ingestion, API keys, audit log, French and English interface.
- **Engineering:** integration tests on a real PostgreSQL, browser tests against the whole stack and on Kubernetes, CodeQL and Trivy in CI, and [measured performance](docs/rapport-de-tests.md).

| **Service map**, discovered from request ids: the failure spreads from catalogue to commandes | **Incident replay**, minute by minute on the map |
|---|---|
| [![Service map](docs/screenshots/map.png)](docs/screenshots/map.png) | [![Replay](docs/screenshots/replay.png)](docs/screenshots/replay.png) |
| **Incident page**: the probable origin is on another service | **Post-mortem** drafted from the data, to print or export as Markdown |
| [![Incident](docs/screenshots/incident.png)](docs/screenshots/incident.png) | [![Post-mortem](docs/screenshots/postmortem.png)](docs/screenshots/postmortem.png) |
| **SLOs**: availability, remaining error budget, burn rate | **Public demo**: a visitor breaks the shop and watches the detection |
| [![SLO](docs/screenshots/slo.png)](docs/screenshots/slo.png) | [![Demo](docs/screenshots/demo.png)](docs/screenshots/demo.png) |
| **Dashboard** per service, with deployments on the charts | **Correlated incidents**, grouped around their origin |
| [![Dashboard](docs/screenshots/dashboard.png)](docs/screenshots/dashboard.png) | [![Incidents](docs/screenshots/incidents.png)](docs/screenshots/incidents.png) |
| **Log search** by service, level, text and request id | **Alert rules**, tunable by an administrator |
| [![Logs](docs/screenshots/logs.png)](docs/screenshots/logs.png) | [![Rules](docs/screenshots/rules.png)](docs/screenshots/rules.png) |

## Architecture

![Component diagram](docs/architecture/build/composants.svg)

```
Demo apps (Catalogue, Commandes)                         React dashboard
  + client-spring ──HTTPS, X-Ingestion-Key──▶  API  ◀──── (nginx, /api proxy)
                                               │
                                          PostgreSQL ◀── Worker (alert rules every 10 s, notifications, retention)
```

| Module | Role |
|--------|------|
| `common` | JPA entities, repositories and Flyway migrations shared by the API and the worker |
| `api` | Ingestion API, dashboard queries, accounts and services administration |
| `worker` | Separate process: evaluates the alert rules every 10 s and opens incidents; delivers notifications; rolls requests up per minute (kept 35 days); purges raw data older than 7 days |
| `client` | Dependency-free Java client: bounded buffer, batches, retries with backoff, counted losses |
| `client-spring` | Spring Boot auto-configuration: measures every request with its request id, forwards WARN/ERROR logs, sends heartbeats and a deployment event — with no code in the application |
| `demo/catalogue`, `demo/commandes` | Demo shop monitored by IncidentRadar, with failure injection |
| `frontend` | React + TypeScript dashboard |

**Stack:** Java 21, Spring Boot 4.1, PostgreSQL 17, Flyway, React 19 + TypeScript, TanStack Query, Recharts, React Flow, Anthropic Java SDK (Claude), JUnit 5 + Testcontainers, Vitest, Playwright, k6, Prometheus + Grafana, Docker Compose, Helm (Kubernetes), GitHub Actions (CodeQL, Trivy), Azure (Bicep).

Full design: [dossier d'architecture (PDF)](docs/IncidentRadar_Architecture.pdf).

## Run the demo

Requirements: Docker Desktop.

```bash
cp .env.example .env      # then replace the secrets and keys in .env
docker compose up -d --build
```

| Service | URL |
|---------|-----|
| Dashboard | http://localhost:3000 (log in with `BOOTSTRAP_ADMIN_EMAIL` / `BOOTSTRAP_ADMIN_PASSWORD`) |
| API | http://localhost:8080 |
| Catalogue demo | http://localhost:8081/api/products |
| Commandes demo | http://localhost:8082 (generates traffic on both services) |
| API documentation | http://localhost:3000/api/docs (Swagger UI) |
| PostgreSQL | `localhost:5433` |

Platform metrics (optional): `docker compose --profile observability up -d` adds Prometheus (http://localhost:9095) and a provisioned Grafana dashboard (http://localhost:3001). The actuator endpoints run on internal ports that are not published.

Notifications (optional): set `NOTIFY_WEBHOOK_URL` (Slack/Teams incoming webhook or any JSON endpoint, signed with `NOTIFY_WEBHOOK_SECRET`) and/or `NOTIFY_EMAIL_TO` + `SMTP_HOST` in `.env`. To see emails locally: `SMTP_HOST=mailpit`, then `docker compose --profile mail up -d` and open http://localhost:8025.

### Simulate an outage

```bash
scripts/demo.sh                  # guided demo for the video, step by step (docs/scenario-video.md)
scripts/scenario-panne.sh        # 3 outages in turn, prints how long each detection took
scripts/test-redemarrage.sh      # accepted data survives a restart (acceptance criterion 09)
scripts/purge-e2e.sh             # shows (then with --yes removes) what the end-to-end tests left in the stack
loadtest/run.sh nominal 10 5 10m # 50 events/s for 10 minutes (k6 in Docker)
```

Or by hand:

```bash
# 30 % of catalogue requests fail and every request takes 1.2 s longer
curl -X PUT localhost:8081/admin/chaos -H "Content-Type: application/json"      -d '{"errorRate": 0.3, "extraLatencyMs": 1200}'
curl -X DELETE localhost:8081/admin/chaos   # back to normal
docker compose stop catalogue               # lose the heartbeat signal
```

An incident opens, a notification appears (when catalogue fails, commandes fails too: both incidents are grouped and catalogue is shown as the probable origin), and the incident page gathers the evidence: the deployment that preceded the anomaly (shown as a time hint, not a cause), the metrics around the first detection, the error logs (whose request id links the two services), and the history of actions. Measured results are in the [test report](docs/rapport-de-tests.md).

## Organizations (multi-tenancy)

Anyone can create an organization from the login page (**Créer une organisation**); its first user is its administrator, who then adds colleagues (`SIGNUP_ENABLED=false` keeps a single-team instance). Every user, service and alert rule belongs to one organization, and nothing of another organization is visible:

- **Filtered at the source.** Every query carries the caller's organization; an id belonging to another organization answers 404, exactly like an id that does not exist (no way to probe). Cross-service features stay inside the organization: correlation, the service map and the replay only link services of the same organization, even if two tenants send the same request ids.
- **Per-organization settings.** Each organization tunes its own copy of the alert rules and sets its own notification webhook and recipients. A tenant's webhook may not target a private address (SSRF protection: loopback, private ranges, cloud metadata), checked before every delivery; the platform's own environment settings still serve the default organization.
- **Tested as an attacker would.** `TenantIsolationTest` signs up a second organization and checks every list and every endpoint taking an id (incidents, timeline, replay, impact, logs, metrics, keys, rules, users, SLOs) against the first one's data; the worker test checks that each organization's rules only see its own services.

Existing data moves to a default organization on upgrade (migration V11); the bootstrap administrator and the demo live there.

## Single sign-on (OpenID Connect)

Google (`OIDC_GOOGLE_CLIENT_ID` / `_SECRET`) and any OpenID Connect provider (`OIDC_ISSUER_URI`, `OIDC_CLIENT_ID`, `OIDC_CLIENT_SECRET`: Keycloak, Okta, Auth0, Entra ID single tenant) appear as buttons on the login page once configured. Callback URL to register: `<PUBLIC_URL>/api/auth/oidc/callback/<google|oidc>`.

- Authorization code flow with **PKCE**, state and nonce; the pending request lives in an **encrypted, authenticated cookie** (AES-GCM), so the API stays stateless and any instance handles the callback. The ID token's signature, issuer, audience and nonce are checked by Spring Security.
- **Accounts:** a linked identity signs in by the provider's subject id. Otherwise the provider must vouch for the email (`email_verified`, or `OIDC_TRUST_EMAIL=true` for an identity provider you run): an existing account with that email is linked (its password stops working, so whoever registered the address without owning it keeps no access); people of a domain claimed by an organization join it as readers; anyone else gets a new organization if sign-up is open.
- **Claiming a domain** requires an administrator who signed in with SSO with an address of that domain; public mailbox domains (gmail.com, outlook.com…) cannot be claimed, and a domain belongs to one organization.

## OpenTelemetry (OTLP)

Point any OpenTelemetry SDK or Collector at IncidentRadar, no IncidentRadar library needed:

```bash
OTEL_SERVICE_NAME=checkout
OTEL_EXPORTER_OTLP_ENDPOINT=https://radar.example.com/api/ingest/otlp
OTEL_EXPORTER_OTLP_PROTOCOL=http/protobuf
OTEL_EXPORTER_OTLP_HEADERS=X-Ingestion-Key=ir_...
OTEL_METRICS_EXPORTER=none
```

OTLP/HTTP in protobuf or JSON, gzip accepted. **Server spans** become requests (route from `http.route`, status, duration) and their **trace id becomes the request id**, so the service map and cross-service correlation work out of the box; **logs** keep their level, body and trace id (DEBUG and TRACE are left out by default, `incidentradar.ingest.otlp-min-log-level`). Every export counts as a heartbeat, and a new `service.version` is recorded as a deployment. Exports retried by the SDK are stored once (event ids derived from trace and span ids). Answers follow the specification, with rejected records in a partial success; metrics are acknowledged but not stored (request metrics come from server spans). The dashboard's onboarding shows these variables with the new key filled in.

## Interface

French or English (detected from the browser, switchable at any time; every text, number and date format follows), light or dark theme, a **command palette** (Ctrl+K / ⌘K) to jump to any page, service or open incident, live relative times and a "live" indicator that turns red when the API stops answering, loading skeletons, confirmations as toasts, and a guided first run for new organizations that switches to the dashboard by itself when the first data arrives. The dictionaries are typed: a key missing in one language does not compile, and a unit test checks that both languages have the same placeholders.

- **Real time.** Incident changes are pushed to the browsers of their organization (Server-Sent Events, `/api/events`): PostgreSQL triggers announce every change with `pg_notify`, whichever process made it, and each API instance listens and pushes to its own browsers. Polling stays as a slower safety net, faster while the stream is down; desktop notifications and a sound announce new incidents, if the user turns them on.
- **Charts where they help.** Dashboard: KPIs, a traffic sparkline on each service card, and charts that share their cursor and zoom by dragging across them. Incidents: opened per day by severity, median time to take charge (MTTA) and to resolve (MTTR), most affected services (click to filter) and the split by rule. Logs: volume per minute stacked by level above the results (drag to narrow the search). Rules: incidents each one opened in 30 days. SLOs: the remaining budget's trend on each card.
- **Investigation.** The incident page is split into tabs (overview, timeline, replay, AI analysis) kept in the URL; a cited piece of evidence opens the timeline on it.
- **Logs and lists.** Sort by column, saved filter views, CSV export (formula injection neutralised), JSON messages pretty-printed, the logs around a line and those of the same request, page sizes up to 200.
- **Accounts.** Profile page (name, language and theme saved to the account, password change ending the other sessions), invitations by link or email (7 days, single use, only a hash stored).
- **Keyboard.** `g` then `d`/`i`/`m`/`s`/`l`/`e`/`t`/`u`/`b`/`r`/`a`/`o`/`p` to navigate, `/` to search, `?` for the list.
- **Accessibility and weight.** An axe-core audit runs in the E2E suite on every page in both themes (WCAG 2.1 AA, no serious violation); the application shell is 35 kB, libraries and charts load separately.

## Detection rules

The worker evaluates every enabled rule every 10 seconds, per service. Thresholds, windows and severities are tunable in **Règles d'alerte**.

| Rule | Opens an incident when | Default |
|------|------------------------|---------|
| High 5xx rate | the share of 5xx responses exceeds the threshold over the window, with a minimum number of requests | 5 % over 2 min, ≥ 20 requests, critical |
| High latency | the p95 latency exceeds the threshold over the window | 1 000 ms over 2 min, ≥ 20 requests, warning |
| Silent service | no heartbeat for longer than the threshold | 60 s, critical |
| Unusual behaviour (statistical) | the last minutes deviate from the service's own baseline (previous 60 min): p95 latency more than *z* standard deviations above it and 1.5× its mean, or traffic more than *z* standard deviations below it and halved | z = 3 over 2 min, warning |
| Error budget burning too fast | for a service with an SLO: its error rate, divided by the budget (1 − objective), exceeds the threshold over the window **and** over its last twelfth | × 14.4 over 1 h and 5 min, ≥ 100 requests, critical |

The statistical rule needs no threshold per service: it learns what is normal for each one, stays silent until it has 20 minutes of history with traffic, and floors the standard deviation (10 % of the mean) so a very steady service does not alert on noise. It catches a latency rise from 50 to 300 ms that the fixed 1 000 ms threshold misses, and a traffic collapse that no error rate shows.

### Service map and incident replay

Nobody declares which service calls which. client-spring reuses the incoming `X-Request-Id` and sends it with every measured request; when two services measured the same id, one called the other, and the caller is the one whose request started first and lasted longer (it encloses the call). The **Carte des services** page draws these calls with React Flow, colours each service by health, and turns a call red when both ends are in trouble. On an incident page, **Replay de la panne** plays every minute from 15 minutes before the first detection to 15 minutes after the last one (×1, ×4, ×10), with deployments and incident openings as captions, and states the order in which services got into trouble (within the same minute, a called service comes before its caller).

### SLOs and error budgets

An administrator gives a service an availability objective (99.5 % over 28 days, say). The SLO page shows the availability over the window, the remaining error budget (`1 − error rate / (1 − objective)`: 100 % untouched, 0 % objective exactly met, negative once missed), what it means in requests ("8 failures out of 20 allowed"), the burn rate of the last hour and when the budget runs out at that pace, with the budget curve over the window. Raw events are kept 7 days, so the worker rolls requests up per service and minute (idempotent upserts recomputing the last 10 minutes for late events, catching up after a stop) and keeps the rollups 35 days. The burn-rate rule follows the Google SRE workbook's multi-window alert.

### Post-mortem

Each incident has a **Post-mortem** page drafted from its data: summary, key figures (time to take charge, to resolve), impact per service (requests, failures, worst p95, for the incident's service and the correlated ones, measured from one rule window before the first detection), chronology, leads on the cause each labelled with its source (correlation, time hint, AI analysis), resolution note, and follow-ups, the root cause being left to the team. It prints to PDF and exports as Markdown.

### Cross-service correlation

The request id travels between services (client-spring propagates `X-Request-Id`). When incidents on different services overlap in time (±5 min) and at least 3 failed requests appear in the error logs of both, they are linked; the service that logged those requests' errors first is the **probable origin**, the others are probable consequences. The incident list groups linked open incidents under their origin, the incident page shows the related incidents, and the AI assistant receives them as evidence (`I78`). It is presented as a hint drawn from shared requests, not as a proven cause.

## Operations: silences, on call, traces, runbooks, status page, Slack

- **Silences (maintenance windows).** A silence covers one service or all, one rule or all, now or later (5 min to 30 days). While it is active the worker opens no incident it covers; ending it early is one click. The database clock decides when a silence starts and ends, for the API and the worker alike.
- **On call and escalation.** An ordered rotation of developers and administrators, with shifts of 1 to 28 days from a chosen start. When an incident opens, the person on call is paged by email (and the webhook). If nobody takes it in charge, the next person is paged after the chosen delay, then every administrator; assigning, taking or resolving the incident stops the escalation. Each page is a line of the incident's history and goes through the notification outbox (at-least-once, retried).
- **Traces.** Request metrics carrying the same request id (client-spring propagates `X-Request-Id`, OTLP spans carry their trace id) are drawn as a waterfall: one bar per measured call on a common time axis, nested under the shortest enclosing call of another service, failed calls hatched, with the request's logs below. The list shows the slowest or latest traces of a period, optionally failed only or above a duration.
- **Runbooks.** Each rule has a procedure, one step per line. On every incident of that rule it becomes a checklist the team ticks together; each tick is recorded in the history with its author.
- **Public status page.** An administrator publishes `/status/{address}`: overall state, each active service's state (a service under a silence of every rule shows *Maintenance*, not an outage) and 30-day daily availability, incidents of the last 14 days. No sign-in, nothing else exposed (no metrics, no logs, no names), rate limited and cached 30 s.
- **Slack buttons.** With the Slack app's signing secret set, incident messages sent to a Slack webhook carry **Take** and **Resolve** buttons. Slack's call is accepted only if it is signed (HMAC-SHA256 with that organization's secret, compared in constant time), less than 5 minutes old, and names an incident of that organization (the signature is checked on the raw bytes Slack sent, read before Spring parses the form); the change is recorded with the Slack user's name.

## Uptime, error tracking, custom rules and the assistant

- **Uptime checks.** The worker calls each URL from outside, like a visitor (GET or HEAD, expected status or any status below 400, optional text in the page, timeout, no redirects), every 30 s to 1 h. Checks are claimed with `FOR UPDATE SKIP LOCKED` and run in parallel on virtual threads. The **UPTIME** rule opens an incident on the check's service after N consecutive failures (3 by default), so a site that is completely down is caught even when it can no longer send anything. Private addresses are refused (SSRF) unless `ALLOW_PRIVATE_UPTIME_TARGETS=true` (set in the local Compose demo). The page shows each check's state, availability over 24 h and 7 days, response times and failures.
- **Error tracking.** Logs may carry an exception class and stack trace (HTTP ingestion fields `exceptionType` and `stackTrace`, sent by the Spring client's Logback appender, or OTLP `exception.*` attributes). The worker groups ERROR logs: same exception thrown from the same application frame (library frames are skipped), or same message once ids, numbers, quoted values, emails, IPs and URLs are removed. Each group has its count, first and last time seen, the versions deployed then, and a status (to handle, fixed, ignored); a fixed error seen again becomes a **regression**. The page highlights the application's frames in the stack trace and links each occurrence to its trace and logs.
- **Custom rules.** Besides the built-in rules, administrators write their own, for one service or all: logs containing a text (optionally WARN/ERROR only) at least N times, a route's p95 above a threshold, a route's 5xx rate above a threshold, or a new (or regressed) error. They are rules like the others: incidents, silences, notifications, on-call, escalation and runbooks apply to them. A deleted rule that opened incidents is archived.
- **Assistant.** A chat panel on every page answers questions in plain language ("what happened last night?", "which errors are new?") with Claude, through a tool loop on read-only queries limited to the user's organization: service health, incidents and their history, logs, error groups, uptime checks, deployments. Texts from the monitored applications are redacted and treated as data, never as instructions; the browser keeps the conversation; 20 questions per user per 10 minutes. Needs `ANTHROPIC_API_KEY`, like the incident analysis.

## Business metrics

Applications send numbers about what they do as `metric` events (`{"type": "metric", "name": "orders", "value": 1}`, or `client.metric("orders", 1)` with the Java client; the demo order service sends `orders` and `order_amount`). Each metric is a counter (values add up) or a gauge (values are averaged). The business metrics page shows the last hour against the same hour the day before, and each metric over 24 hours or 7 days with the previous period drawn behind it. Three custom rule kinds watch them: below a threshold, above a threshold, and a **drop against the same window the day before** (e.g. orders −50 %, only when the day before had enough to compare), which catches an outage that raises no error at all. Points are kept 35 days.

## War room and weekly reports

- **War room.** Each incident has a war room tab: a live chat for the people working on it (messages are pushed to every open browser through the event stream, from a PostgreSQL trigger), two roles (incident commander, communications lead), and the updates published on the public status page (investigating, identified, monitoring, resolved). The status page shows those updates under the incident, and its latest one as the incident's state. Roles and public updates are recorded in the incident history.
- **Weekly reports.** Every Monday at 07:00 UTC the API builds last week's report for each organization: incidents (with the week before for comparison), median time to take charge and to resolve, incidents per day, most affected services and rules, longest incidents, service objectives, uptime checks, errors (new, regressions, most frequent), traffic and deployments. The assistant model writes the summary when configured (otherwise a summary is built from the figures). The report is stored once (the first API instance to insert it sends it) and emailed to the notification recipients, or to the administrators. The reports page shows each week, previews the last one, and lets administrators send it now or turn the emails off.

## Custom dashboards

Developers and administrators compose dashboards for the whole organization (`/dashboards`): a service's requests, error rate or p95 latency, a business metric against the day before, open incidents, uptime checks, a service objective and its error budget, or a Markdown note. Each widget is one, two or three columns wide; in edit mode they are reordered by drag and drop (or with the arrow buttons, from the keyboard). A dashboard stores only its layout: every widget reads the usual endpoints, so it never shows more than the reader may see. On a phone the widgets stack in one column.

## Audit log and API keys

- **Audit log.** Every successful change (a POST, PUT, PATCH or DELETE answered below 400) is recorded: who (a user, or an API key and its name), what (the route and its path variables, never the request body), when, and from which address. Sign-in, ingestion and chat messages are left out. Administrators filter it by person, resource and period and export it as CSV. Entries are kept one year.
- **API keys.** Administrators create keys for scripts and CI (`Authorization: Bearer irk_…`), e.g. to schedule a silence before each deployment. A key is shown once and stored as a SHA-256 hash; it acts as its creator with read (viewer) or read-write (developer) rights, never administration, and stops working when it is revoked, expires, or its creator is deactivated. Each key may make 120 requests a minute. Every change made with a key is in the audit log under the key's name.

## Public demo mode

For a showcase instance only (`DEMO_MODE=true`, off by default; `demo.publicMode` in the Helm chart, `publicDemo` in the Bicep template). The login page gets **Essayer la démo**: a read-only session on a visitor account with a random password nobody knows. A bar then offers three failures of the demo catalogue: 40 % of errors, +1.5 s of latency, or +250 ms that only the statistical rule notices.

- **One failure at a time, for everyone:** the start locks a row in PostgreSQL, so even two API instances start only one; a 3-minute pause follows each 2-minute failure (429 with `Retry-After`), and each address may start 3 per hour.
- **Nothing left broken:** the demo service stops the failure by itself after 2 minutes, even if the API restarts; incidents of the demo services are resolved automatically 5 minutes after their condition cleared, so the next visitor finds a clean demo.
- **Contained:** the visitor stays a reader (no administration, no action on incidents); the API calls the chaos endpoint at a configured internal address, never one taken from the request; the visitor session needs the `X-Requested-With` header, so another site cannot open one in someone's browser.

## AI incident analysis (optional)

Set `ANTHROPIC_API_KEY` in `.env` and restart the API: the incident page gets an **Analyser l'incident** button. Claude (Opus 5.5, through the official Anthropic Java SDK) reads the incident's evidence and returns a summary, observed facts, ranked hypotheses with checks to run, and the information that is missing. Without a key the button is hidden and everything else works.

How the analysis is kept trustworthy:

- **Evidence only, always cited.** Each deployment, metric bucket, log and history entry gets an id (`D3`, `M…`, `L12`, `E5`); the model must cite them, every cited id is checked to exist (unknown ids are removed and counted), a "fact" without valid evidence is discarded, and each citation links to the item in the timeline.
- **Facts ≠ hypotheses.** Separate sections in the structured output (JSON schema); a deployment before an anomaly is presented as a time correlation; when the evidence is thin the analysis says so.
- **Logs are untrusted data.** They are wrapped in `<log>` elements the text cannot close, and the instructions tell the model never to follow instructions found in them. Secrets and personal data (tokens, passwords, emails, card numbers, ingestion keys) are redacted before anything leaves the platform.
- **No action, no lock-in.** The assistant runs nothing. If the provider fails, declines or times out, the API answers 503, nothing is stored, and the timeline stays fully usable. Server-side fallbacks retry a refused request on another model; one analysis per incident per minute limits cost.

## Monitor your own Spring Boot application

Add the `client-spring` dependency, then:

```yaml
incidentradar:
  url: https://radar.example.com
  ingestion-key: ${INCIDENTRADAR_KEY}   # created in Services → Clés de collecte
  version: 1.4.2
```

Any other Java application can use `IncidentRadarClient` directly:

```java
try (var radar = IncidentRadarClient.builder(url, key).heartbeatInterval(Duration.ofSeconds(15)).build()) {
    radar.request("/api/orders/{id}", 200, 42);
    radar.log("ERROR", "Payment timeout", requestId);
}
```

## Deploy

**Azure.** [`infra/azure/main.bicep`](infra/azure/main.bicep) describes the Azure deployment (Container Apps, PostgreSQL Flexible Server, HTTPS on the frontend only); the manual workflow `Deploy to Azure` builds the images and deploys them. Setup steps: [infra/azure/README.md](infra/azure/README.md).

**Kubernetes (Helm).** The chart [`deploy/helm/incidentradar`](deploy/helm/incidentradar) deploys the API (2 replicas, optional autoscaling), the worker, the frontend (optional Ingress), a PostgreSQL StatefulSet or an external database, and optionally the demo services. The application containers run as non-root users with a read-only root filesystem, no capabilities and the default seccomp profile; every component has health probes; a NetworkPolicy lets only the API and the worker reach PostgreSQL.

```bash
deploy/kind/deploy.sh          # local cluster (kind): build, load the images, install the chart
kubectl port-forward svc/ir-frontend 3000:80   # then http://localhost:3000
deploy/kind/deploy.sh delete   # remove the cluster
```

On a real cluster: `helm install ir deploy/helm/incidentradar -f my-values.yaml` with the image registry, the secrets and either `postgresql.enabled` or `externalDatabase` (see [values.yaml](deploy/helm/incidentradar/values.yaml)).

## Develop

Requirements: JDK 21, Node 24 and Docker (the tests start their own PostgreSQL with Testcontainers).

```bash
./mvnw verify                          # build, test and check the formatting of every Java module
./mvnw spotless:apply                  # format the Java code (palantir-java-format)
docker compose up -d db api            # then, for the UI with hot reload:
cd frontend && npm install && npm run dev   # http://localhost:5173, /api proxied to :8080
npm run lint && npm test               # ESLint and unit tests (Vitest)
E2E_ADMIN_PASSWORD=... npm run e2e     # end-to-end tests (Playwright) against the running stack
```

Code layout: in the API, each feature has its package (`incident`, `uptime`, `dashboard`…) with a controller that only handles HTTP (routes, validation, roles) and a service that holds the rules and the SQL. The worker has one job per concern (rules, uptime, rollups, retention, notifications). In the frontend, `pages/` holds the routes, `components/` the shared pieces, `lib/` the logic without React (unit-tested), `api/types.ts` the API's shapes, `i18n/` the French and English texts, and `styles/` the CSS (theme tokens, application frame, shared components, feature pages).

CI (GitHub Actions) runs the Java tests, the frontend checks, the Playwright suite against the whole stack started from `.env.example` exactly as described above, and the same suite against the Helm chart deployed on a kind cluster. A security workflow runs CodeQL on the Java and TypeScript code and scans each Docker image with Trivy (the build fails on a fixable high or critical vulnerability; findings appear in the repository's Security tab). Dependabot proposes dependency updates weekly.

## API

Interactive documentation: **Swagger UI at `/api/docs`** (OpenAPI description at `/api/docs/openapi.json`). The browser session is an HttpOnly cookie; API clients send `Authorization: Bearer <token>` (a JWT or an `irk_` API key); applications send `X-Ingestion-Key`. User and application credentials are never interchangeable. Errors use the RFC 9457 `application/problem+json` format.

| Method | Path | Access | Description |
|--------|------|--------|-------------|
| `POST` | `/api/auth/login` | public | JWT access token (60 min) |
| `POST` | `/api/auth/signup` | public | New organization and its administrator (5 per hour per address) |
| `GET` | `/api/auth/options` | public | Whether sign-up is open, and the SSO providers |
| `GET` | `/api/auth/oidc/authorize/{provider}` | public | SSO sign-in (redirects to the identity provider) |
| `GET` `PUT` | `/api/organization` | user / admin | The organization; rename it |
| `PUT` | `/api/organization/sso-domain` | admin | Claim or release the organization's email domain for SSO |
| `GET` `PUT` | `/api/organization/notifications` | admin | Webhook and email recipients of the organization |
| `POST` | `/api/ingest/otlp/v1/traces`, `/v1/logs` | ingestion key | OpenTelemetry (OTLP/HTTP, protobuf or JSON) |
| `POST` | `/api/auth/logout` | user | Revokes all of the user's tokens |
| `GET` | `/api/auth/me` | user | Current user |
| `GET` `POST` `PATCH` | `/api/users` | admin | Accounts |
| `GET` | `/api/services` | user | Monitored services |
| `POST` `PATCH` | `/api/services` | admin | Declare, edit, disable a service |
| `GET` `POST` | `/api/services/{id}/keys` | admin | Ingestion keys (the full key is shown once) |
| `POST` | `/api/services/{id}/keys/{keyId}/revoke` | admin | Revoke a key |
| `POST` | `/api/ingest/batch` | ingestion key | Up to 500 events: `log`, `request`, `heartbeat`, `deployment` (requests and logs may carry a `requestId`) |
| `GET` | `/api/metrics/overview` | user | Per service: requests, 5xx rate, p95, last heartbeat |
| `GET` | `/api/metrics/timeseries` | user | Same metrics per time bucket, for charts |
| `GET` | `/api/deployments` | user | Deployments in a period |
| `GET` | `/api/logs`, `/api/logs/{id}` | user | Search by service, level, period, text, request id |
| `GET` | `/api/rules` | user | The five alert rules |
| `PUT` | `/api/rules/{id}` | admin | Tune threshold, window, minimum requests, severity, enabled, runbook |
| `GET` | `/api/incidents`, `/api/incidents/{id}` | user | Incidents (open first) and their history |
| `GET` | `/api/incidents/{id}/timeline` | user | Deployments, metrics, error logs and history around the incident |
| `GET` | `/api/incidents/{id}/related` | user | Incidents sharing failed requests, with the probable origin |
| `GET` | `/api/incidents/groups` | user | Open incidents grouped by correlation, with each group's origin |
| `GET` | `/api/incidents/{id}/replay` | user | Every service minute by minute around the incident, with the calls between them |
| `GET` | `/api/incidents/{id}/impact` | user | Duration and failed requests of the incident and of the correlated services |
| `GET` | `/api/topology` | user | Calls between services discovered from request ids (period up to 24 h) |
| `GET` | `/api/slos` | user | Per service: objective, availability, remaining error budget, burn rate |
| `GET` | `/api/slos/{serviceId}/budget` | user | Remaining budget over the SLO window |
| `PUT` `DELETE` | `/api/slos/{serviceId}` | admin | Set or remove an objective (50 % to 99.999 %, 1 to 30 days) |
| `GET` | `/api/demo` | public | Whether the public demo is on, the failure in progress, the next possible one |
| `POST` | `/api/demo/session` | public (demo mode) | Read-only visitor session |
| `POST` | `/api/demo/failures` | user (demo mode) | Break the demo catalogue for 2 minutes: `ERRORS`, `LATENCY` or `SUBTLE` |
| `GET` | `/api/incidents/open-count` | user | Open and critical incident counts |
| `GET` | `/api/incidents/stats` | user | Per day and severity, MTTA, MTTR, top services and rules (7 to 90 days) |
| `GET` | `/api/logs/histogram` | user | Log volume per time bucket and level |
| `GET` | `/api/metrics/sparklines` | user | Short per-service series for the dashboard cards |
| `GET` | `/api/events` | user | Live incident changes (Server-Sent Events) |
| `PATCH` | `/api/auth/me` | user | Name, language and theme |
| `POST` | `/api/auth/password` | user | Change the password (current one required) |
| `GET` `POST` `DELETE` | `/api/invitations` | admin | Invite by email or link, list, revoke |
| `GET` `POST` | `/api/invitations/accept` | public | Read an invitation, accept it |
| `POST` | `/api/incidents/{id}/assign` | developer, admin | Take or assign an incident (starts work on it) |
| `POST` | `/api/incidents/{id}/comments` | developer, admin | Comment (also after resolution) |
| `POST` | `/api/incidents/{id}/status` | developer, admin | `IN_PROGRESS` or `RESOLVED`, with an optional comment |
| `POST` | `/api/incidents/{id}/analysis` | developer, admin | AI analysis, stored in the incident history (503 if not configured) |
| `GET` | `/api/ai/status` | user | Whether the assistant is configured, and which model |
| `GET` `POST` `DELETE` | `/api/silences` | user / developer, admin | Maintenance windows: list, schedule, end |
| `GET` `PUT` | `/api/oncall` | user / admin | Rotation, current and next shifts, escalation policy |
| `GET` | `/api/traces`, `/api/traces/{requestId}` | user | Slowest or latest traces; one trace as nested spans with its logs |
| `POST` | `/api/incidents/{id}/runbook` | developer, admin | Tick or untick a runbook step |
| `PUT` | `/api/organization/status-page` | admin | Publish or withdraw the public status page |
| `GET` | `/api/status/{slug}` | public | Public status page data |
| `POST` | `/api/integrations/slack/actions` | Slack signature | Take / Resolve buttons of Slack messages |
| `GET` `POST` | `/api/uptime` | user / developer, admin | Uptime checks with state, availability and latest results; add one |
| `GET` `PUT` `DELETE` | `/api/uptime/{id}` | user / developer, admin | One check; change or delete it |
| `GET` | `/api/uptime/{id}/history` | user | Availability and response time per slot (24 h or 7 days), failures |
| `GET` | `/api/errors`, `/api/errors/{id}` | user | Error groups (status, service, search, sort); one with its stack trace and occurrences |
| `POST` | `/api/errors/{id}/status` | developer, admin | Mark an error fixed, ignored or to handle |
| `POST` `PUT` `DELETE` | `/api/rules/custom` | admin | Custom rules (listed with the others by `GET /api/rules`) |
| `POST` | `/api/assistant/chat` | user | Ask the assistant (503 if not configured, 429 over the limit) |
| `GET` | `/api/incidents/{id}/war-room` | user | Chat messages, roles, participants and public updates |
| `POST` | `/api/incidents/{id}/war-room/messages` | developer, admin | Post a message (pushed live as a `war-room` event) |
| `PUT` | `/api/incidents/{id}/war-room/roles` | developer, admin | Incident commander and communications lead |
| `POST` | `/api/incidents/{id}/war-room/status-updates` | developer, admin | Publish an update on the public status page |
| `GET` | `/api/reports`, `/api/reports/{monday}` | user | Weekly reports; a week not stored yet is previewed |
| `POST` | `/api/reports/{monday}/send` | admin | Generate (once) and email a week's report now |
| `PUT` | `/api/reports/settings` | admin | Turn the Monday email on or off |
| `GET` | `/api/business-metrics` | user | Business metrics with their last hour against the day before |
| `GET` | `/api/business-metrics/{serviceId}/{name}` | user | One metric over 24 h or 7 days, with the period before |
| `PUT` | `/api/business-metrics/{serviceId}/{name}` | developer, admin | Display name, unit, counter or gauge |
| `GET` | `/api/audit` | admin | Audit log, filtered by `actor`, `resource`, `from`, `to`, paged |
| `GET` | `/api/api-keys` | admin | The organization's API keys (never their secret) |
| `POST` | `/api/api-keys` | admin | New key (name, `READ` or `WRITE`, optional expiry in days); the key is returned once |
| `DELETE` | `/api/api-keys/{id}` | admin | Revoke a key |
| `GET` | `/api/dashboards`, `/api/dashboards/{id}` | user | Custom dashboards, and one with its widgets |
| `POST`, `PUT` | `/api/dashboards`, `/api/dashboards/{id}` | developer, admin | Create or change a dashboard (name, up to 24 widgets) |
| `DELETE` | `/api/dashboards/{id}` | developer, admin | Delete a dashboard |

## Design notes

- **Idempotent ingestion:** every event carries an id; `(service_id, event_id)` is unique and inserts use `ON CONFLICT DO NOTHING`, so a batch resent after a timeout is stored once.
- **Never a false "healthy":** without requests, rates and percentiles are `null` and the UI shows "données indisponibles". A missing heartbeat is shown as a lost signal, not as a crash.
- **Ingestion keys:** `ir_<prefix>_<256-bit secret>`. Only a SHA-256 hash is stored, compared in constant time; the public prefix is used for lookup. Per-key rate limit (429) and batch size limits (413).
- **Sessions:** short-lived JWTs carrying a per-user `token_version`; logout, deactivation or a role change invalidate existing tokens immediately, and roles are read from the database on each request. In the browser the token lives in an `HttpOnly`, `SameSite=Strict` cookie that page scripts cannot read; state-changing requests made with the cookie also need an `X-Requested-With` header, which another site cannot send (CSRF).
- **Brute force:** 5 failed logins per account then one every 3 minutes, and 20 attempts per minute per client address; checked before the password, and identical for unknown accounts.
- **Shared rate limits:** token buckets in PostgreSQL, refilled and consumed in one atomic upsert, so every API instance enforces the same limits (ingestion per key, login). The API can scale out.
- **Notifications:** transactional outbox: the notification row is written in the same transaction as the incident change, then the worker delivers it (webhook signed with HMAC-SHA256, email) with exponential backoff, claiming rows with `FOR UPDATE SKIP LOCKED`. A crash cannot lose one, a slow receiver never slows detection; delivery is at-least-once.
- **Client:** never blocks or throws in the monitored application; a full buffer or a batch failing after its last retry drops events and counts them. Every outgoing HTTP call has connect and read timeouts.
- **One open incident per service and rule:** a partial unique index `(service_id, rule_id) WHERE status <> 'RESOLVED'` guarantees it in the database, so neither a worker restart nor two concurrent workers can create a duplicate; a PostgreSQL advisory lock also lets only one worker evaluate at a time. Repeated detections update the incident (count, last values) instead of flooding its history; when the condition stops, the incident records it but stays open until someone resolves it, and a problem returning after resolution opens a new incident.
- **Incident history:** every action (assignment, status change, comment) is an event with its author and time; a resolved incident is never reopened. Comment text is stored through bound parameters and `json_build_object`, never concatenated into SQL or JSON.
- **Containers:** the Java images run as uid 10001 and the frontend on nginx-unprivileged (uid 101, port 8080); base packages are upgraded at build time and Trivy blocks images with fixable high or critical vulnerabilities.
- **Measured at full retention:** with 7 days of data (27.9 million requests, 7.6 GB), every read answers in 10 to 520 ms. The measurement found a 72-second service map and a 16-second 7-day dashboard; fixed with time indexes, per-minute call rollups and latency histograms (p95 over long periods from summed histograms, like Prometheus). Details, before/after table and the scripts: [test report](docs/rapport-de-tests.md#performance-avec-7-jours-de-données), [`loadtest/perf`](loadtest/perf).
- **Migrations on a live database:** indexes are built `CONCURRENTLY` (71 s on the 7.6 GB table without stopping ingestion), with a session-level Flyway lock; rollups missing after an upgrade are caught up in 6-hour chunks, each in its own transaction.
- **Routes, not paths:** request metrics use the matched route (`/api/orders/{id}`), which keeps ids out of the data and cardinality low.

## Roadmap

| Step | Deliverable | Status |
|------|-------------|--------|
| 1. Foundations | Project structure, Docker, database, authentication | ✅ |
| 2. Ingestion | Collection API, ingestion keys, Java client, Spring Boot integration, two demo services | ✅ |
| 3. Visualisation | React dashboard, log search, administration pages | ✅ |
| 4. Detection | Worker, alert rules, duplicate prevention, in-app notifications, retention | ✅ |
| 5. Investigation | Assignment, comments, resolution, investigation timeline | ✅ |
| 6. Validation | Failure, restart, load and permission tests; Prometheus + Grafana; Azure deployment template ([guide](infra/azure/README.md)) | ✅ |
| 7. Extension | AI assistant citing its evidence | ✅ |
| Beyond | Notifications (webhook, email), cross-service correlation, statistical anomaly detection, Helm chart tested on kind, CodeQL + Trivy | ✅ |
| Beyond | Service map from request ids, incident replay, SLOs and burn-rate alerts with 35-day rollups, automatic post-mortems, public demo mode | ✅ |
| Beyond | Organizations with sign-up and isolation tests, SSO (OpenID Connect), OpenTelemetry ingestion, French/English interface with dark mode, command palette and onboarding | ✅ |
| Beyond | Silences, on call and escalation, traces, runbooks, public status page, Slack actions, uptime checks, error tracking, custom rules, assistant chat, weekly reports, war room, business metrics | ✅ |
| Beyond | Audit log, API keys for scripts and CI, custom dashboards | ✅ |

Specification: [cahier des charges v1.0](docs/cahier-des-charges-v1.0.pdf), [addendum v1.1](docs/addendum-v1.1.md) (stack) and [addendum v1.2](docs/addendum-v1.2.md) (additions beyond the MVP). Diagram sources: [docs/architecture/diagrams](docs/architecture/diagrams).
