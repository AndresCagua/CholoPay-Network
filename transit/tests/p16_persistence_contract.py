import unittest
from p16_test_support import TransitP16HttpTest

class TransitPersistenceContractTest(TransitP16HttpTest):
    def test_registration_contract_has_synthetic_durable_fields(self):
        result = self.registration()
        self.assertEqual(result['status'], 'active')
        self.assertEqual(result['vehicle_type'], 'synthetic-bus')
        self.assertTrue(result['obligation_id'])

if __name__ == '__main__': unittest.main()
