package com.cholopay.bankcore.service;

import java.net.URI;
import java.util.Locale;
import java.util.Set;

/** Restricts insecure owner-QR requests to the names used by this local Compose network. */
final class QrOwnerRoutePolicy {
    private static final Set<String> LOCAL_COMPOSE_HOSTS = Set.of(
            "localhost", "127.0.0.1", "::1", "bank-core", "bank-core-sierra", "bank-core-oriente");

    private QrOwnerRoutePolicy() {}

    static boolean accepts(URI uri, boolean allowInsecureLocal) {
        if (uri == null || !uri.isAbsolute() || uri.getHost() == null) return false;
        if ("https".equalsIgnoreCase(uri.getScheme())) return true;
        if (!allowInsecureLocal || !"http".equalsIgnoreCase(uri.getScheme())) return false;
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length() - 1);
        return LOCAL_COMPOSE_HOSTS.contains(host);
    }
}
