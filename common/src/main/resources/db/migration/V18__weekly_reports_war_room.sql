-- Weekly report: every Monday, a summary of the previous week (incidents, response times, SLOs, uptime, errors,
-- deployments) is stored and emailed to the organization. One row per organization and week: whichever API
-- instance generates it first wins, the others skip it.
ALTER TABLE organizations ADD COLUMN weekly_report_enabled BOOLEAN NOT NULL DEFAULT TRUE;

CREATE TABLE weekly_reports (
    organization_id BIGINT       NOT NULL REFERENCES organizations (id),
    week_start      DATE         NOT NULL,
    generated_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    sent_at         TIMESTAMPTZ,
    recipients      VARCHAR(2000) NOT NULL DEFAULT '',
    summary         TEXT         NOT NULL,
    -- the model that wrote the summary; null for the summary built without AI
    summary_model   VARCHAR(100),
    data            JSONB        NOT NULL,
    PRIMARY KEY (organization_id, week_start)
);

-- War room: during an incident, the people on it talk in real time, take roles, and publish updates on the
-- public status page.
ALTER TABLE incidents ADD COLUMN commander_id BIGINT REFERENCES users (id);
ALTER TABLE incidents ADD COLUMN comms_id BIGINT REFERENCES users (id);

CREATE TABLE incident_messages (
    id          BIGSERIAL     PRIMARY KEY,
    incident_id BIGINT        NOT NULL REFERENCES incidents (id),
    author_id   BIGINT        NOT NULL REFERENCES users (id),
    text        VARCHAR(2000) NOT NULL,
    created_at  TIMESTAMPTZ   NOT NULL DEFAULT now()
);
CREATE INDEX ix_incident_messages_incident ON incident_messages (incident_id, id);

CREATE TABLE status_updates (
    id          BIGSERIAL     PRIMARY KEY,
    incident_id BIGINT        NOT NULL REFERENCES incidents (id),
    status      VARCHAR(13)   NOT NULL CHECK (status IN ('INVESTIGATING', 'IDENTIFIED', 'MONITORING', 'RESOLVED')),
    message     VARCHAR(1000) NOT NULL,
    author_id   BIGINT        NOT NULL REFERENCES users (id),
    created_at  TIMESTAMPTZ   NOT NULL DEFAULT now()
);
CREATE INDEX ix_status_updates_incident ON status_updates (incident_id, created_at DESC);

-- A new message reaches the browsers of the organization at once (same channel as incident changes).
CREATE FUNCTION notify_incident_message() RETURNS trigger AS $$
BEGIN
    PERFORM pg_notify('ir_incidents', (
        SELECT json_build_object('id', i.id, 'organizationId', s.organization_id, 'kind', 'war-room',
                                 'messageId', NEW.id)::text
        FROM incidents i JOIN services s ON s.id = i.service_id WHERE i.id = NEW.incident_id));
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER incident_messages_notify AFTER INSERT ON incident_messages
    FOR EACH ROW EXECUTE FUNCTION notify_incident_message();
