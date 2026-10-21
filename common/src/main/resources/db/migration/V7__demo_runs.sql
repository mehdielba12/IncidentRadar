-- Public demo: failures started by visitors. One at a time for every API instance (the latest row is
-- locked while a new one is started), and the history shows how often the demo was tried.
CREATE TABLE demo_runs (
    id          BIGSERIAL   PRIMARY KEY,
    scenario    VARCHAR(20) NOT NULL,
    started_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    ends_at     TIMESTAMPTZ NOT NULL
);
CREATE INDEX ix_demo_runs_started ON demo_runs (started_at DESC);

-- Serialises concurrent starts across API instances (SELECT ... FOR UPDATE on this single row).
CREATE TABLE demo_lock (id INT PRIMARY KEY CHECK (id = 1));
INSERT INTO demo_lock VALUES (1);
