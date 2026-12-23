import unittest
from fastapi.testclient import TestClient
from starlette.websockets import WebSocketDisconnect
from main import create_app, FRAME_BYTES, MAX_SESSION_SECONDS, PAIRING_TIMEOUT_SECONDS

TX = "t" * 40
RX = "r" * 40

def auth(token):
    return {"Authorization": f"Bearer {token}"}


class RelayTests(unittest.TestCase):
    def setUp(self):
        self.client = self.enterContext(TestClient(create_app(TX, RX, duration=2)))

    def test_health(self):
        self.assertEqual(self.client.get("/health").json(), {"status": "ok"})

    def test_invalid_and_wrong_role_credentials(self):
        for role, token in [("receive", "invalid"), ("transmit", RX), ("unknown", TX)]:
            with self.assertRaises(WebSocketDisconnect):
                with self.client.websocket_connect("/ws/" + role, headers=auth(token)):
                    pass

    def test_transmitter_needs_receiver(self):
        with self.assertRaises(WebSocketDisconnect):
            with self.client.websocket_connect("/ws/transmit", headers=auth(TX)):
                pass

    def test_exact_audio_delivery_and_stop(self):
        with self.client.websocket_connect("/ws/receive", headers=auth(RX)) as rx:
            self.assertEqual(rx.receive_text(), "waiting")
            with self.client.websocket_connect("/ws/transmit", headers=auth(TX)) as tx:
                self.assertEqual(tx.receive_text(), "ready")
                frame = b"\x01\x00" * 320
                self.assertEqual(len(frame), FRAME_BYTES)
                tx.send_bytes(frame)
                self.assertEqual(rx.receive_bytes(), frame)
            with self.assertRaises(WebSocketDisconnect):
                rx.receive_bytes()

    def test_second_receiver_rejected(self):
        with self.client.websocket_connect("/ws/receive", headers=auth(RX)) as rx:
            self.assertEqual(rx.receive_text(), "waiting")
            with self.assertRaises(WebSocketDisconnect):
                with self.client.websocket_connect("/ws/receive", headers=auth(RX)):
                    pass

    def test_bad_frame_ends_session(self):
        with self.client.websocket_connect("/ws/receive", headers=auth(RX)) as rx:
            rx.receive_text()
            with self.client.websocket_connect("/ws/transmit", headers=auth(TX)) as tx:
                tx.receive_text()
                tx.send_bytes(b"bad")
                with self.assertRaises(WebSocketDisconnect):
                    tx.receive_text()

    def test_receiver_disconnect_stops_sender(self):
        with self.client.websocket_connect("/ws/receive", headers=auth(RX)) as rx:
            rx.receive_text()
            with self.client.websocket_connect("/ws/transmit", headers=auth(TX)) as tx:
                tx.receive_text()
                rx.close()
                with self.assertRaises(WebSocketDisconnect):
                    tx.receive_text()

    def test_receiver_cannot_send_commands(self):
        with self.client.websocket_connect("/ws/receive", headers=auth(RX)) as rx:
            rx.receive_text()
            rx.send_text("start")
            with self.assertRaises(WebSocketDisconnect):
                rx.receive_text()

    def test_pairing_expiry(self):
        with TestClient(create_app(TX, RX, pairing_timeout=0.05)) as client:
            with client.websocket_connect("/ws/receive", headers=auth(RX)) as rx:
                rx.receive_text()
                with self.assertRaises(WebSocketDisconnect):
                    rx.receive_text()

    def test_active_session_expiry(self):
        with TestClient(create_app(TX, RX, duration=0.10, pairing_timeout=1)) as client:
            with client.websocket_connect("/ws/receive", headers=auth(RX)) as rx:
                self.assertEqual(rx.receive_text(), "waiting")
                with client.websocket_connect("/ws/transmit", headers=auth(TX)) as tx:
                    self.assertEqual(tx.receive_text(), "ready")
                    frame = bytes(FRAME_BYTES)
                    tx.send_bytes(frame)
                    self.assertEqual(rx.receive_bytes(), frame)
                    with self.assertRaises(WebSocketDisconnect):
                        tx.receive_text()
                    with self.assertRaises(WebSocketDisconnect):
                        rx.receive_bytes()

    def test_inactive_transmitter_ends_session(self):
        with TestClient(create_app(TX, RX, duration=2, frame_idle_timeout=0.10)) as client:
            with client.websocket_connect("/ws/receive", headers=auth(RX)) as rx:
                self.assertEqual(rx.receive_text(), "waiting")
                with client.websocket_connect("/ws/transmit", headers=auth(TX)) as tx:
                    self.assertEqual(tx.receive_text(), "ready")
                    with self.assertRaises(WebSocketDisconnect):
                        tx.receive_text()
                    with self.assertRaises(WebSocketDisconnect):
                        rx.receive_bytes()

    def test_eight_hour_limit(self):
        self.assertEqual(MAX_SESSION_SECONDS, 8 * 60 * 60)
        self.assertEqual(PAIRING_TIMEOUT_SECONDS, 5 * 60)

if __name__ == "__main__":
    unittest.main()
