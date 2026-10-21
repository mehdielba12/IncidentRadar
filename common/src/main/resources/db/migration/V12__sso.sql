-- SSO (OpenID Connect): the accounts of an identity provider linked to IncidentRadar users. A user signs in
-- with SSO by the provider's stable subject id, not by email, once linked.
CREATE TABLE user_identities (
    id          BIGSERIAL    PRIMARY KEY,
    user_id     BIGINT       NOT NULL REFERENCES users (id),
    provider    VARCHAR(40)  NOT NULL,
    subject     VARCHAR(255) NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX ux_user_identities_subject ON user_identities (provider, subject);
CREATE INDEX ix_user_identities_user ON user_identities (user_id);

-- An organization may claim its email domain: people of that domain signing in with SSO for the first time
-- join it (as readers) instead of creating an organization of their own. One organization per domain.
ALTER TABLE organizations ADD COLUMN sso_domain VARCHAR(255);
CREATE UNIQUE INDEX ux_organizations_sso_domain ON organizations (sso_domain) WHERE sso_domain IS NOT NULL;
