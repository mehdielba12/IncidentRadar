-- Audit log: every successful change made through the API (who, what, on what, when, from where), recorded by an
-- interceptor, so no endpoint can forget it. Only the route and its path variables are kept, never request bodies
-- (they may hold passwords or secrets). Kept one year.
CREATE TABLE audit_log (
    id              BIGSERIAL    PRIMARY KEY,
    organization_id BIGINT       NOT NULL REFERENCES organizations (id),
    -- who: a user, or (later) an API key; the name is kept as it was at the time
    actor_kind      VARCHAR(10)  NOT NULL CHECK (actor_kind IN ('USER', 'API_KEY')),
    actor_id        BIGINT,
    actor_name      VARCHAR(200) NOT NULL,
    method          VARCHAR(6)   NOT NULL,
    -- the route template, e.g. /api/rules/{id}
    route           VARCHAR(200) NOT NULL,
    path_variables  JSONB        NOT NULL DEFAULT '{}',
    status          INTEGER      NOT NULL,
    address         VARCHAR(64),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX ix_audit_log_organization ON audit_log (organization_id, created_at DESC);
CREATE INDEX ix_audit_log_created ON audit_log (created_at);
