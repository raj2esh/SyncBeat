#!/bin/bash
# Two-device acoustic sync test. Usage: tools/twophone.sh HOST_SERIAL GUEST_SERIAL LABEL [GUEST_CALIBRATION_MS] [HOST_CALIBRATION_MS]
# HOST plays the 2.6 kHz channel, GUEST the 1.6 kHz channel; the laptop microphone records; dt = HOST - GUEST (ms).
H=$1; G=$2; L=${3:-run}; GC=${4:-0}; HC=${5:-0}; P=app.syncbeat.debug
A="$HOME/Android/platform-tools/adb"; ROOT=$(cd "$(dirname "$0")/.." && pwd); PY=/tmp/sb/venv/bin/python
mk() { cat > /tmp/sb/p_$1.xml <<XML
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>$2</map>
XML
}
mk hostdev '<boolean name="enabled" value="true" /><boolean name="observeOnly" value="false" /><int name="testChannel" value="1" /><float name="testGain" value="0.12" />'
mk guestdev '<boolean name="enabled" value="true" /><boolean name="observeOnly" value="false" /><int name="testChannel" value="0" /><float name="testGain" value="0.12" />'
mk hostlat "<long name=\"calib\" value=\"$((HC*1000))\" />"; mk guestlat "<long name=\"calib\" value=\"$((GC*1000))\" />"
setup() { s=$1; role=$2; $A -s $s shell am force-stop $P; $A -s $s shell pm grant $P android.permission.POST_NOTIFICATIONS 2>/dev/null
  $A -s $s shell "run-as $P mkdir -p shared_prefs"
  for f in dev lat; do $A -s $s push /tmp/sb/p_${role}${f}.xml /data/local/tmp/p_${f}.xml >/dev/null; done
  $A -s $s shell "run-as $P cp /data/local/tmp/p_dev.xml shared_prefs/dev.xml; run-as $P cp /data/local/tmp/p_lat.xml shared_prefs/latency.xml"; }
setup $H host; setup $G guest
$A -s $H shell "run-as $P rm -f files/library.json; run-as $P rm -rf files/music; run-as $P mkdir -p files/music"
$A -s $H push /tmp/sb/tone/Sync_Test_Tone.wav /data/local/tmp/Sync_Test_Tone.wav >/dev/null; $A -s $H shell "run-as $P cp /data/local/tmp/Sync_Test_Tone.wav files/music/Sync_Test_Tone.wav"
$A -s $H shell am start -n $P/app.syncbeat.MainActivity --es debug_import /data/data/$P/files/music >/dev/null; sleep 8
SERIAL=$H $ROOT/tools/taptext.sh "Create a room"; sleep 2; SERIAL=$H $ROOT/tools/taptext.sh "Create room"; sleep 5
$A -s $H shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1
CODE=$($A -s $H exec-out cat /sdcard/u.xml | grep -oE 'text="[A-Z0-9]{4}-[A-Z0-9]{4}"' | head -1 | tr -d '"' | sed 's/text=//; s/-//'); echo "host room code: $CODE"
$A -s $G shell am start -n $P/app.syncbeat.MainActivity >/dev/null; sleep 5
SERIAL=$G $ROOT/tools/taptext.sh "Join a room"; sleep 6; SERIAL=$G $ROOT/tools/taptext.sh "Room code"; sleep 1; $A -s $G shell input text $CODE; sleep 1
SERIAL=$G $ROOT/tools/taptext.sh "Join"; sleep 12
$A -s $G logcat -d -s SyncBeat | grep "sync q=" | tail -1 | sed 's/.*sync q=/guest: /' | cut -c1-140
amixer -q -c 0 sset Capture 55% cap; wpctl set-volume @DEFAULT_AUDIO_SOURCE@ 0.41 >/dev/null 2>&1; wpctl set-mute @DEFAULT_AUDIO_SOURCE@ 0 >/dev/null 2>&1; rm -f /tmp/sb/rec_$L.wav; (arecord -q -f S16_LE -r 48000 -c 1 -d ${DUR:-108} /tmp/sb/rec_$L.wav 2>/dev/null &); sleep 1
SERIAL=$H $ROOT/tools/taptext.sh "Music"; sleep 2; SERIAL=$H $ROOT/tools/taptext.sh "Sync Test Tone"; echo "playing; recording ${DUR:-108}s"
until [ -s /tmp/sb/rec_$L.wav ] && ! pgrep -x arecord >/dev/null; do sleep 3; done
WIN=0.245 $PY $ROOT/tools/acoustic_analyze.py /tmp/sb/rec_$L.wav 3 /tmp/sb/pairs_$L.csv 2>&1 | tail -8
$A -s $G logcat -d -s SyncBeat | grep -E "session ended" | tail -2
