package com.incidentradar.api.ai;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Removes secrets and personal data from log text before it leaves the platform. Applications
 * should never log such data, but the assistant does not rely on that.
 */
final class Redactor {

    private record Rule(Pattern pattern, String replacement) {}

    private static final List<Rule> RULES = List.of(
            new Rule(Pattern.compile("ir_[a-z0-9]{8}_[A-Za-z0-9_-]{16,}"), "[ingestion-key]"),
            // Before the JWT rule, so "Bearer <jwt>" becomes "Bearer [token]".
            new Rule(Pattern.compile("(?i)\\bbearer\\s+[A-Za-z0-9._~+/=-]+"), "Bearer [token]"),
            new Rule(Pattern.compile("eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+"), "[jwt]"),
            new Rule(
                    Pattern.compile(
                            "(?i)\\b(password|passwd|pwd|secret|token|api[_-]?key|authorization)(\\s*[=:]\\s*)\\S+"),
                    "$1$2[redacted]"),
            new Rule(Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}"), "[email]"),
            new Rule(Pattern.compile("\\b(?:\\d[ -]?){13,19}\\b"), "[card-number]"));

    private Redactor() {}

    static String redact(String text) {
        String result = text;
        for (Rule rule : RULES) {
            result = rule.pattern().matcher(result).replaceAll(rule.replacement());
        }
        return result;
    }
}
