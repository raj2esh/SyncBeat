#!/bin/bash
# Tap the first visible node whose text/content-desc equals $1 (exact) on the connected device.  Usage: taptext.sh "Join"
A="$HOME/Android/platform-tools/adb -s ${SERIAL:?set SERIAL}"
$A shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
$A exec-out cat /sdcard/ui.xml | python3 -c '
import sys,re
x=sys.stdin.read(); t=sys.argv[1]
for m in re.finditer(r"<node[^>]*?(?:text|content-desc)=\"([^\"]*)\"[^>]*?bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"",x):
    if m[1]==t: print((int(m[2])+int(m[4]))//2,(int(m[3])+int(m[5]))//2); break
else: print("NOTFOUND")' "$1" | { read a b; if [ "$a" = NOTFOUND ]; then echo "not found: $1" >&2; exit 1; else $A shell input tap $a $b; fi; }
