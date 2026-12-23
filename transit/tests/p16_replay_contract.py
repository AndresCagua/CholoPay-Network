import hashlib, hmac, json
from test_transit import TransitHttpTest
import app

class TransitReplayContractTest(TransitHttpTest):
    def test_event_replay_does_not_change_result(self):
        reg = self.registration()
        _, created = self.request('POST','/v1/fines',{'registration_id':reg['id'],'reason':'synthetic','amount_minor':10})
        ob=created['obligation']; _, intent=self.request('POST','/v1/payment-intents',{'obligation_id':ob['id']},{'Idempotency-Key':'replay'})
        event={'event_id':'replay-event','type':'payment.confirmed','payment_intent_id':intent['id'],'obligation_id':ob['id']}
        sig=hmac.new(app.EVENT_SECRET.encode(),json.dumps(event,separators=(',',':')).encode(),hashlib.sha256).hexdigest()
        first=self.request('POST','/v1/internal/events',event,{'X-Transit-Signature':sig})
        second=self.request('POST','/v1/internal/events',event,{'X-Transit-Signature':sig})
        self.assertEqual(first,second)

if __name__ == '__main__': unittest.main()
