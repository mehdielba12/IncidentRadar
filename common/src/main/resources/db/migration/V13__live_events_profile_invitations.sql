-- Live updates: every change of an incident (opened by the worker, assigned, resolved…) is announced on the
-- ir_incidents channel; the API listens and pushes it to the browsers of the incident's organization (SSE).
-- A trigger catches every writer, the worker included, without either process knowing about the other.
CREATE FUNCTION notify_incident_change() RETURNS trigger AS $$
BEGIN
    PERFORM pg_notify('ir_incidents', json_build_object(
        'id', NEW.id,
        'organizationId', (SELECT organization_id FROM services WHERE id = NEW.service_id),
        'status', NEW.status,
        'severity', NEW.severity,
        'opened', TG_OP = 'INSERT')::text);
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER incidents_notify_insert AFTER INSERT ON incidents
    FOR EACH ROW EXECUTE FUNCTION notify_incident_change();
-- Not on every evaluation (last detection, count): only when what people see changes.
CREATE TRIGGER incidents_notify_update AFTER UPDATE ON incidents
    FOR EACH ROW
    WHEN (OLD.status IS DISTINCT FROM NEW.status
          OR OLD.assignee_id IS DISTINCT FROM NEW.assignee_id
          OR OLD.condition_active IS DISTINCT FROM NEW.condition_active
          OR OLD.severity IS DISTINCT FROM NEW.severity)
    EXECUTE FUNCTION notify_incident_change();

-- A comment or any other history entry: the people looking at the incident see it appear.
CREATE FUNCTION notify_incident_event() RETURNS trigger AS $$
BEGIN
    PERFORM pg_notify('ir_incidents', (
        SELECT json_build_object('id', i.id, 'organizationId', s.organization_id, 'status', i.status,
                                 'severity', i.severity, 'opened', FALSE)::text
        FROM incidents i JOIN services s ON s.id = i.service_id WHERE i.id = NEW.incident_id));
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER incident_events_notify AFTER INSERT ON incident_events
    FOR EACH ROW EXECUTE FUNCTION notify_incident_event();

-- Preferences that follow the user from one browser to another.
ALTER TABLE users ADD COLUMN locale VARCHAR(5) CHECK (locale IN ('fr', 'en'));
ALTER TABLE users ADD COLUMN theme VARCHAR(10) CHECK (theme IN ('light', 'dark', 'system'));

-- Invitations: an administrator invites a colleague by email, who chooses a name and a password from the link.
-- Only a SHA-256 hash of the link's secret is stored.
CREATE TABLE invitations (
    id               BIGSERIAL    PRIMARY KEY,
    organization_id  BIGINT       NOT NULL REFERENCES organizations (id),
    email            VARCHAR(255) NOT NULL,
    role             VARCHAR(20)  NOT NULL CHECK (role IN ('ADMIN', 'DEVELOPER', 'VIEWER')),
    token_hash       VARCHAR(64)  NOT NULL,
    invited_by       BIGINT       NOT NULL REFERENCES users (id),
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    expires_at       TIMESTAMPTZ  NOT NULL,
    accepted_at      TIMESTAMPTZ,
    revoked_at       TIMESTAMPTZ
);
CREATE UNIQUE INDEX ux_invitations_token ON invitations (token_hash);
CREATE INDEX ix_invitations_organization ON invitations (organization_id, created_at DESC);
