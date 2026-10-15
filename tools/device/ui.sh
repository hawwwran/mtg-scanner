#!/usr/bin/env bash
# ui.sh dump | ui.sh tap "<text>" [nth]  — uiautomator helpers for the debug app.
dump() { adb shell uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1; adb exec-out cat /data/local/tmp/ui.xml; }
case "$1" in
  dump) dump | python3 -c "
import sys,re
for m in re.finditer(r'(?:text|content-desc)=\"([^\"]+)\"[^>]*bounds=\"([^\"]+)\"', sys.stdin.read()):
    if '&#10;' not in m.group(1): print(m.group(1), m.group(2))" ;;
  tap) for try in 1 2 3; do xy=$(dump | python3 -c "
import sys,re
want=sys.argv[1]; n=int(sys.argv[2]) if len(sys.argv)>2 else 0
hits=[m for m in re.finditer(r'(?:text|content-desc)=\"([^\"]+)\"[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"', sys.stdin.read()) if m.group(1)==want]
m=hits[n] if len(hits) > n else sys.exit(1); print((int(m.group(2))+int(m.group(4)))//2, (int(m.group(3))+int(m.group(5)))//2)" "$2" "${3:-0}" 2>/dev/null) && { adb shell input tap $xy; break; }; sleep 1; done ;;
esac
