import time
import unittest
from fastapi.testclient import TestClient
from starlette.websockets import WebSocketDisconnect
from main import create_app
from pairing import signed_device_token, verify_device_token, DEVICE_TTL

TX = "t" * 40
RX = "r" * 40

class PairingTests(unittest.TestCase):
    def setUp(self):
        self.client = self.enterContext(TestClient(create_app(TX, RX, duration=2)))

    def request(self, role="receive"):
        return self.client.post("/pairing/request", json={"role": role}).json()

    def approve(self, request, key):
        return self.client.post("/pairing/approve", data={"code": request["code"], "key": key})

    def poll(self, request):
        return self.client.post("/pairing/poll", json={k: request[k] for k in ("code", "secret")})

    def test_approved_device_can_use_only_its_role(self):
        request = self.request()
        self.assertEqual(self.poll(request).json(), {"status": "pending"})
        self.assertEqual(self.approve(request, TX).status_code, 403)
        self.assertEqual(self.approve(request, RX).status_code, 200)
        data = self.poll(request).json()
        self.assertEqual(data["status"], "approved")
        self.assertNotEqual(data["credential"], RX)
        self.assertEqual(self.poll(request).status_code, 404)
        headers = {"Authorization": "Bearer " + data["credential"]}
        with self.client.websocket_connect("/ws/receive", headers=headers) as ws:
            self.assertEqual(ws.receive_text(), "waiting")
        with self.assertRaises(WebSocketDisconnect):
            with self.client.websocket_connect("/ws/transmit", headers=headers):
                pass

    def test_poll_secret_required_and_no_admin_privilege(self):
        request = self.request()
        self.assertEqual(self.approve(request, RX).status_code, 200)
        self.assertEqual(self.poll({**request, "secret":"invalid"}).status_code, 404)
        token = self.poll(request).json()["credential"]
        next_request = self.request()
        self.assertEqual(self.approve(next_request, token).status_code, 403)

    def test_invalid_role_and_expired_request(self):
        self.assertEqual(self.client.post("/pairing/request", json={"role":"unknown"}).status_code, 400)
        with TestClient(create_app(TX, RX, enrollment_ttl=0.01)) as client:
            req = client.post("/pairing/request", json={"role":"receive"}).json()
            time.sleep(0.02)
            self.assertEqual(client.post("/pairing/poll", json={"code":req["code"],"secret":req["secret"]}).status_code, 404)

    def test_device_signature_and_expiry(self):
        token = signed_device_token("receive", RX, now=100)
        self.assertTrue(verify_device_token("receive", RX, token, now=101))
        self.assertFalse(verify_device_token("transmit", RX, token, now=101))
        self.assertFalse(verify_device_token("receive", TX, token, now=101))
        self.assertFalse(verify_device_token("receive", RX, token, now=100 + DEVICE_TTL))
        self.assertFalse(verify_device_token("receive", RX, token[:-1] + ("A" if token[-1] != "A" else "B"), now=101))

    def test_admin_page_no_secret_caching(self):
        result = self.client.get("/pairing")
        self.assertEqual(result.headers["Cache-Control"], "no-store")
        self.assertNotIn(TX, result.text)
        self.assertNotIn(RX, result.text)

if __name__ == "__main__":
    unittest.main()
