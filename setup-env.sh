#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
if [[ -e .env ]]; then
  echo ".env exists. Refusing to overwrite your keys." >&2
  exit 1
fi
if [[ $# != 1 || ! "$1" =~ ^[A-Za-z0-9-]+(\.[A-Za-z0-9-]+)+$ ]]; then
  echo "Usage: ./setup-env.sh voice.your-domain.com" >&2
  exit 1
fi
umask 077
python3 - "$1" <<'PY'
import secrets
import sys
from pathlib import Path
with Path(".env").open("x") as f:
    f.write("DOMAIN=" + sys.argv[1] + "\n")
    f.write("TRANSMIT_TOKEN=" + secrets.token_urlsafe(32) + "\n")
    f.write("RECEIVE_TOKEN=" + secrets.token_urlsafe(32) + "\n")
PY
echo "Private .env generated. Keep both tokens confidential."
