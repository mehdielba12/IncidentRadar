package com.incidentradar.worker.errors;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class FingerprintsTest {

    private static final String TRACE = """
            java.net.SocketTimeoutException: Read timed out after 800 ms
            \tat java.base/sun.nio.ch.NioSocketImpl.timedRead(NioSocketImpl.java:278)
            \tat org.springframework.web.client.RestClient.retrieve(RestClient.java:120)
            \tat app//com.shop.payment.PaymentClient.charge(PaymentClient.java:42)
            \tat com.shop.checkout.CheckoutService.pay(CheckoutService.java:88)
            Caused by: java.io.IOException: boom
            \tat com.shop.other.Elsewhere.run(Elsewhere.java:1)
            """;

    @Test
    void theCulpritIsTheFirstApplicationFrame() {
        assertThat(Fingerprints.culprit(TRACE)).isEqualTo("com.shop.payment.PaymentClient.charge");
        // Only library frames: the first one.
        assertThat(Fingerprints.culprit("x\n\tat java.util.List.get(List.java:1)\n"))
                .isEqualTo("java.util.List.get");
        assertThat(Fingerprints.culprit(null)).isNull();
    }

    @Test
    void theSameExceptionFromTheSamePlaceIsOneGroupWhateverItsData() {
        var a = Fingerprints.of(
                "Payment 4412 failed for order 9f2c1a3b-1111-2222-3333-444455556666",
                "java.net.SocketTimeoutException",
                TRACE);
        var b = Fingerprints.of(
                "Payment 77 failed for order 00000000-1111-2222-3333-444455556666",
                "java.net.SocketTimeoutException",
                TRACE);
        assertThat(a.fingerprint()).isEqualTo(b.fingerprint());
        assertThat(a.title()).isEqualTo("SocketTimeoutException : Payment <n> failed for order <id>");
        assertThat(a.culprit()).isEqualTo("com.shop.payment.PaymentClient.charge");

        var elsewhere = Fingerprints.of(
                "Payment 1 failed",
                "java.net.SocketTimeoutException",
                TRACE.replace("PaymentClient.charge", "PaymentClient.refund"));
        assertThat(elsewhere.fingerprint()).isNotEqualTo(a.fingerprint());
    }

    @Test
    void withoutExceptionTheMessageIsNormalised() {
        assertThat(
                        Fingerprints.normalize(
                                "User 'nadia' (nadia@shop.ma) got 503 from https://api.pay/v1?x=2 at 10.0.0.12:8080, ref 0xdeadbeefcafe"))
                .isEqualTo("User <value> (<email>) got <n> from <url> at <ip>, ref <hex>");
        assertThat(Fingerprints.of("Stock 12 low", null, null).fingerprint())
                .isEqualTo(Fingerprints.of("Stock 7 low", null, null).fingerprint())
                .isNotEqualTo(Fingerprints.of("Stock 7 high", null, null).fingerprint());
        assertThat(Fingerprints.of("  ", null, null).title()).isEqualTo("(message vide)");
    }
}
