-- Public API keys, for scripts and CI (e.g. a silence before each deployment). A key acts for the administrator who
-- created it, with at most READ (viewer) or WRITE (developer) rights: never administration. Only a SHA-256 hash of the
-- secret is stored; the full key is shown once.
CREATE TABLE api_keys (
    id              BIGSERIAL    PRIMARY KEY,
    organization_id BIGINT       NOT NULL REFERENCES organizations (id),
    name            VARCHAR(100) NOT NULL,
    prefix          VARCHAR(16)  NOT NULL UNIQUE,
    key_hash        VARCHAR(64)  NOT NULL,
    scope           VARCHAR(5)   NOT NULL CHECK (scope IN ('READ', 'WRITE')),
    created_by      BIGINT       NOT NULL REFERENCES users (id),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    expires_at      TIMESTAMPTZ,
    last_used_at    TIMESTAMPTZ,
    revoked_at      TIMESTAMPTZ
);
CREATE INDEX ix_api_keys_organization ON api_keys (organization_id, created_at DESC);
