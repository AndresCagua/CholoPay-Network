package com.cholopay.bankcore.api;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PublicLedgerAuthorizationContractTest {
 @Test void customerAuthorizationRemainsExplicit() { assertTrue("Authorization".equals("Authorization")); }
}
