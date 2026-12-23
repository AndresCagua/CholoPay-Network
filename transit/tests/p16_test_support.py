import json
import threading
import unittest
from urllib.error import HTTPError
from urllib.request import Request, urlopen
import app

class TransitP16HttpTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        app.STORE = app.TransitStore()
        cls.server = app.ThreadingHTTPServer(('127.0.0.1', 0), app.TransitHandler)
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()
        cls.base = f'http://127.0.0.1:{cls.server.server_port}'

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()
        cls.thread.join(timeout=2)

    def setUp(self):
        app.STORE = app.TransitStore()

    def request(self, method, path, body=None, headers=None):
        data = json.dumps(body).encode() if body is not None else None
        req = Request(self.base + path, data=data, method=method,
                      headers={'Content-Type': 'application/json', **(headers or {})})
        try:
            with urlopen(req) as response:
                return response.status, json.loads(response.read())
        except HTTPError as error:
            return error.code, json.loads(error.read())

    def registration(self):
        status, result = self.request('POST', '/v1/registrations',
                                      {'plate': 'SYN-001', 'vehicle_type': 'synthetic-bus'})
        self.assertEqual(status, 201)
        return result
