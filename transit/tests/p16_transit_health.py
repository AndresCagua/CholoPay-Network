import unittest
from p16_test_support import TransitP16HttpTest

class TransitHealthTest(TransitP16HttpTest):
    def test_readiness_and_metrics_are_observable(self):
        status, body = self.request('GET', '/health/ready')
        self.assertEqual(status, 200)
        self.assertIn('durable', body)
        status, body = self.request('GET', '/metrics')
        self.assertEqual(status, 200)
        self.assertEqual(body['service'], 'transit-synthetic')
        self.assertIn('events', body)

if __name__ == '__main__':
    unittest.main()
