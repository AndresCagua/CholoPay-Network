import io
import json
import tempfile
import unittest
from pathlib import Path
from urllib.request import Request

from p24_android_qr_fault_proxy import LostQrResponse


class Response(io.BytesIO):
    status = 200
    headers = {}


class Upstream:
    def __init__(self):
        self.calls = []

    def open(self, request, timeout):
        self.calls.append(request)
        return Response(json.dumps({'state':'COMPLETED','transfer_id':'transfer','journal_id':'journal'}).encode())


def payment(key='fixture-key', body=b'{"payload":"fixture"}'):
    return Request('http://127.0.0.1/v1/wallet/qr/payments', data=body,
                   headers={'Idempotency-Key':key}, method='POST')


class LostQrResponseTest(unittest.TestCase):
    def test_hides_first_committed_payment_and_allows_only_the_same_replay(self):
        with tempfile.TemporaryDirectory() as tmp:
            marker = Path(tmp) / 'status'
            upstream = Upstream()
            fault = LostQrResponse(upstream, marker)
            with self.assertRaises(TimeoutError):
                fault.open(payment(), timeout=1)
            self.assertEqual(len(upstream.calls), 1)
            self.assertEqual(marker.read_text(), 'committed_response_hidden\n')
            with self.assertRaises(RuntimeError):
                fault.open(payment(key='different-key'), timeout=1)
            with self.assertRaises(RuntimeError):
                fault.open(payment(body=b'{}'), timeout=1)
            self.assertEqual(len(upstream.calls), 1)
            with fault.open(payment(), timeout=1) as response:
                self.assertEqual(json.load(response)['state'], 'COMPLETED')
            self.assertEqual(len(upstream.calls), 2)
            self.assertEqual(marker.read_text(), 'same_payment_replayed\n')

    def test_passes_unrelated_requests_through_without_arming_the_fault(self):
        with tempfile.TemporaryDirectory() as tmp:
            marker = Path(tmp) / 'status'
            upstream = Upstream()
            fault = LostQrResponse(upstream, marker)
            request = Request('http://127.0.0.1/v1/wallet/session')
            with fault.open(request, timeout=1) as response:
                self.assertEqual(response.status, 200)
            self.assertEqual(upstream.calls, [request])
            self.assertFalse(marker.exists())


if __name__ == '__main__':
    unittest.main()
