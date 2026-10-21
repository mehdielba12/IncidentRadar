-- Requests per service and minute, rolled up by the worker from request_metrics and kept 35 days,
-- while raw events are kept 7: long periods (SLOs over 28 days, monthly charts) stay cheap to query.
CREATE TABLE request_minutes (
    service_id  BIGINT      NOT NULL REFERENCES services (id),
    minute      TIMESTAMPTZ NOT NULL,
    requests    INTEGER     NOT NULL,
    errors      INTEGER     NOT NULL,
    p95_ms      DOUBLE PRECISION,
    PRIMARY KEY (service_id, minute)
);
CREATE INDEX ix_request_minutes_minute ON request_minutes (minute);

-- Service level objective: the share of requests that must not fail with a 5xx over a rolling window.
CREATE TABLE slos (
    service_id   BIGINT        PRIMARY KEY REFERENCES services (id),
    objective    NUMERIC(6, 5) NOT NULL CHECK (objective >= 0.5 AND objective < 1),
    window_days  INTEGER       NOT NULL DEFAULT 28 CHECK (window_days BETWEEN 1 AND 30),
    updated_at   TIMESTAMPTZ   NOT NULL DEFAULT now()
);

-- Burn rate: how fast the error budget is spent (1 = exactly the budget over the SLO window).
-- threshold = burn rate; window_seconds = long window, the short one being a twelfth of it.
-- 14.4 over 1 h (and 5 min) spends 2 % of a 30-day budget in an hour (Google SRE workbook).
ALTER TABLE alert_rules DROP CONSTRAINT alert_rules_type_check;
ALTER TABLE alert_rules ADD CONSTRAINT alert_rules_type_check
    CHECK (type IN ('HIGH_ERROR_RATE', 'HIGH_LATENCY', 'SILENT_SERVICE', 'ANOMALY', 'SLO_BURN'));
INSERT INTO alert_rules (type, name, threshold, window_seconds, min_requests, severity)
VALUES ('SLO_BURN', 'Budget d''erreurs consommé trop vite', 14.4, 3600, 100, 'CRITICAL');
