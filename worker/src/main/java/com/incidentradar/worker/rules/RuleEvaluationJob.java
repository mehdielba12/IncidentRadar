package com.incidentradar.worker.rules;

import com.incidentradar.common.incident.AlertRuleRepository;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Evaluates every enabled rule of every organization against that organization's active services, every
 * 10 seconds by default, so an
 * incident opens well within the 30-second target once a condition is satisfied.
 */
@Component
public class RuleEvaluationJob {

    private static final Logger log = LoggerFactory.getLogger(RuleEvaluationJob.class);
    // Arbitrary application-wide id for the PostgreSQL advisory lock.
    private static final long LOCK_ID = 7_314_001L;

    private final AlertRuleRepository rules;
    private final RuleEvaluator evaluator;
    private final IncidentRecorder recorder;
    private final Silences silences;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final MeterRegistry meters;
    private final Timer evaluationTimer;

    public RuleEvaluationJob(
            AlertRuleRepository rules,
            RuleEvaluator evaluator,
            IncidentRecorder recorder,
            Silences silences,
            JdbcTemplate jdbc,
            TransactionTemplate transaction,
            MeterRegistry meters) {
        this.rules = rules;
        this.evaluator = evaluator;
        this.recorder = recorder;
        this.silences = silences;
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.meters = meters;
        this.evaluationTimer = Timer.builder("incidentradar.rules.evaluation")
                .description("Duration of one evaluation pass over every rule and service")
                .publishPercentileHistogram()
                .register(meters);
    }

    @Scheduled(
            initialDelayString = "${incidentradar.worker.evaluation-interval-ms:10000}",
            fixedDelayString = "${incidentradar.worker.evaluation-interval-ms:10000}")
    public void run() {
        try {
            evaluateAll(Instant.now());
        } catch (RuntimeException e) {
            // Log and keep the schedule alive: the next run starts from the data, not from memory.
            log.error("Rule evaluation failed", e);
        }
    }

    /**
     * One evaluation pass, in one transaction. If several workers run, the advisory lock lets only
     * one of them evaluate at a time; the others skip this round.
     *
     * @return false when another worker held the lock
     */
    public boolean evaluateAll(Instant now) {
        Boolean evaluated = evaluationTimer.record(() -> transaction.execute(status -> evaluateInTransaction(now)));
        return Boolean.TRUE.equals(evaluated);
    }

    private boolean evaluateInTransaction(Instant now) {
        // Released automatically at the end of the transaction.
        Boolean locked = jdbc.queryForObject("SELECT pg_try_advisory_xact_lock(?)", Boolean.class, LOCK_ID);
        if (!Boolean.TRUE.equals(locked)) {
            return false;
        }
        var silenced = silences.at(now);
        for (var rule : rules.findByEnabledTrueOrderById()) {
            var detections = evaluator.evaluate(rule, now);
            for (var detection : detections) {
                // A maintenance window: no incident opens or changes, and nobody is notified. The detection still
                // counts as present below, so an incident already open is not marked "condition cleared".
                if (silenced.silenced(rule, detection.serviceId())) {
                    continue;
                }
                if (recorder.record(rule, detection, now) == IncidentRecorder.Outcome.OPENED) {
                    log.warn("Incident opened: {} on {}", rule.getName(), detection.serviceName());
                    meters.counter(
                                    "incidentradar.incidents.opened",
                                    "rule",
                                    rule.getType().name())
                            .increment();
                }
            }
            recorder.clearOthers(
                    rule, detections.stream().map(Detection::serviceId).toList(), now);
        }
        return true;
    }
}
