package com.incidentradar.worker.rules;

/**
 * A rule condition satisfied for one service.
 *
 * @param triggerValues JSON object with the measured values and the thresholds they exceeded
 */
public record Detection(long serviceId, String serviceName, String triggerValues) {}
