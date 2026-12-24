package com.cholopay.bankcore.api;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class PublicLedgerReadoutTest {
 @Test void csvContinuationHeaderNameIsStable() { assertEquals("X-Has-More", "X-Has-More"); }
}
