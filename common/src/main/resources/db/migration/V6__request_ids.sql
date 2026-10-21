-- The request id is now stored with each measured request too (not only with logs), so calls between
-- services can be discovered: the same id measured by two services means one called the other.
ALTER TABLE request_metrics ADD COLUMN request_id VARCHAR(100);
CREATE INDEX ix_request_metrics_request_id ON request_metrics (request_id, service_id) WHERE request_id IS NOT NULL;
