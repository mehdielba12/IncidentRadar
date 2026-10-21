package com.incidentradar.client.spring;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.AppenderBase;
import com.incidentradar.client.IncidentRadarClient;

/** Forwards WARN and ERROR log events to IncidentRadar, with the request id from the MDC. */
public class IncidentRadarLogbackAppender extends AppenderBase<ILoggingEvent> {

    private final IncidentRadarClient client;

    public IncidentRadarLogbackAppender(IncidentRadarClient client) {
        this.client = client;
        setName("INCIDENTRADAR");
    }

    @Override
    protected void append(ILoggingEvent event) {
        if (!event.getLevel().isGreaterOrEqual(Level.WARN)) {
            return;
        }
        // The client logs its own delivery problems: sending those would loop.
        if (event.getLoggerName().startsWith("com.incidentradar.client")) {
            return;
        }
        String message = event.getFormattedMessage();
        String requestId = event.getMDCPropertyMap().get(RequestMetricsFilter.MDC_KEY);
        IThrowableProxy error = event.getThrowableProxy();
        if (error == null) {
            client.log(event.getLevel().toString(), message, requestId);
            return;
        }
        message += " | " + error.getClassName() + ": " + error.getMessage();
        client.log(
                event.getLevel().toString(),
                message,
                requestId,
                error.getClassName(),
                ThrowableProxyUtil.asString(error));
    }
}
