import unittest
from test_transit import TransitHttpTest

class TransitPersistenceContractTest(TransitHttpTest):
    def test_registration_contract_has_synthetic_durable_fields(self):
        result = self.registration()
        self.assertEqual(result['status'], 'active')
        self.assertEqual(result['vehicle_type'], 'synthetic-bus')
        self.assertTrue(result['obligation_id'])

if __name__ == '__main__': unittest.main()
