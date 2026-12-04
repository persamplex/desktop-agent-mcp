#!/bin/bash
set -u
python -m uvicorn server:app --host 0.0.0.0 --port 8765 --ws-max-size 1048576 &
hub=$!
python supervisor.py &
supervisor=$!
shutdown() {
  trap - TERM INT
  kill -TERM "$hub" "$supervisor" 2>/dev/null || true
  wait "$hub" "$supervisor" 2>/dev/null || true
}
trap 'shutdown; exit 0' TERM INT
wait -n "$hub" "$supervisor"
status=$?
shutdown
if [ "$status" -eq 0 ]; then status=1; fi
exit "$status"
