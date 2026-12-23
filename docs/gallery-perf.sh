#!/usr/bin/env bash
# Gallery frame timing and memory over lock/unlock cycles (ADR 0020, D6).
#
# Runs against the debug build launched normally (not under the Compose test
# rule, whose test clock freezes fling animations). Prerequisite: a large
# library left in the debug vault by
#   am instrument -e class dev.myvault.performance.GalleryPerformanceTest \
#     -e vaultPerf on -e vaultPerfKeep on <runner>
# The PIN is the instrumented tests' PIN (VaultTestRule.PIN), only valid for
# that debug vault. The screen must be on and without keyguard.
#
# Frame timing must come from code built like the release: a debuggable build
# without R8 runs Compose several times slower (debug: ~23% janky, p50 53 ms;
# same code non-debuggable with R8: 0.02%, p50 7 ms). For the measurement only,
# build the debug variant with `isDebuggable = false`, `isMinifyEnabled = true`
# and the release ProGuard files, install it with `adb install -r` (same key
# and id: the library stays), run this script, then revert the change and
# reinstall the normal debug build (ADR 0020, "Resultados").
#
# Criteria: no frame above 700 ms, at most 10% janky frames, PSS after the 5th
# cycle within 15% of the 1st.
set -euo pipefail
ADB="${ANDROID_HOME:?}/platform-tools/adb -s ${SERIAL:-ZF525JVG7R}"
PKG=br.com.heavygo.maivault.debug
PIN=802613
read -r W H < <($ADB shell wm size | awk -F'[ x]' '/Physical/{print $3, $4}')
X=$((W / 2)); LOW=$((H * 78 / 100)); HIGH=$((H * 25 / 100))

fling() { # direction count
  for _ in $(seq "$2"); do
    if [ "$1" = up ]; then $ADB shell input swipe $X $LOW $X $HIGH 80; else $ADB shell input swipe $X $HIGH $X $LOW 80; fi
    sleep 0.35
  done
}
# Taps the PIN on the app's keypad (on-screen buttons; `input text` does not reach them).
tap_pin() {
  local xml digit bounds
  xml=$($ADB exec-out uiautomator dump /dev/tty 2>/dev/null)
  for digit in $(grep -o . <<<"$PIN"); do
    bounds=$(grep -oE "text=\"$digit\"[^>]*bounds=\"\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]\"" <<<"$xml" | grep -oE '\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]' | head -1)
    [ -n "$bounds" ] || { echo "keypad digit $digit not found" >&2; return 1; }
    read -r x1 y1 x2 y2 < <(tr '[],' '   ' <<<"$bounds")
    $ADB shell input tap $(((x1 + x2) / 2)) $(((y1 + y2) / 2))
  done
}
open_and_unlock() {
  $ADB shell am start -n $PKG/dev.myvault.MainActivity >/dev/null 2>&1
  sleep 2
  tap_pin
  sleep 6
  if $ADB exec-out uiautomator dump /dev/tty 2>/dev/null | grep -q 'text="Digite seu PIN"'; then
    echo "still locked after the PIN" >&2
    return 1
  fi
  # The uiautomator client counts as accessibility; let it disconnect before measuring.
  sleep 5
}
pss() { $ADB shell dumpsys meminfo $PKG | awk '/TOTAL PSS:/{print $3; exit}'; }

$ADB shell am force-stop $PKG
open_and_unlock
$ADB shell dumpsys gfxinfo $PKG reset >/dev/null
fling up 30; fling down 15; fling up 15
GFX=$($ADB shell dumpsys gfxinfo $PKG)
TOTAL=$(sed -n 's/^Total frames rendered: \([0-9]*\).*/\1/p' <<<"$GFX" | head -1)
JANKY=$(sed -n 's/^Janky frames: \([0-9]*\) .*/\1/p' <<<"$GFX" | head -1)
OVER700=$(grep -m1 '^HISTOGRAM:' <<<"$GFX" | tr ' ' '\n' | awk -F'[m=]' '/ms=/{if ($1+0 > 700) s += $3} END {print s+0}')
P50=$(sed -n 's/^50th percentile: //p' <<<"$GFX" | head -1)
P90=$(sed -n 's/^90th percentile: //p' <<<"$GFX" | head -1)
P99=$(sed -n 's/^99th percentile: //p' <<<"$GFX" | head -1)
echo "frames=$TOTAL janky=$JANKY over700=$OVER700 p50=$P50 p90=$P90 p99=$P99"

PSS=()
for c in 1 2 3 4 5; do
  $ADB shell input keyevent KEYCODE_HOME
  sleep 1.5
  open_and_unlock
  fling up 10; fling down 10
  sleep 1
  PSS+=("$(pss)")
  $ADB shell dumpsys meminfo $PKG | grep -E "^ +(Java Heap|Native Heap|Graphics|Code|Private Other|System):" | tr -s ' ' | tr '\n' ';'; echo
  echo "cycle=$c pssKiB=${PSS[-1]}"
done

PASS=1
[ "$TOTAL" -gt 0 ] || PASS=0
[ "$OVER700" -eq 0 ] || PASS=0
[ $((JANKY * 100)) -le $((TOTAL * 10)) ] || PASS=0
[ $((PSS[4] * 100)) -le $((PSS[0] * 115)) ] || PASS=0
echo "jankyPercent=$(awk -v j="$JANKY" -v t="$TOTAL" 'BEGIN{printf "%.2f", j*100/t}') pssFirst=${PSS[0]} pssLast=${PSS[4]} pass=$PASS"
$ADB shell input keyevent KEYCODE_HOME
[ "$PASS" -eq 1 ]
