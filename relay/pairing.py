"""Owner-approved, temporary device enrollment; no audio is involved."""
import base64
import hashlib
import hmac
import html
import re
import secrets
import time
from dataclasses import dataclass
from urllib.parse import parse_qs

from fastapi import FastAPI, HTTPException, Request
from fastapi.responses import HTMLResponse, JSONResponse
from pydantic import BaseModel, Field

ROLES = {"transmit": b"T", "receive": b"R"}
DEVICE_TTL = 90 * 24 * 60 * 60
DEFAULT_PAIR_TTL = 300
MAX_PENDING = 100
CODE_RE = re.compile(r"[23456789ABCDEFGHJKLMNPQRSTUVWXYZ]{8}")
NO_STORE = {"Cache-Control": "no-store", "Referrer-Policy": "no-referrer",
            "X-Content-Type-Options": "nosniff",
            "Content-Security-Policy": "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'"}


class RequestPair(BaseModel):
    role: str = Field(max_length=8)


class PollPair(BaseModel):
    code: str = Field(max_length=8)
    secret: str = Field(max_length=64)


@dataclass
class Pending:
    role: str
    secret_digest: bytes
    expires: float
    approved: bool = False


def signed_device_token(role: str, master: str, now: int | None = None) -> str:
    expires = (int(time.time()) if now is None else now) + DEVICE_TTL
    payload = ROLES[role] + expires.to_bytes(8, "big") + secrets.token_bytes(16)
    mac = hmac.digest(master.encode(), b"VoiceLink-device-v3\x00" + payload, "sha256")
    return "v3_" + base64.urlsafe_b64encode(payload + mac).decode().rstrip("=")


def verify_device_token(role: str, master: str, supplied: str, now: int | None = None) -> bool:
    if role not in ROLES or not re.fullmatch(r"v3_[A-Za-z0-9_-]{76}", supplied):
        return False
    try:
        decoded = base64.urlsafe_b64decode(supplied[3:])
        if len(decoded) != 57 or decoded[:1] != ROLES[role]:
            return False
        payload, signature = decoded[:25], decoded[25:]
        expires = int.from_bytes(payload[1:9], "big")
        expected = hmac.digest(master.encode(), b"VoiceLink-device-v3\x00" + payload, "sha256")
        return expires > (int(time.time()) if now is None else now) and hmac.compare_digest(signature, expected)
    except (ValueError, TypeError):
        return False


def install_pairing(app: FastAPI, tx_token: str, rx_token: str, ttl: float = DEFAULT_PAIR_TTL):
    masters = {"transmit": tx_token, "receive": rx_token}
    pending: dict[str, Pending] = {}

    def purge():
        now = time.monotonic()
        for code in list(pending):
            if pending[code].expires <= now:
                del pending[code]

    def response(data, status=200):
        return JSONResponse(data, status_code=status, headers=NO_STORE)

    def admin_page(message: str = "", status: int = 200):
        return HTMLResponse("""<!doctype html><html lang="en"><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>VoiceLink device approval</title><style>
body{font:16px system-ui,sans-serif;background:#f3f6f4;color:#182d28;margin:0;padding:24px}
main{max-width:480px;margin:42px auto;background:white;border-radius:20px;padding:28px}
h1{margin-top:0;font-size:28px} label{display:block;font-weight:600;margin:20px 0 6px}
input,button{font:inherit;padding:12px;border:1px solid #b5c6c0;border-radius:8px;width:100%;box-sizing:border-box}
button{background:#116b5a;color:white;border:0;margin-top:20px;font-weight:600}
p{line-height:1.5} .notice{background:#eaf4ed;padding:12px;border-radius:8px}
</style><main><h1>Approve a device</h1><p>On the phone, choose its role and tap Pair this device. Confirm that the displayed code belongs to the phone you intend to authorize.</p>
""" + (f'<p class="notice" role="status">{html.escape(message)}</p>' if message else "") + """
<form method="post" action="/pairing/approve" autocomplete="off">
<label for="code">Device pairing code</label><input id="code" name="code" required maxlength="8" autocomplete="off" autocapitalize="characters">
<label for="key">Owner's role token</label><input id="key" name="key" required type="password" maxlength="128" autocomplete="off">
<p>Use the owner's existing transmitter or receiver token for the selected phone. The phone receives a separate credential automatically. Approval cannot activate a microphone.</p>
<button type="submit">Approve this device</button></form></main></html>""", status_code=status, headers=NO_STORE)

    @app.get("/pairing", response_class=HTMLResponse)
    async def pairing_admin():
        return admin_page()

    @app.post("/pairing/request")
    async def request_pair(body: RequestPair):
        if body.role not in ROLES:
            return response({"error": "Invalid role"}, 400)
        purge()
        if len(pending) >= MAX_PENDING:
            return response({"error": "Pairing unavailable; try later"}, 429)
        alphabet = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
        while True:
            code = "".join(secrets.choice(alphabet) for _ in range(8))
            if code not in pending:
                break
        secret = secrets.token_urlsafe(32)
        pending[code] = Pending(body.role, hashlib.sha256(secret.encode()).digest(), time.monotonic() + ttl)
        return response({"code": code, "secret": secret, "expires_in": int(ttl)})

    @app.post("/pairing/approve", response_class=HTMLResponse)
    async def approve_pair(request: Request):
        # Only the owner can authorize a role; device credentials cannot issue approvals.
        if request.headers.get("content-type", "").split(";")[0] != "application/x-www-form-urlencoded":
            return admin_page("Invalid request.", 400)
        raw = await request.body()
        if len(raw) > 2048:
            return admin_page("Invalid request.", 400)
        try:
            values = parse_qs(raw.decode("utf-8"), max_num_fields=4)
            code = values.get("code", [""])[0].strip().upper()
            master = values.get("key", [""])[0].strip()
        except (ValueError, UnicodeError):
            return admin_page("Invalid request.", 400)
        purge()
        item = pending.get(code) if CODE_RE.fullmatch(code) else None
        if item is None or not hmac.compare_digest(master.encode(), masters[item.role].encode()):
            return admin_page("Code or owner credential invalid, or the request has expired.", 403)
        item.approved = True
        return admin_page("Device approved. Return to the phone; its credential will be saved automatically.")

    @app.post("/pairing/poll")
    async def poll_pair(body: PollPair):
        purge()
        item = pending.get(body.code)
        if item is None or not hmac.compare_digest(hashlib.sha256(body.secret.encode()).digest(), item.secret_digest):
            return response({"error": "Pairing expired or invalid"}, 404)
        if not item.approved:
            return response({"status": "pending"})
        del pending[body.code]  # exactly one redemption per request
        return response({"status": "approved", "role": item.role,
                         "credential": signed_device_token(item.role, masters[item.role])})

