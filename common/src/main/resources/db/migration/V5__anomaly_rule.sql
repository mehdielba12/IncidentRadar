-- Statistical detection: compares the current window with the previous hour of the same service.
-- threshold = number of standard deviations (z-score); window_seconds = current window.
ALTER TABLE alert_rules DROP CONSTRAINT alert_rules_type_check;
ALTER TABLE alert_rules ADD CONSTRAINT alert_rules_type_check
    CHECK (type IN ('HIGH_ERROR_RATE', 'HIGH_LATENCY', 'SILENT_SERVICE', 'ANOMALY'));

INSERT INTO alert_rules (type, name, threshold, window_seconds, min_requests, severity)
VALUES ('ANOMALY', 'Comportement inhabituel', 3, 120, 20, 'WARNING');
