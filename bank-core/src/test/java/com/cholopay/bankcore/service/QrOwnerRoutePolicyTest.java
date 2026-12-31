package com.cholopay.bankcore.service;

import org.junit.jupiter.api.Test;
import java.net.URI;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QrOwnerRoutePolicyTest {
    @Test void requiresHttpsExceptForExplicitLocalComposeHosts() {
        assertTrue(QrOwnerRoutePolicy.accepts(URI.create("https://owner.example.test"), false));
        assertFalse(QrOwnerRoutePolicy.accepts(URI.create("http://bank-core-sierra:8080"), false));
        assertTrue(QrOwnerRoutePolicy.accepts(URI.create("http://bank-core-sierra:8080"), true));
        assertFalse(QrOwnerRoutePolicy.accepts(URI.create("http://owner.example.test"), true));
    }
}
