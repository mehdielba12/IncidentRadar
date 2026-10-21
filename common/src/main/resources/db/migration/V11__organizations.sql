-- Multi-tenancy: every user, service and alert rule belongs to one organization, and nobody sees
-- another organization's data. Events, incidents, SLOs and rollups belong to a service, hence to its
-- organization. Existing data moves to the organization created here (id 1).
CREATE TABLE organizations (
    id              BIGSERIAL    PRIMARY KEY,
    name            VARCHAR(100) NOT NULL,
    -- Notification channels of the organization (the worker's environment settings apply to id 1 only).
    webhook_url     VARCHAR(500),
    webhook_secret  VARCHAR(200),
    notify_emails   VARCHAR(1000),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now()
);
INSERT INTO organizations (id, name) VALUES (1, 'IncidentRadar');
SELECT setval('organizations_id_seq', 1);

ALTER TABLE users ADD COLUMN organization_id BIGINT REFERENCES organizations (id);
UPDATE users SET organization_id = 1;
ALTER TABLE users ALTER COLUMN organization_id SET NOT NULL;
CREATE INDEX ix_users_organization ON users (organization_id);

-- Service names are unique within an organization only.
ALTER TABLE services ADD COLUMN organization_id BIGINT REFERENCES organizations (id);
UPDATE services SET organization_id = 1;
ALTER TABLE services ALTER COLUMN organization_id SET NOT NULL;
DROP INDEX ux_services_name;
CREATE UNIQUE INDEX ux_services_organization_name ON services (organization_id, name);

-- Each organization tunes its own copy of the rules.
ALTER TABLE alert_rules ADD COLUMN organization_id BIGINT REFERENCES organizations (id);
UPDATE alert_rules SET organization_id = 1;
ALTER TABLE alert_rules ALTER COLUMN organization_id SET NOT NULL;
ALTER TABLE alert_rules DROP CONSTRAINT alert_rules_type_key;
CREATE UNIQUE INDEX ux_alert_rules_organization_type ON alert_rules (organization_id, type);
