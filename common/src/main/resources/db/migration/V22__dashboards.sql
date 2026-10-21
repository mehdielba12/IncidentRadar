-- Custom dashboards, shared by the organization: an ordered list of widgets (chart of a service, business metric,
-- open incidents, uptime checks, service objective, note), each with its width. The widgets are validated by the API.
CREATE TABLE dashboards (
    id              BIGSERIAL    PRIMARY KEY,
    organization_id BIGINT       NOT NULL REFERENCES organizations (id),
    name            VARCHAR(100) NOT NULL,
    widgets         JSONB        NOT NULL DEFAULT '[]',
    created_by      BIGINT       REFERENCES users (id),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX ix_dashboards_organization ON dashboards (organization_id, name);
