package com.incidentradar.worker.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class WebhookAddressPolicyTest {

    @ParameterizedTest
    @ValueSource(
            strings = {
                "127.0.0.1",
                "10.1.2.3",
                "172.16.0.1",
                "192.168.1.1",
                "169.254.169.254",
                "0.0.0.0",
                "100.64.0.1",
                "::1",
                "fd00::1",
                "fe80::1",
                "240.0.0.1",
                "192.0.0.8",
                "64:ff9b::a9fe:a9fe",
                "2002:7f00:1::1",
                "::7f00:1"
            })
    void privateAddressesAreRefused(String address) throws Exception {
        assertThat(WebhookAddressPolicy.isPublic(InetAddress.getByName(address)))
                .isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"8.8.8.8", "1.1.1.1", "2606:4700:4700::1111"})
    void publicAddressesAreAllowed(String address) throws Exception {
        assertThat(WebhookAddressPolicy.isPublic(InetAddress.getByName(address)))
                .isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://localhost:8081/admin/chaos", "http://169.254.169.254/latest", "file:///etc/passwd"})
    void internalTargetsAreRejectedBeforeAnyCall(String url) {
        assertThatThrownBy(() -> WebhookAddressPolicy.check(URI.create(url))).isInstanceOf(IOException.class);
    }
}
