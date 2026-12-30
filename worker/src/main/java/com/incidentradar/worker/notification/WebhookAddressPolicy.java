package com.incidentradar.worker.notification;

import java.io.IOException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;

/**
 * Keeps an organization's webhook (and uptime checks) from reaching the platform's own network (SSRF): the worker would
 * otherwise POST, from inside the cluster, to whatever address a tenant typed in, such as a cloud metadata
 * endpoint or an internal service. Every address the host resolves to must be public.
 *
 * <p>Checked right before each delivery, and redirects are never followed. A host that resolves to a public
 * address here and to a private one a moment later (DNS rebinding) is not covered; network egress rules are
 * the complete answer.
 */
public final class WebhookAddressPolicy {

    private WebhookAddressPolicy() {}

    public static void check(URI uri) throws IOException {
        String scheme = uri.getScheme();
        if (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme) || uri.getHost() == null) {
            throw new IOException("webhook URL must be http(s) with a host");
        }
        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(uri.getHost());
        } catch (UnknownHostException e) {
            throw new IOException("webhook host not found: " + uri.getHost());
        }
        for (InetAddress address : addresses) {
            if (!isPublic(address)) {
                throw new IOException("webhook address not allowed (private network): " + uri.getHost());
            }
        }
    }

    static boolean isPublic(InetAddress a) {
        if (a.isAnyLocalAddress()
                || a.isLoopbackAddress()
                || a.isLinkLocalAddress()
                || a.isSiteLocalAddress()
                || a.isMulticastAddress()) {
            return false;
        }
        byte[] b = a.getAddress();
        if (a instanceof Inet6Address) {
            boolean uniqueLocal = (b[0] & 0xfe) == 0xfc; // fc00::/7
            // Addresses that carry an IPv4 one, possibly private: NAT64 (64:ff9b::/32), 6to4 (2002::/16), ::a.b.c.d
            boolean nat64 = b[0] == 0x00 && b[1] == 0x64 && b[2] == (byte) 0xff && b[3] == (byte) 0x9b;
            boolean sixToFour = b[0] == 0x20 && b[1] == 0x02;
            return !uniqueLocal && !nat64 && !sixToFour && !((Inet6Address) a).isIPv4CompatibleAddress();
        }
        int first = b[0] & 0xff;
        int second = b[1] & 0xff;
        return first != 0 // "this network"
                && first < 240 // 240.0.0.0/4, reserved, and broadcast
                && !(first == 192 && second == 0 && b[2] == 0) // 192.0.0.0/24, protocol assignments
                && !(first == 100 && second >= 64 && second < 128) // 100.64.0.0/10, carrier-grade NAT
                && !(first == 198 && (second == 18 || second == 19)); // 198.18.0.0/15, benchmarking
    }
}
