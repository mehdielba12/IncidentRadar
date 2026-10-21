-- Silences (maintenance windows): while one is active, matching detections open no incident. A silence covers
-- one service or all of them, one rule type or all of them.
CREATE TABLE silences (
    id               BIGSERIAL    PRIMARY KEY,
    organization_id  BIGINT       NOT NULL REFERENCES organizations (id),
    service_id       BIGINT       REFERENCES services (id),
    rule_type        VARCHAR(30)  CHECK (rule_type IN ('HIGH_ERROR_RATE', 'HIGH_LATENCY', 'SILENT_SERVICE', 'ANOMALY', 'SLO_BURN')),
    starts_at        TIMESTAMPTZ  NOT NULL,
    ends_at          TIMESTAMPTZ  NOT NULL,
    reason           VARCHAR(300) NOT NULL DEFAULT '',
    created_by       BIGINT       NOT NULL REFERENCES users (id),
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    cancelled_at     TIMESTAMPTZ,
    CHECK (ends_at > starts_at)
);
CREATE INDEX ix_silences_active ON silences (organization_id, ends_at) WHERE cancelled_at IS NULL;

-- On-call: members take turns, each for `oncall_rotation_days`, from the anchor date. An incident nobody takes in
-- charge within `escalation_minutes` is escalated: on-call person, then the next one, then every administrator.
CREATE TABLE oncall_members (
    organization_id  BIGINT  NOT NULL REFERENCES organizations (id),
    user_id          BIGINT  NOT NULL REFERENCES users (id),
    position         INTEGER NOT NULL,
    PRIMARY KEY (organization_id, user_id)
);
ALTER TABLE organizations ADD COLUMN oncall_rotation_days INTEGER NOT NULL DEFAULT 7
    CHECK (oncall_rotation_days BETWEEN 1 AND 28);
ALTER TABLE organizations ADD COLUMN oncall_anchor TIMESTAMPTZ NOT NULL DEFAULT '2026-01-05T08:00:00Z';
ALTER TABLE organizations ADD COLUMN escalation_enabled BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE organizations ADD COLUMN escalation_minutes INTEGER NOT NULL DEFAULT 15
    CHECK (escalation_minutes BETWEEN 1 AND 240);

ALTER TABLE incidents ADD COLUMN escalation_level INTEGER NOT NULL DEFAULT 0;
ALTER TABLE incidents ADD COLUMN escalated_at TIMESTAMPTZ;
CREATE INDEX ix_incidents_to_escalate ON incidents (escalated_at) WHERE status = 'OPEN';

-- Notifications addressed to one person (paging, escalation), besides the organization's channels.
ALTER TABLE notification_outbox DROP CONSTRAINT notification_outbox_kind_check;
ALTER TABLE notification_outbox ADD CONSTRAINT notification_outbox_kind_check
    CHECK (kind IN ('OPENED', 'RETURNED', 'RESOLVED', 'PAGED', 'ESCALATED'));
ALTER TABLE notification_outbox ADD COLUMN recipient_email VARCHAR(255);
ALTER TABLE notification_outbox ADD COLUMN recipient_name VARCHAR(120);
ALTER TABLE notification_outbox ADD COLUMN escalation_level INTEGER;

-- Public status page, at /status/<slug>, off until an administrator turns it on.
ALTER TABLE organizations ADD COLUMN status_page_enabled BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE organizations ADD COLUMN status_page_slug VARCHAR(60);
CREATE UNIQUE INDEX ux_organizations_status_slug ON organizations (status_page_slug) WHERE status_page_slug IS NOT NULL;

-- Runbook of a rule: the steps to follow when it opens an incident, one per line.
ALTER TABLE alert_rules ADD COLUMN runbook VARCHAR(4000) NOT NULL DEFAULT '';

-- Slack interactivity: the signing secret of the organization's Slack app, to trust its button clicks.
ALTER TABLE organizations ADD COLUMN slack_signing_secret VARCHAR(200);
