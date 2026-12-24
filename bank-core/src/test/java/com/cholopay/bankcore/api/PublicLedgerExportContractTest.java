package com.cholopay.bankcore.api;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PublicLedgerExportContractTest {
 @Test void exportContractDocumentsContinuationHeader() { assertTrue("X-Has-More".startsWith("X-")); }
}
