#!/bin/bash
# Real laptop(host) <-> phone(guest) test over the LAN. Usage: tools/realtest.sh [seconds] [wav] [channel] [latency-us]
SECS=${1:-40}; WAV=${2:-/tmp/sb/click.wav}; CH=${3:-0}; LAT=${4:-40000}
A=~/Android/platform-tools/adb; ROOT=$(cd "$(dirname "$0")/.." && pwd)
$(dirname "$0")/killhost.sh; sleep 1
(setsid sh -c "echo \$\$ > /tmp/sb/host.pid; exec $ROOT/tools/desktop/bin/desktopPeer host --wav $WAV --channel $CH --latency-us $LAT --name Laptop --auto-after 1" > /tmp/sb/host.log 2>&1 &)
sleep 6; URI=$(grep ROOM_URI /tmp/sb/host.log | cut -d' ' -f2)
$A shell am force-stop app.syncbeat.debug; $A logcat -c
$A shell "am start -a android.intent.action.VIEW -d '$URI' app.syncbeat.debug" >/dev/null; sleep 3; $(dirname "$0")/taptext.sh Join
sleep $SECS
echo "--- host log"; grep -E "EVENT|AUTOPLAY" /tmp/sb/host.log; tail -2 /tmp/sb/host.log
echo "--- phone"; $A logcat -d -s SyncBeatPlayer SyncBeat | grep -v "sync q=" | head -14; $A logcat -d -s SyncBeat | grep "sync q=" | awk 'NR%6==1' | tail -8
