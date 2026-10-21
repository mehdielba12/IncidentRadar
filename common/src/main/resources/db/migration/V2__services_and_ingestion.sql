CREATE TABLE services (
    id           BIGSERIAL    PRIMARY KEY,
    name         VARCHAR(60)  NOT NULL,
    description  VARCHAR(500) NOT NULL DEFAULT '',
    environment  VARCHAR(20)  NOT NULL CHECK (environment IN ('DEVELOPMENT', 'STAGING', 'PRODUCTION')),
    active       BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX ux_services_name ON services (name);

-- Only a SHA-256 hash of the key is stored; the full key is shown once, at creation.
CREATE TABLE ingestion_keys (
    id          BIGSERIAL   PRIMARY KEY,
    service_id  BIGINT      NOT NULL REFERENCES services (id),
    prefix      VARCHAR(16) NOT NULL,
    key_hash    VARCHAR(64) NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    revoked_at  TIMESTAMPTZ
);
CREATE UNIQUE INDEX ux_ingestion_keys_prefix ON ingestion_keys (prefix);
CREATE INDEX ix_ingestion_keys_service ON ingestion_keys (service_id);

-- Event tables: (service_id, event_id) is unique so that a batch sent twice
-- (for example after a timeout) is stored once. Queries filter by service and time.
CREATE TABLE log_events (
    id          BIGSERIAL     PRIMARY KEY,
    service_id  BIGINT        NOT NULL REFERENCES services (id),
    event_id    UUID          NOT NULL,
    ts          TIMESTAMPTZ   NOT NULL,
    level       VARCHAR(5)    NOT NULL CHECK (level IN ('TRACE', 'DEBUG', 'INFO', 'WARN', 'ERROR')),
    message     VARCHAR(8192) NOT NULL,
    request_id  VARCHAR(100),
    received_at TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT ux_log_events_event UNIQUE (service_id, event_id)
);
CREATE INDEX ix_log_events_service_ts ON log_events (service_id, ts DESC);
CREATE INDEX ix_log_events_request_id ON log_events (request_id) WHERE request_id IS NOT NULL;

CREATE TABLE request_metrics (
    id           BIGSERIAL    PRIMARY KEY,
    service_id   BIGINT       NOT NULL REFERENCES services (id),
    event_id     UUID         NOT NULL,
    ts           TIMESTAMPTZ  NOT NULL,
    route        VARCHAR(200) NOT NULL,
    http_status  SMALLINT     NOT NULL CHECK (http_status BETWEEN 100 AND 599),
    duration_ms  INTEGER      NOT NULL CHECK (duration_ms >= 0),
    received_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ux_request_metrics_event UNIQUE (service_id, event_id)
);
CREATE INDEX ix_request_metrics_service_ts ON request_metrics (service_id, ts DESC);

CREATE TABLE heartbeats (
    id           BIGSERIAL   PRIMARY KEY,
    service_id   BIGINT      NOT NULL REFERENCES services (id),
    event_id     UUID        NOT NULL,
    ts           TIMESTAMPTZ NOT NULL,
    received_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ux_heartbeats_event UNIQUE (service_id, event_id)
);
CREATE INDEX ix_heartbeats_service_ts ON heartbeats (service_id, ts DESC);

CREATE TABLE deployments (
    id           BIGSERIAL    PRIMARY KEY,
    service_id   BIGINT       NOT NULL REFERENCES services (id),
    event_id     UUID         NOT NULL,
    ts           TIMESTAMPTZ  NOT NULL,
    version      VARCHAR(100) NOT NULL,
    description  VARCHAR(500) NOT NULL DEFAULT '',
    received_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ux_deployments_event UNIQUE (service_id, event_id)
);
CREATE INDEX ix_deployments_service_ts ON deployments (service_id, ts DESC);
