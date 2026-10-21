-- Uptime checks: the worker calls a URL from outside the application, like a visitor would, and the UPTIME rule
-- opens an incident on the check's service after a number of consecutive failures. This catches a site that is
-- down completely, even when the application can no longer send anything itself.

CREATE TABLE uptime_checks (
    id               BIGSERIAL     PRIMARY KEY,
    organization_id  BIGINT        NOT NULL REFERENCES organizations (id),
    service_id       BIGINT        NOT NULL REFERENCES services (id),
    name             VARCHAR(100)  NOT NULL,
    url              VARCHAR(500)  NOT NULL,
    method           VARCHAR(4)    NOT NULL DEFAULT 'GET' CHECK (method IN ('GET', 'HEAD')),
    -- NULL: any status below 400 is a success
    expected_status  INTEGER       CHECK (expected_status BETWEEN 100 AND 599),
    -- the response body must contain this text (GET only); empty: not checked
    keyword          VARCHAR(200)  NOT NULL DEFAULT '',
    interval_seconds INTEGER       NOT NULL DEFAULT 60 CHECK (interval_seconds BETWEEN 30 AND 3600),
    timeout_ms       INTEGER       NOT NULL DEFAULT 5000 CHECK (timeout_ms BETWEEN 500 AND 30000),
    enabled          BOOLEAN       NOT NULL DEFAULT TRUE,
    created_at       TIMESTAMPTZ   NOT NULL DEFAULT now(),
    -- when the worker last ran it (claimed), to find the checks due
    last_run_at      TIMESTAMPTZ
);
CREATE INDEX ix_uptime_checks_due ON uptime_checks (last_run_at) WHERE enabled;
CREATE INDEX ix_uptime_checks_organization ON uptime_checks (organization_id);
CREATE UNIQUE INDEX ux_uptime_checks_name ON uptime_checks (organization_id, name);

CREATE TABLE uptime_results (
    id          BIGSERIAL    PRIMARY KEY,
    check_id    BIGINT       NOT NULL REFERENCES uptime_checks (id) ON DELETE CASCADE,
    ts          TIMESTAMPTZ  NOT NULL,
    ok          BOOLEAN      NOT NULL,
    status_code INTEGER,
    latency_ms  INTEGER,
    error       VARCHAR(300)
);
CREATE INDEX ix_uptime_results_check_ts ON uptime_results (check_id, ts DESC);
CREATE INDEX ix_uptime_results_ts ON uptime_results (ts);

-- The rule: threshold = consecutive failed checks before an incident opens.
ALTER TABLE alert_rules DROP CONSTRAINT alert_rules_type_check;
ALTER TABLE alert_rules ADD CONSTRAINT alert_rules_type_check
    CHECK (type IN ('HIGH_ERROR_RATE', 'HIGH_LATENCY', 'SILENT_SERVICE', 'ANOMALY', 'SLO_BURN', 'UPTIME'));
INSERT INTO alert_rules (organization_id, type, name, threshold, window_seconds, min_requests, severity)
SELECT id, 'UPTIME', 'Site injoignable', 3, 60, 1, 'CRITICAL' FROM organizations;

-- Silences can target the new rule.
ALTER TABLE silences DROP CONSTRAINT IF EXISTS silences_rule_type_check;
ALTER TABLE silences ADD CONSTRAINT silences_rule_type_check
    CHECK (rule_type IN ('HIGH_ERROR_RATE', 'HIGH_LATENCY', 'SILENT_SERVICE', 'ANOMALY', 'SLO_BURN', 'UPTIME'));
