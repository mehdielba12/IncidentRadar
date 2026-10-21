-- Alert rules apply to every active service.
CREATE TABLE alert_rules (
    id              BIGSERIAL        PRIMARY KEY,
    type            VARCHAR(30)      NOT NULL UNIQUE
                    CHECK (type IN ('HIGH_ERROR_RATE', 'HIGH_LATENCY', 'SILENT_SERVICE')),
    name            VARCHAR(100)     NOT NULL,
    -- HIGH_ERROR_RATE: share of 5xx (0..1); HIGH_LATENCY: p95 in ms; SILENT_SERVICE: seconds without heartbeat
    threshold       DOUBLE PRECISION NOT NULL CHECK (threshold > 0),
    window_seconds  INTEGER          NOT NULL CHECK (window_seconds BETWEEN 30 AND 3600),
    min_requests    INTEGER          NOT NULL CHECK (min_requests >= 1),
    severity        VARCHAR(10)      NOT NULL CHECK (severity IN ('CRITICAL', 'WARNING')),
    enabled         BOOLEAN          NOT NULL DEFAULT TRUE,
    updated_at      TIMESTAMPTZ      NOT NULL DEFAULT now()
);

-- Initial values from the specification; adjustable by an administrator.
INSERT INTO alert_rules (type, name, threshold, window_seconds, min_requests, severity) VALUES
    ('HIGH_ERROR_RATE', 'Erreurs élevées',    0.05, 120, 20, 'CRITICAL'),
    ('HIGH_LATENCY',    'Latence élevée',     1000, 120, 20, 'WARNING'),
    ('SILENT_SERVICE',  'Service silencieux',   60,  60,  1, 'CRITICAL');

CREATE TABLE incidents (
    id                 BIGSERIAL    PRIMARY KEY,
    service_id         BIGINT       NOT NULL REFERENCES services (id),
    rule_id            BIGINT       NOT NULL REFERENCES alert_rules (id),
    title              VARCHAR(200) NOT NULL,
    status             VARCHAR(20)  NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'IN_PROGRESS', 'RESOLVED')),
    severity           VARCHAR(10)  NOT NULL CHECK (severity IN ('CRITICAL', 'WARNING')),
    first_detected_at  TIMESTAMPTZ  NOT NULL,
    last_detected_at   TIMESTAMPTZ  NOT NULL,
    detection_count    INTEGER      NOT NULL DEFAULT 1,
    -- Whether the rule condition was still satisfied at the last evaluation.
    condition_active   BOOLEAN      NOT NULL DEFAULT TRUE,
    trigger_values     JSONB        NOT NULL,
    assignee_id        BIGINT       REFERENCES users (id),
    resolved_at        TIMESTAMPTZ,
    resolved_by        BIGINT       REFERENCES users (id),
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- At most one unresolved incident per (service, rule): enforced by the database, so neither
-- a restarted worker nor two concurrent workers can open a duplicate.
CREATE UNIQUE INDEX ux_incidents_one_open ON incidents (service_id, rule_id) WHERE status <> 'RESOLVED';
CREATE INDEX ix_incidents_status ON incidents (status, last_detected_at DESC);
CREATE INDEX ix_incidents_service ON incidents (service_id, first_detected_at DESC);

-- History of an incident: detections, condition changes, assignment, comments, status changes.
CREATE TABLE incident_events (
    id           BIGSERIAL   PRIMARY KEY,
    incident_id  BIGINT      NOT NULL REFERENCES incidents (id),
    type         VARCHAR(30) NOT NULL,
    author_id    BIGINT      REFERENCES users (id), -- null for events recorded by the worker
    payload      JSONB       NOT NULL DEFAULT '{}',
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_incident_events_incident ON incident_events (incident_id, created_at);
