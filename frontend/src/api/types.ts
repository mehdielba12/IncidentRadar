// Shapes of the IncidentRadar API responses (see the Java DTOs in api/).

export type Role = "ADMIN" | "DEVELOPER" | "VIEWER";
export type Environment = "DEVELOPMENT" | "STAGING" | "PRODUCTION";
export type LogLevel = "TRACE" | "DEBUG" | "INFO" | "WARN" | "ERROR";

export interface Organization {
  id: number;
  name: string;
  /** Email domain whose people join this organization at their first SSO sign-in. */
  ssoDomain: string | null;
  /** public status page at /status/{slug} */
  statusPageEnabled: boolean;
  statusPageSlug: string | null;
  createdAt: string;
}

export interface User {
  id: number;
  email: string;
  fullName: string;
  role: Role;
  active: boolean;
  createdAt: string;
}

/** GET /api/auth/me: the signed-in user and their organization. */
export interface Me extends User {
  /** preferred interface language and theme, null to follow the browser */
  locale: "fr" | "en" | null;
  theme: "light" | "dark" | "system" | null;
  organization: Organization;
}

export interface SsoProvider {
  id: string;
  name: string;
}

export interface AuthOptions {
  signupEnabled: boolean;
  ssoProviders: SsoProvider[];
}

export interface SignupForm {
  organizationName: string;
  fullName: string;
  email: string;
  password: string;
}

export interface NotificationSettings {
  webhookUrl: string | null;
  webhookSecretSet: boolean;
  emails: string[];
  /** Slack app signing secret: enables the buttons of the messages posted to Slack */
  slackSigningSecretSet: boolean;
}


export interface Service {
  id: number;
  name: string;
  description: string;
  environment: Environment;
  active: boolean;
  createdAt: string;
}

export interface IngestionKey {
  id: number;
  prefix: string;
  createdAt: string;
  revokedAt: string | null;
}

export interface CreatedKey {
  id: number;
  prefix: string;
  key: string;
  createdAt: string;
}

export interface ServiceOverview {
  serviceId: number;
  name: string;
  environment: Environment;
  active: boolean;
  requestCount: number;
  errorCount: number;
  /** null when there was no request in the period */
  errorRate: number | null;
  p95Ms: number | null;
  lastHeartbeat: string | null;
  openIncidents: number;
}

export interface Overview {
  from: string;
  to: string;
  services: ServiceOverview[];
}

export interface Bucket {
  time: string;
  requests: number;
  errors: number;
  errorRate: number | null;
  p95Ms: number | null;
}

export interface TimeSeries {
  serviceId: number;
  from: string;
  to: string;
  bucketSeconds: number;
  buckets: Bucket[];
}

export interface Deployment {
  id: number;
  serviceId: number;
  serviceName: string;
  timestamp: string;
  version: string;
  description: string;
}

export interface LogEntry {
  id: number;
  serviceId: number;
  serviceName: string;
  eventId: string;
  timestamp: string;
  level: LogLevel;
  message: string;
  requestId: string | null;
  receivedAt: string;
  /** class of the exception the log reports, if sent */
  exceptionType?: string | null;
  /** the error group it belongs to (ERROR logs, once grouped by the worker) */
  errorGroupId?: number | null;
}

export interface LogPage {
  items: LogEntry[];
  page: number;
  size: number;
  total: number;
}

export type RuleType = "HIGH_ERROR_RATE" | "HIGH_LATENCY" | "SILENT_SERVICE" | "ANOMALY" | "SLO_BURN" | "UPTIME" | "CUSTOM";
export type CustomKind =
  | "LOG_PATTERN"
  | "ROUTE_LATENCY"
  | "ROUTE_ERROR_RATE"
  | "NEW_ERROR"
  | "METRIC_BELOW"
  | "METRIC_ABOVE"
  | "METRIC_DROP";
export type Severity = "CRITICAL" | "WARNING";
export type IncidentStatus = "OPEN" | "IN_PROGRESS" | "RESOLVED";

export interface AlertRule {
  id: number;
  type: RuleType;
  name: string;
  /** HIGH_ERROR_RATE: ratio 0..1; HIGH_LATENCY: ms; SILENT_SERVICE: seconds; ANOMALY: standard deviations; SLO_BURN: burn rate; UPTIME: consecutive failures */
  threshold: number;
  windowSeconds: number;
  minRequests: number;
  severity: Severity;
  enabled: boolean;
  /** one step per line */
  runbook: string;
  updatedAt: string;
  /** custom rules only */
  customKind?: CustomKind | null;
  /** custom rules: the service watched, null for all */
  serviceId?: number | null;
  /** LOG_PATTERN: text searched; ROUTE_*: the route; NEW_ERROR: optional text of the error title */
  pattern?: string | null;
  /** LOG_PATTERN: WARN (and ERROR), ERROR, or null for every level */
  logLevel?: "WARN" | "ERROR" | null;
}

export interface Incident {
  id: number;
  title: string;
  status: IncidentStatus;
  severity: Severity;
  serviceId: number;
  serviceName: string;
  ruleType: RuleType;
  ruleName: string;
  ruleId: number;
  firstDetectedAt: string;
  lastDetectedAt: string;
  detectionCount: number;
  /** false once the rule condition is no longer satisfied (the incident stays open until resolved) */
  conditionActive: boolean;
  triggerValues: Record<string, number | string>;
  assigneeId: number | null;
  assigneeName: string | null;
  resolvedAt: string | null;
}

export interface IncidentEvent {
  id: number;
  type: string;
  authorId: number | null;
  authorName: string | null;
  payload: Record<string, unknown>;
  createdAt: string;
}

export interface IncidentDetail {
  incident: Incident;
  events: IncidentEvent[];
}

export interface Assignee {
  id: number;
  fullName: string;
  role: Role;
}

export interface TimelineDeployment {
  deployment: Deployment;
  /** set when the deployment happened up to 30 min before the first detection: a time hint, not a cause */
  minutesBeforeDetection: number | null;
}

export interface Timeline {
  detail: IncidentDetail;
  from: string;
  to: string;
  metrics: TimeSeries;
  deployments: TimelineDeployment[];
  logs: LogEntry[];
  logsTruncated: boolean;
}

export interface AiStatus {
  enabled: boolean;
  model: string | null;
}

export interface AnalysisFact {
  statement: string;
  evidence: string[];
}

export interface AnalysisHypothesis {
  rank: number;
  statement: string;
  confidence: "LOW" | "MEDIUM" | "HIGH";
  evidence: string[];
  checks: string[];
}

export interface AnalysisRecord {
  analysis: {
    summary: string;
    facts: AnalysisFact[];
    hypotheses: AnalysisHypothesis[];
    missingInformation: string[];
    evidenceSufficient: boolean;
  };
  model: string;
  removedReferences: number;
  generatedAt: string;
}

export interface RelatedIncident {
  id: number;
  title: string;
  ruleType: RuleType;
  status: IncidentStatus;
  serviceName: string;
  firstDetectedAt: string;
  sameService: boolean;
  sharedRequests: number;
  /** the related incident is probably the cause of this one */
  probableOrigin: boolean;
  /** this incident is probably the cause of the related one */
  probableConsequence: boolean;
}

export interface IncidentGroup {
  incidentIds: number[];
  originId: number | null;
}

/** A call between services, discovered from request ids measured by both. */
export interface TopologyEdge {
  callerId: number;
  calleeId: number;
  calls: number;
  /** calls the callee answered with a 5xx */
  failedCalls: number;
}

export interface ServiceMinute {
  serviceId: number;
  requests: number;
  errors: number;
  errorRate: number | null;
  p95Ms: number | null;
  heartbeats: number;
}

export interface Replay {
  incidentId: number;
  from: string;
  to: string;
  services: { id: number; name: string }[];
  edges: TopologyEdge[];
  frames: { time: string; services: ServiceMinute[] }[];
  incidents: {
    id: number;
    serviceId: number;
    title: string;
    ruleType: RuleType;
    severity: Severity;
    firstDetectedAt: string;
    resolvedAt: string | null;
  }[];
  deployments: { serviceId: number; version: string; time: string }[];
}

export type DemoScenario = "ERRORS" | "LATENCY" | "SUBTLE";

export interface DemoRun {
  scenario: DemoScenario;
  startedAt: string;
  endsAt: string;
}

/** Public demo (DEMO_MODE): the failure in progress and when the next one may start. */
export interface DemoStatus {
  enabled: boolean;
  current: DemoRun | null;
  nextAvailableAt: string | null;
  runsLastDay: number;
}

export interface ServiceImpact {
  serviceId: number;
  serviceName: string;
  incidentService: boolean;
  requests: number;
  failedRequests: number;
  errorRate: number | null;
  worstMinuteP95Ms: number | null;
}

/** What an incident cost, measured from one rule window before its first detection to its end. */
export interface Impact {
  start: string;
  end: string;
  durationSeconds: number;
  ongoing: boolean;
  services: ServiceImpact[];
}

/** Availability objective of a service and its error budget over the window (per-minute rollups). */
export interface SloStatus {
  serviceId: number;
  serviceName: string;
  /** null when the service has no objective */
  objective: number | null;
  windowDays: number;
  requests: number;
  errors: number;
  availability: number | null;
  /** 1 = untouched, 0 = objective exactly met, negative = objective missed */
  budgetRemaining: number | null;
  /** 1 = the budget lasts exactly the window */
  burnRateLastHour: number | null;
}

export interface BudgetPoint {
  time: string;
  budgetRemaining: number | null;
}

/** GET /api/metrics/sparklines: one short series per active service. */
export interface Sparkline {
  serviceId: number;
  requests: number[];
  errorRates: (number | null)[];
}

export type InvitationStatus = "PENDING" | "ACCEPTED" | "REVOKED" | "EXPIRED";

export interface Invitation {
  id: number;
  email: string;
  role: Role;
  createdAt: string;
  expiresAt: string;
  invitedBy: string;
  status: InvitationStatus;
}

export interface CreatedInvitation {
  invitation: Invitation;
  /** shown once: the secret is not stored */
  link: string;
  emailed: boolean;
}

export interface InvitationPreview {
  organizationName: string;
  email: string;
  role: Role;
  expiresAt: string;
}

/** A change pushed by GET /api/events. */
export interface LiveIncidentEvent {
  id: number;
  organizationId: number;
  status: IncidentStatus;
  severity: Severity;
  opened: boolean;
}

/** GET /api/incidents/stats */
export interface IncidentStats {
  days: number;
  opened: number;
  resolved: number;
  stillOpen: number;
  mttaSeconds: number | null;
  mttrSeconds: number | null;
  perDay: { day: string; critical: number; warning: number }[];
  byService: { serviceId: number; serviceName: string; incidents: number }[];
  byRule: { ruleType: RuleType; incidents: number }[];
}

/** GET /api/logs/histogram */
export interface LogHistogram {
  bucketSeconds: number;
  buckets: { time: string; error: number; warn: number; info: number; debug: number; trace: number }[];
}

export type SilenceState = "ACTIVE" | "SCHEDULED" | "ENDED" | "CANCELLED";

/** A maintenance window: no incident opens for the services and rules it covers. */
export interface Silence {
  id: number;
  /** null: every service */
  serviceId: number | null;
  serviceName: string | null;
  /** null: every rule */
  ruleType: RuleType | null;
  startsAt: string;
  endsAt: string;
  reason: string;
  createdBy: string;
  cancelledAt: string | null;
  state: SilenceState;
}

export interface OnCallMember {
  userId: number;
  fullName: string;
  email: string;
}

export interface OnCallShift {
  userId: number;
  fullName: string;
  from: string;
  to: string;
}

/** GET /api/oncall */
export interface OnCall {
  rotationDays: number;
  anchor: string;
  escalationEnabled: boolean;
  escalationMinutes: number;
  members: OnCallMember[];
  current: OnCallShift | null;
  upcoming: OnCallShift[];
}

export type PublicStatus = "OPERATIONAL" | "DEGRADED" | "OUTAGE" | "MAINTENANCE";

/** GET /api/status/{slug}: the public status page (no metrics, no logs, no people). */
export interface StatusPage {
  organizationName: string;
  status: PublicStatus;
  generatedAt: string;
  services: { name: string; status: PublicStatus; availability: number | null; days: { day: string; availability: number | null }[] }[];
  incidents: {
    serviceName: string;
    ruleType: RuleType;
    severity: Severity;
    status: IncidentStatus;
    startedAt: string;
    resolvedAt: string | null;
    /** published from the war room, newest first */
    updates: { status: PublicUpdateStatus; message: string; at: string }[];
  }[];
}

export interface TraceSummary {
  requestId: string;
  startedAt: string;
  durationMs: number;
  spans: number;
  services: string[];
  rootService: string;
  rootRoute: string;
  errors: number;
}

export interface Span {
  id: number;
  /** the enclosing span, null for the root(s) */
  parentId: number | null;
  depth: number;
  serviceId: number;
  serviceName: string;
  route: string;
  status: number;
  startOffsetMs: number;
  durationMs: number;
}

export interface Trace {
  requestId: string;
  startedAt: string;
  durationMs: number;
  spans: Span[];
  logs: LogEntry[];
}

export type UptimeState = "UP" | "DOWN" | "PENDING" | "PAUSED";

export interface UptimePoint {
  time: string;
  ok: boolean;
  statusCode: number | null;
  latencyMs: number | null;
  error: string | null;
}

/** An URL called by the worker from outside, like a visitor. */
export interface UptimeCheck {
  id: number;
  serviceId: number;
  serviceName: string;
  name: string;
  url: string;
  method: "GET" | "HEAD";
  /** null: any status below 400 */
  expectedStatus: number | null;
  keyword: string;
  intervalSeconds: number;
  timeoutMs: number;
  enabled: boolean;
  createdAt: string;
  state: UptimeState;
  last: UptimePoint | null;
  availability24h: number | null;
  availability7d: number | null;
  averageLatency24h: number | null;
  downSince: string | null;
  /** last results, oldest first */
  recent: UptimePoint[];
}

export interface UptimeHistory {
  hours: number;
  bucketMinutes: number;
  buckets: { time: string; checks: number; failures: number; averageLatencyMs: number | null; maxLatencyMs: number | null }[];
  failures: UptimePoint[];
}

export type ErrorStatus = "UNRESOLVED" | "RESOLVED" | "IGNORED";

/** ERROR logs that are the same problem, grouped by the worker. */
export interface ErrorGroup {
  id: number;
  serviceId: number;
  serviceName: string;
  title: string;
  exceptionType: string | null;
  /** application frame the error comes from */
  culprit: string | null;
  status: ErrorStatus;
  occurrences: number;
  firstSeen: string;
  lastSeen: string;
  firstVersion: string | null;
  lastVersion: string | null;
  regressedAt: string | null;
  resolvedAt: string | null;
  /** occurrences per hour, last 24 hours, oldest first */
  lastDay: number[];
}

export interface ErrorDetail {
  group: ErrorGroup;
  sampleMessage: string;
  stackTrace: string | null;
  perHour: { time: string; count: number }[];
  occurrences: { logId: number; time: string; message: string; requestId: string | null }[];
  occurrences24h: number;
  occurrences7d: number;
}

/** The figures of one week (Monday to Sunday, UTC). */
export interface WeeklyReport {
  weekStart: string;
  weekEnd: string;
  organizationName: string;
  incidents: ReportIncidents;
  previous: ReportIncidents;
  perDay: { day: string; critical: number; warning: number }[];
  topServices: { name: string; count: number }[];
  byRule: { name: string; count: number }[];
  longest: { id: number; title: string; service: string; durationSeconds: number; resolved: boolean }[];
  slos: { service: string; objective: number; availability: number | null; budgetRemaining: number | null }[];
  uptime: { name: string; service: string; availability: number | null; failures: number }[];
  errors: {
    newGroups: number;
    regressions: number;
    occurrences: number;
    top: { id: number; title: string; service: string; occurrences: number; isNew: boolean }[];
  };
  traffic: { requests: number; errorRate: number | null };
  deployments: number;
}

export interface ReportIncidents {
  opened: number;
  critical: number;
  resolved: number;
  stillOpen: number;
  mttaSeconds: number | null;
  mttrSeconds: number | null;
}

export interface StoredReport {
  weekStart: string;
  /** null for a preview (not stored) */
  generatedAt: string | null;
  sentAt: string | null;
  recipients: string;
  summary: string;
  /** the model that wrote the summary, null without AI */
  summaryModel: string | null;
  data: WeeklyReport;
  preview: boolean;
}

export interface ReportList {
  enabled: boolean;
  /** the last complete week */
  lastWeek: string;
  reports: StoredReport[];
}

export type PublicUpdateStatus = "INVESTIGATING" | "IDENTIFIED" | "MONITORING" | "RESOLVED";

/** GET /api/incidents/{id}/war-room */
export interface WarRoom {
  commander: { id: number; name: string } | null;
  comms: { id: number; name: string } | null;
  participants: { id: number; name: string }[];
  messages: { id: number; authorId: number; authorName: string; text: string; createdAt: string }[];
  /** newest first */
  updates: { id: number; status: PublicUpdateStatus; message: string; authorName: string; createdAt: string }[];
}

/** A business metric sent by an application ({type: "metric", name, value}). */
export interface BusinessMetric {
  serviceId: number;
  serviceName: string;
  name: string;
  label: string;
  unit: string;
  /** SUM for counters (orders), AVG for gauges (cart value) */
  aggregation: "SUM" | "AVG";
  lastHour: number | null;
  sameHourBefore: number | null;
  lastSeen: string;
  /** last 24 hours, 30-minute buckets, oldest first */
  strip: (number | null)[];
}

export interface MetricSeries {
  metric: BusinessMetric;
  hours: number;
  bucketMinutes: number;
  /** the previous series is the same metric this many hours earlier */
  previousOffsetHours: number;
  points: { time: string; value: number | null; previous: number | null }[];
}

/** One successful change made through the API (no request body is kept). */
export interface AuditEntry {
  id: number;
  at: string;
  actorKind: "USER" | "API_KEY";
  actorId: number | null;
  actorName: string;
  method: string;
  /** route template, e.g. /api/rules/{id} */
  route: string;
  pathVariables: Record<string, string>;
  status: number;
  address: string | null;
}

export interface AuditPage {
  items: AuditEntry[];
  total: number;
  page: number;
  size: number;
  actors: { kind: "USER" | "API_KEY"; id: number | null; name: string }[];
}

/** An API key for scripts and CI; its secret is never returned after creation. */
export interface ApiKey {
  id: number;
  name: string;
  prefix: string;
  scope: "READ" | "WRITE";
  createdBy: string;
  createdAt: string;
  expiresAt: string | null;
  lastUsedAt: string | null;
  revokedAt: string | null;
}

export interface CreatedApiKey {
  apiKey: ApiKey;
  /** shown once */
  key: string;
}

export type WidgetType = "SERVICE_CHART" | "BUSINESS_METRIC" | "INCIDENTS" | "UPTIME" | "SLO" | "NOTE";
export type ServiceMetric = "requests" | "errorRate" | "p95";

/** One block of a custom dashboard; it only says what to show, its data comes from the usual endpoints. */
export interface DashboardWidget {
  id: string;
  type: WidgetType;
  title: string | null;
  serviceId: number | null;
  /** requests, errorRate or p95 for SERVICE_CHART; the metric name for BUSINESS_METRIC */
  metric: string | null;
  /** Markdown of a NOTE */
  text: string | null;
  /** in thirds of the row */
  width: 1 | 2 | 3;
}

export interface DashboardSummary {
  id: number;
  name: string;
  widgetCount: number;
  createdBy: string | null;
  updatedAt: string;
}

export interface CustomDashboard {
  id: number;
  name: string;
  widgets: DashboardWidget[];
  createdBy: string | null;
  createdAt: string;
  updatedAt: string;
}
