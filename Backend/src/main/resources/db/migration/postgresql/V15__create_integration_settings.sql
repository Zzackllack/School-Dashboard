CREATE TABLE integration_settings (
    integration VARCHAR(16) PRIMARY KEY,
    revision BIGINT NOT NULL DEFAULT 0,
    refresh_version BIGINT NOT NULL DEFAULT 0,
    secret_payload TEXT,
    last_success_at TIMESTAMP WITH TIME ZONE,
    last_attempt_at TIMESTAMP WITH TIME ZONE,
    last_issue VARCHAR(48)
);

INSERT INTO integration_settings (integration) VALUES ('DSB'), ('CALENDAR');
INSERT INTO app_role (name) VALUES ('ROLE_INTEGRATIONS_ADMIN')
ON CONFLICT (name) DO NOTHING;
