-- Business metrics: numbers the application sends about what it does (orders, payments, sign-ups, cart value),
-- as "metric" events {name, value}. Charted against the day before, and watched by three custom rule kinds:
--   METRIC_BELOW  the metric over the window is below `threshold` (e.g. fewer than 5 orders in 10 minutes)
--   METRIC_ABOVE  the metric over the window is above `threshold`
--   METRIC_DROP   the metric dropped by more than `threshold` (0..1) compared with the same window the day before,
--                 whose value is at least `min_requests` (so a quiet night does not alert)
-- "Over the window" is the sum of the values (counters, the default) or their average (gauges).

CREATE TABLE metric_points (
    id          BIGSERIAL        PRIMARY KEY,
    service_id  BIGINT           NOT NULL REFERENCES services (id),
    event_id    UUID             NOT NULL,
    ts          TIMESTAMPTZ      NOT NULL,
    name        VARCHAR(64)      NOT NULL,
    value       DOUBLE PRECISION NOT NULL,
    received_at TIMESTAMPTZ      NOT NULL DEFAULT now(),
    CONSTRAINT ux_metric_points_event UNIQUE (service_id, event_id)
);
CREATE INDEX ix_metric_points_name_ts ON metric_points (service_id, name, ts DESC);
CREATE INDEX ix_metric_points_ts ON metric_points (ts);

-- How a metric is shown and aggregated; without a row, its name, no unit, and SUM.
CREATE TABLE metric_definitions (
    service_id  BIGINT       NOT NULL REFERENCES services (id),
    name        VARCHAR(64)  NOT NULL,
    label       VARCHAR(100) NOT NULL DEFAULT '',
    unit        VARCHAR(20)  NOT NULL DEFAULT '',
    aggregation VARCHAR(3)   NOT NULL DEFAULT 'SUM' CHECK (aggregation IN ('SUM', 'AVG')),
    PRIMARY KEY (service_id, name)
);

ALTER TABLE alert_rules DROP CONSTRAINT alert_rules_custom_kind_check;
ALTER TABLE alert_rules ADD CONSTRAINT alert_rules_custom_kind_check CHECK (custom_kind IN (
    'LOG_PATTERN', 'ROUTE_LATENCY', 'ROUTE_ERROR_RATE', 'NEW_ERROR', 'METRIC_BELOW', 'METRIC_ABOVE', 'METRIC_DROP'));
