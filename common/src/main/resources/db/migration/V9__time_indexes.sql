-- Time range queries across all services (retention, rollups, service map) had only (service_id, ts)
-- indexes and scanned whole tables: with 7 days of data, 28 million rows and 7.6 GB for request_metrics.
-- Built CONCURRENTLY so a large existing table keeps accepting events during the migration
-- (hence no transaction for this script: see the .conf file next to it).
CREATE INDEX CONCURRENTLY IF NOT EXISTS ix_request_metrics_ts ON request_metrics (ts);
CREATE INDEX CONCURRENTLY IF NOT EXISTS ix_log_events_ts ON log_events (ts);
CREATE INDEX CONCURRENTLY IF NOT EXISTS ix_heartbeats_ts ON heartbeats (ts);
