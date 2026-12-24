"""One private, consent-initiated live session. Never records or persists audio."""
import asyncio
import os
import secrets
import re
from contextlib import suppress
from dataclasses import dataclass, field

from fastapi import FastAPI, WebSocket, WebSocketDisconnect
from pairing import install_pairing, verify_device_token, DEFAULT_PAIR_TTL

FRAME_BYTES = 640  # 20 ms, 16 kHz, mono, PCM16 little endian
MAX_SESSION_SECONDS = 8 * 60 * 60
PAIRING_TIMEOUT_SECONDS = 5 * 60
FRAME_IDLE_TIMEOUT_SECONDS = 10


@dataclass
class Session:
    frames: asyncio.Queue = field(default_factory=lambda: asyncio.Queue(maxsize=10))
    closed: asyncio.Event = field(default_factory=asyncio.Event)
    transmitter_attached: bool = False
    paired: asyncio.Event = field(default_factory=asyncio.Event)

    def enqueue(self, frame: bytes) -> None:
        if self.frames.full():
            self.frames.get_nowait()  # discard stale frames, never accumulate audio
        self.frames.put_nowait(frame)


def create_app(tx_token: str, rx_token: str, duration: float = MAX_SESSION_SECONDS,
               pairing_timeout: float = PAIRING_TIMEOUT_SECONDS,
               frame_idle_timeout: float = FRAME_IDLE_TIMEOUT_SECONDS,
               enrollment_ttl: float = DEFAULT_PAIR_TTL) -> FastAPI:
    if not all(re.fullmatch(r"[A-Za-z0-9_-]{32,128}", t) for t in (tx_token, rx_token)) or tx_token == rx_token:
        raise ValueError("Set distinct random transmitter and receiver tokens (32+ characters).")
    app = FastAPI(docs_url=None, redoc_url=None, openapi_url=None)
    session: Session | None = None
    install_pairing(app, tx_token, rx_token, enrollment_ttl)

    @app.get("/health")
    async def health():
        return {"status": "ok"}

    async def authorized(ws: WebSocket, role: str) -> bool:
        supplied = ws.headers.get("authorization", "")
        expected = tx_token if role == "transmit" else rx_token
        device = supplied[7:] if supplied.startswith("Bearer ") else ""
        if role not in ("transmit", "receive") or not (
            secrets.compare_digest(supplied.encode(), ("Bearer " + expected).encode())
            or verify_device_token(role, expected, device)
        ):
            await ws.close(code=1008)
            return False
        return True

    async def safe_close(ws: WebSocket, code: int = 1000):
        with suppress(RuntimeError, OSError, WebSocketDisconnect):
            await ws.close(code=code)

    async def end_session(ws: WebSocket):
        # Explicit end-of-session control message in addition to the close frame.
        # This lets older clients fail closed even through proxies delaying close frames.
        with suppress(RuntimeError, OSError, WebSocketDisconnect, TimeoutError):
            await asyncio.wait_for(ws.send_text("ended"), timeout=2)
        await safe_close(ws)

    async def receive_only(ws: WebSocket):
        while True:
            message = await ws.receive()
            if message["type"] == "websocket.disconnect":
                return
            # Receiver cannot issue control messages or start a microphone.
            await safe_close(ws, 1008)
            return

    async def play(ws: WebSocket, current: Session):
        await ws.send_text("waiting")
        while True:
            frame = await current.frames.get()
            await asyncio.wait_for(ws.send_bytes(frame), timeout=2)

    async def capture(ws: WebSocket, current: Session):
        await ws.send_text("ready")
        while True:
            # PCM frames include silence, so no frames means capture/transport has stopped.
            # Fail closed even if an intermediary delays a WebSocket disconnect.
            message = await asyncio.wait_for(ws.receive(), timeout=frame_idle_timeout)
            if message["type"] == "websocket.disconnect":
                return
            frame = message.get("bytes")
            if frame is None or len(frame) != FRAME_BYTES:
                await safe_close(ws, 1008)
                return
            if current.closed.is_set():
                return
            current.enqueue(frame)

    async def pairing_watch(current: Session):
        # Waiting for the other participant has its own short limit.
        await asyncio.wait_for(current.paired.wait(), timeout=pairing_timeout)
        await current.closed.wait()

    async def run_until_finished(*coroutines):
        tasks = [asyncio.create_task(c) for c in coroutines]
        try:
            await asyncio.wait(tasks, return_when=asyncio.FIRST_COMPLETED)
        finally:
            for task in tasks:
                if not task.done():
                    task.cancel()
            await asyncio.gather(*tasks, return_exceptions=True)

    @app.websocket("/ws/{role}")
    async def stream(ws: WebSocket, role: str):
        nonlocal session
        if not await authorized(ws, role):
            return
        if role == "receive":
            if session is not None:
                await ws.close(code=1008)
                return
            current = Session()
            session = current
            try:
                await ws.accept()
                await run_until_finished(
                    play(ws, current), receive_only(ws),
                    current.closed.wait(), pairing_watch(current)
                )
            finally:
                current.closed.set()
                try:
                    await end_session(ws)
                finally:
                    if session is current:
                        session = None
        else:
            current = session
            if current is None or current.closed.is_set() or current.transmitter_attached:
                await ws.close(code=1008)
                return
            current.transmitter_attached = True
            try:
                await ws.accept()
                current.paired.set()
                await run_until_finished(
                    capture(ws, current), current.closed.wait(), asyncio.sleep(duration)
                )
            finally:
                current.closed.set()
                await end_session(ws)

    return app


def app_factory():
    return create_app(os.environ["TRANSMIT_TOKEN"], os.environ["RECEIVE_TOKEN"])
