package com.incidentradar.common.incident;

/** The rules every new organization starts with: the values of the specification, then tuned by its admins. */
public final class DefaultRules {

    /** Named parameter: {@code :organizationId}. Same values as migrations V3, V5, V8 and V15. */
    public static final String INSERT_SQL = """
            INSERT INTO alert_rules (organization_id, type, name, threshold, window_seconds, min_requests, severity)
            VALUES (:organizationId, 'HIGH_ERROR_RATE', 'Erreurs élevées',                          0.05,  120,  20, 'CRITICAL'),
                   (:organizationId, 'HIGH_LATENCY',    'Latence élevée',                           1000,  120,  20, 'WARNING'),
                   (:organizationId, 'SILENT_SERVICE',  'Service silencieux',                         60,   60,   1, 'CRITICAL'),
                   (:organizationId, 'ANOMALY',         'Comportement inhabituel',                     3,  120,  20, 'WARNING'),
                   (:organizationId, 'SLO_BURN',        'Budget d''erreurs consommé trop vite',     14.4, 3600, 100, 'CRITICAL'),
                   (:organizationId, 'UPTIME',          'Site injoignable',                            3,   60,   1, 'CRITICAL')
            """;

    private DefaultRules() {}
}
