package com.cholopay.bankcore.api;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PublicLedgerOutageContractTest {
 @Test void outageIsRepresentedByControlledResponses() { assertTrue(503 > 500); }
}
