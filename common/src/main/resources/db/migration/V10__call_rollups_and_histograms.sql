-- Calls between services per minute, computed by the worker from shared request ids and kept 35 days:
-- the service map and the replay read them instead of joining millions of raw requests.
CREATE TABLE service_calls (
    caller_id  BIGINT      NOT NULL REFERENCES services (id),
    callee_id  BIGINT      NOT NULL REFERENCES services (id),
    minute     TIMESTAMPTZ NOT NULL,
    calls      INTEGER     NOT NULL,
    failed     INTEGER     NOT NULL,
    PRIMARY KEY (minute, caller_id, callee_id)
);

-- Latency histogram of each rolled-up minute (counts per bucket, bounds in LatencyHistogram): percentiles
-- over hours or days are computed from summed histograms, not from millions of raw durations.
ALTER TABLE request_minutes ADD COLUMN latency_buckets INTEGER[];
