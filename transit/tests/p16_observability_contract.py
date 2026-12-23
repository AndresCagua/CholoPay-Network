import unittest
from p16_test_support import TransitP16HttpTest

class TransitObservabilityContractTest(TransitP16HttpTest):
    def test_metrics_has_durable_counters(self):
        self.registration()
        status, metrics = self.request('GET','/metrics')
        self.assertEqual(status,200)
        self.assertGreaterEqual(metrics['registrations'],1)
        self.assertIn('payment_intents',metrics)

if __name__ == '__main__': unittest.main()
