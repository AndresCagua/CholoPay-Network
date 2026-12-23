import unittest
from p16_test_support import TransitP16HttpTest

class TransitInvalidRecoveryTest(TransitP16HttpTest):
    def test_invalid_fine_does_not_create_records(self):
        reg=self.registration()
        status,error=self.request('POST','/v1/fines',{'registration_id':reg['id'],'reason':'','amount_minor':0})
        self.assertEqual(status,422)
        self.assertEqual(error['error'],'reason_and_positive_amount_required')
        status,body=self.request('GET','/v1/status?registration_id='+reg['id'])
        self.assertEqual(status,200)
        self.assertEqual(len(body['obligations']),1)

if __name__ == '__main__': unittest.main()
