package com.incidentradar.api.sso;

import java.util.Set;

/** Mailbox providers anyone can get an address from: no organization may claim them as its SSO domain. */
public final class PublicEmailDomains {

    private static final Set<String> DOMAINS = Set.of(
            "gmail.com",
            "googlemail.com",
            "outlook.com",
            "outlook.fr",
            "hotmail.com",
            "hotmail.fr",
            "live.com",
            "live.fr",
            "msn.com",
            "yahoo.com",
            "yahoo.fr",
            "ymail.com",
            "icloud.com",
            "me.com",
            "mac.com",
            "aol.com",
            "proton.me",
            "protonmail.com",
            "pm.me",
            "gmx.com",
            "gmx.fr",
            "gmx.de",
            "mail.com",
            "yandex.com",
            "yandex.ru",
            "mail.ru",
            "zoho.com",
            "free.fr",
            "orange.fr",
            "wanadoo.fr",
            "laposte.net",
            "sfr.fr",
            "menara.ma");

    private PublicEmailDomains() {}

    public static boolean contains(String domain) {
        return DOMAINS.contains(domain);
    }
}
