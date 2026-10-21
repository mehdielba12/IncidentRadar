-- Custom rules: besides its six built-in rules, an organization adds its own, of four kinds:
--   LOG_PATTERN      at least `threshold` logs containing `pattern` (optionally WARN or ERROR only) over the window
--   ROUTE_LATENCY    p95 of the route `pattern` above `threshold` ms, with at least `min_requests` requests
--   ROUTE_ERROR_RATE share of 5xx of the route `pattern` above `threshold` (0..1), with enough requests
--   NEW_ERROR        an error group first seen (or regressed) over the window, seen at least `threshold` times
-- A custom rule may target one service (`service_id`) or all of them. They are rows of alert_rules (type CUSTOM),
-- so incidents, silences, notifications, on-call and runbooks work for them unchanged.

ALTER TABLE alert_rules ADD COLUMN custom_kind VARCHAR(20)
    CHECK (custom_kind IN ('LOG_PATTERN', 'ROUTE_LATENCY', 'ROUTE_ERROR_RATE', 'NEW_ERROR'));
-- No foreign key: the target is checked by the API, and test fixtures truncate services.
ALTER TABLE alert_rules ADD COLUMN service_id BIGINT;
ALTER TABLE alert_rules ADD COLUMN pattern VARCHAR(200) NOT NULL DEFAULT '';
ALTER TABLE alert_rules ADD COLUMN log_level VARCHAR(5) CHECK (log_level IN ('WARN', 'ERROR'));
-- A deleted rule that opened incidents is archived (they keep pointing at it).
ALTER TABLE alert_rules ADD COLUMN archived BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE alert_rules DROP CONSTRAINT alert_rules_type_check;
ALTER TABLE alert_rules ADD CONSTRAINT alert_rules_type_check
    CHECK (type IN ('HIGH_ERROR_RATE', 'HIGH_LATENCY', 'SILENT_SERVICE', 'ANOMALY', 'SLO_BURN', 'UPTIME', 'CUSTOM'));
ALTER TABLE alert_rules ADD CONSTRAINT alert_rules_custom_type_check CHECK ((type = 'CUSTOM') = (custom_kind IS NOT NULL));

-- One built-in rule of each type per organization; custom rules are many, with distinct names.
DROP INDEX ux_alert_rules_organization_type;
CREATE UNIQUE INDEX ux_alert_rules_organization_type ON alert_rules (organization_id, type) WHERE type <> 'CUSTOM';
CREATE UNIQUE INDEX ux_alert_rules_custom_name ON alert_rules (organization_id, lower(name)) WHERE type = 'CUSTOM' AND NOT archived;

ALTER TABLE silences DROP CONSTRAINT silences_rule_type_check;
ALTER TABLE silences ADD CONSTRAINT silences_rule_type_check
    CHECK (rule_type IN ('HIGH_ERROR_RATE', 'HIGH_LATENCY', 'SILENT_SERVICE', 'ANOMALY', 'SLO_BURN', 'UPTIME', 'CUSTOM'));

-- NEW_ERROR reads recently created or regressed groups.
CREATE INDEX ix_error_groups_first_seen ON error_groups (first_seen DESC);
