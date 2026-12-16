#!/bin/bash
# Runs each scenario in the simulator (one app launch each) and collects its log and screenshots
# in /tmp/simtest. Needs $UDID (the booted simulator) and the test video served on port 8765.
set -u
OUT=/tmp/simtest
BUNDLE=com.azsaidi.shasha
mkdir -p "$OUT"

# name:start:seconds[:port]  (port 8766 = a server without byte ranges: VLC can't seek)
SCENARIOS="${SCENARIOS:-resume:300:25 pauseplay:300:30 seekbar:300:25 skip:300:25 zero:0:20 pauseearly:300:25 skipearly:300:25 norange:300:25:8766}"

for entry in $SCENARIOS; do
  IFS=: read -r name start secs port <<< "$entry"
  URL="http://127.0.0.1:${port:-8765}/test.mkv"
  echo "::group::scenario $name (start $start s)"
  xcrun simctl terminate "$UDID" "$BUNDLE" 2>/dev/null || true
  sleep 1
  DATA=$(xcrun simctl get_app_container "$UDID" "$BUNDLE" data)
  rm -f "$DATA/Documents/simtest.log"
  SIMCTL_CHILD_SHASHA_SIMTEST="$name" \
  SIMCTL_CHILD_SHASHA_SIMTEST_URL="$URL" \
  SIMCTL_CHILD_SHASHA_SIMTEST_START="$start" \
  SIMCTL_CHILD_SHASHA_SIMTEST_SECONDS="$secs" \
    xcrun simctl launch --terminate-running-process \
      --stdout="$OUT/$name.stdout.txt" --stderr="$OUT/$name.stderr.txt" "$UDID" "$BUNDLE"
  began=$(date +%s)
  shots="4 7 10 15 22"
  while true; do
    now=$(( $(date +%s) - began ))
    for s in $shots; do
      if [ "$now" -ge "$s" ] && [ ! -f "$OUT/$name-${s}s.png" ]; then
        xcrun simctl io "$UDID" screenshot "$OUT/$name-${s}s.png" >/dev/null 2>&1 || true
      fi
    done
    if [ -f "$DATA/Documents/simtest.log" ] && grep -q '"kind":"done"' "$DATA/Documents/simtest.log"; then break; fi
    if [ "$now" -gt $(( secs + 45 )) ]; then echo "::warning::scenario $name: no 'done' after $now s"; break; fi
    sleep 0.5
  done
  cp "$DATA/Documents/simtest.log" "$OUT/$name.log" 2>/dev/null || echo "::error::scenario $name: no log written"
  wc -l "$OUT/$name.log" 2>/dev/null || true
  echo "::endgroup::"
done
xcrun simctl terminate "$UDID" "$BUNDLE" 2>/dev/null || true
ls -la "$OUT"
