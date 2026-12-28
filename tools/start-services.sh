#!/usr/bin/env bash
# Start the proot-local services dgupb plugins rely on. Idempotent: skips what is already up.
set -u
check() { python3 - "$1" <<'PY'
import socket, sys
port = int(sys.argv[1])
s = socket.socket(); s.settimeout(1.5)
try:
    s.connect(('127.0.0.1', port)); print('open')
except Exception:
    print('closed')
finally:
    s.close()
PY
}
if [ "$(check 9050)" = "closed" ]; then
  mkdir -p /var/log/tor
  setsid tor --RunAsDaemon 0 -f "$TORRC" > /var/log/tor/tor.log 2>&1 &
  echo "tor: started"
else
  echo "tor: already running"
fi
if [ "$(check 43110)" = "closed" ]; then
  VML_DIR="${VML_DIR:-/root/workspace/VtuberMonitorLink}"
TORRC="${TORRC:-/etc/tor/torrc}"
if [ -d "$VML_DIR/node_modules" ]; then
    cd "$VML_DIR" || exit 1
    NO_OPEN=1 PORT=43110 setsid node server/src/index.js > /tmp/vml.log 2>&1 &
    echo "vml: started"
  else
    echo "vml: dependencies missing, run npm install in server/"
  fi
else
  echo "vml: already running"
fi
sleep 2
echo "tor:  $(check 9050)"
echo "vml:  $(check 43110)"
