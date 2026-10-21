-- Token buckets shared by every API instance (ingestion per key, login per account and per address).
CREATE TABLE rate_limit_buckets (
    bucket_key  VARCHAR(200)     PRIMARY KEY,
    tokens      DOUBLE PRECISION NOT NULL,
    updated_at  TIMESTAMPTZ      NOT NULL,
    -- Whether the last request on this bucket was allowed (read back by the same statement).
    last_allowed BOOLEAN         NOT NULL DEFAULT TRUE
);

-- Transactional outbox: a notification is written in the same transaction as the incident change
-- that causes it, then delivered (with retries) by the worker. A crash between the two cannot lose
-- a notification, and a slow webhook never slows down detection.
CREATE TABLE notification_outbox (
    id              BIGSERIAL    PRIMARY KEY,
    incident_id     BIGINT       NOT NULL REFERENCES incidents (id),
    kind            VARCHAR(20)  NOT NULL CHECK (kind IN ('OPENED', 'RETURNED', 'RESOLVED')),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    attempts        INTEGER      NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    sent_at         TIMESTAMPTZ,
    last_error      VARCHAR(500)
);
CREATE INDEX ix_notification_outbox_pending ON notification_outbox (next_attempt_at) WHERE sent_at IS NULL;
