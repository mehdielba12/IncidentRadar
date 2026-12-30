package com.incidentradar.api.demo;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Public demo mode: visitors open a read-only session without an account and may start a short failure
 * on the demo shop, then watch IncidentRadar detect it. Off by default; never enable it on a platform
 * that monitors real applications.
 *
 * @param enabled          DEMO_MODE
 * @param chaosUrl         failure injection endpoint of the demo service (internal network only)
 * @param failureDuration  how long a failure lasts; the demo service stops it by itself
 * @param cooldown         pause between the end of a failure and the next one
 * @param autoResolveAfter incidents of the demo services are resolved once their condition has been
 *                         over for this long, so the next visitor finds a clean demo
 * @param services         the demo services whose incidents are resolved automatically
 * @param visitorEmail     the read-only account behind visitor sessions
 */
@ConfigurationProperties("incidentradar.demo")
public record DemoProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("http://catalogue:8081/admin/chaos") String chaosUrl,
        @DefaultValue("2m") Duration failureDuration,
        @DefaultValue("3m") Duration cooldown,
        @DefaultValue("5m") Duration autoResolveAfter,
        @DefaultValue({"catalogue", "commandes"}) List<String> services,
        @DefaultValue("visiteur@demo.incidentradar") String visitorEmail) {

    /** Whether this account is the one every visitor of the public demo shares. */
    public boolean isVisitor(String email) {
        return enabled && visitorEmail.equalsIgnoreCase(email);
    }
}
