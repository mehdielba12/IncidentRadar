-- Error tracking: ERROR logs that are the same problem are grouped (by exception type and the application frame
-- that threw it, or by their message with ids and numbers removed), with their count, first and last time seen,
-- the versions they appeared in, and a status the team sets (to fix, fixed, ignored).

ALTER TABLE log_events ADD COLUMN exception_type VARCHAR(200);
ALTER TABLE log_events ADD COLUMN stack_trace VARCHAR(16000);
ALTER TABLE log_events ADD COLUMN error_group_id BIGINT;
CREATE INDEX ix_log_events_error_group ON log_events (error_group_id, ts DESC) WHERE error_group_id IS NOT NULL;
-- The grouping job reads new ERROR logs in id order.
CREATE INDEX ix_log_events_errors ON log_events (id) WHERE level = 'ERROR';

CREATE TABLE error_groups (
    id             BIGSERIAL     PRIMARY KEY,
    service_id     BIGINT        NOT NULL REFERENCES services (id),
    fingerprint    VARCHAR(64)   NOT NULL,
    title          VARCHAR(300)  NOT NULL,
    exception_type VARCHAR(200),
    -- the application frame (class.method) the error comes from, when a stack trace was sent
    culprit        VARCHAR(300),
    status         VARCHAR(10)   NOT NULL DEFAULT 'UNRESOLVED' CHECK (status IN ('UNRESOLVED', 'RESOLVED', 'IGNORED')),
    occurrences    BIGINT        NOT NULL DEFAULT 0,
    first_seen     TIMESTAMPTZ   NOT NULL,
    last_seen      TIMESTAMPTZ   NOT NULL,
    first_version  VARCHAR(100),
    last_version   VARCHAR(100),
    sample_message VARCHAR(8192) NOT NULL,
    stack_trace    VARCHAR(16000),
    -- set when an error marked fixed happens again
    regressed_at   TIMESTAMPTZ,
    resolved_at    TIMESTAMPTZ,
    created_at     TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT ux_error_groups_fingerprint UNIQUE (service_id, fingerprint)
);
CREATE INDEX ix_error_groups_last_seen ON error_groups (last_seen DESC);

-- Where the grouping job stopped (one row).
CREATE TABLE error_grouping_cursor (
    id          INTEGER PRIMARY KEY CHECK (id = 1),
    last_log_id BIGINT  NOT NULL
);
INSERT INTO error_grouping_cursor (id, last_log_id) SELECT 1, COALESCE(max(id), 0) FROM log_events;
