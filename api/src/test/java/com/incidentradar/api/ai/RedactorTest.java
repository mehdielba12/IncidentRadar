package com.incidentradar.api.ai;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class RedactorTest {

    @Test
    void removesSecretsAndPersonalData() {
        String log = "login failed for jane.doe@example.com password=hunter2 token: abc123 "
                + "Authorization=xyz Bearer eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.c2lnbmF0dXJl "
                + "key ir_abcd1234_ZXhhbXBsZS1zZWNyZXQtdmFsdWU card 4111 1111 1111 1111";

        String redacted = Redactor.redact(log);

        assertThat(redacted)
                .doesNotContain("jane.doe", "hunter2", "abc123", "xyz", "eyJhbGci", "ZXhhbXBsZS1zZWNyZXQ", "4111")
                .contains(
                        "[email]",
                        "password=[redacted]",
                        "token: [redacted]",
                        "Bearer [token]",
                        "[ingestion-key]",
                        "[card-number]");
    }

    @Test
    void leavesOrdinaryMessagesUntouched() {
        String log = "Order 42 created for product 7 in 120 ms (retry 3 of 5)";

        assertThat(Redactor.redact(log)).isEqualTo(log);
    }
}
