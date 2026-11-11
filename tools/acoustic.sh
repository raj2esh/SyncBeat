#!/bin/bash
# Acoustic sync test: laptop (host) plays 1 kHz bursts, phone (guest) plays 3 kHz bursts, laptop microphone records both.
# Usage: tools/acoustic.sh [label] [phone-calibration-ms]
LABEL=${1:-run}; CAL=${2:-0}
A=~/Android/platform-tools/adb; ROOT=$(cd "$(dirname "$0")/.." && pwd); PY=/tmp/sb/venv/bin/python
cat > /tmp/sb/dev.xml <<XML
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map><boolean name="enabled" value="true" /><boolean name="observeOnly" value="${OBS:-false}" /><int name="testChannel" value="1" /><float name="testGain" value="${GAIN:-0.12}" /></map>
XML
cat > /tmp/sb/latency.xml <<XML
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map><long name="calib" value="$((CAL*1000))" /></map>
XML
$A push /tmp/sb/dev.xml /data/local/tmp/dev.xml >/dev/null; $A push /tmp/sb/latency.xml /data/local/tmp/latency.xml >/dev/null
$A shell am force-stop app.syncbeat.debug
$A shell "run-as app.syncbeat.debug cp /data/local/tmp/dev.xml shared_prefs/dev.xml; run-as app.syncbeat.debug cp /data/local/tmp/latency.xml shared_prefs/latency.xml"
$A shell "cmd media_session volume --stream 3 --set 6" >/dev/null 2>&1
(amixer -q sset Master 100% unmute; amixer -q -c 0 sset Capture 55% cap; wpctl set-volume @DEFAULT_AUDIO_SOURCE@ 0.41; wpctl set-volume @DEFAULT_AUDIO_SINK@ 1.0; wpctl set-mute @DEFAULT_AUDIO_SINK@ 0; wpctl set-mute @DEFAULT_AUDIO_SOURCE@ 0) >/dev/null 2>&1
rm -f /tmp/sb/rec_$LABEL.wav
(arecord -q -f S16_LE -r 48000 -c 1 -d ${DUR:-102} /tmp/sb/rec_$LABEL.wav 2>/tmp/sb/arecord.err &)
$ROOT/tools/realtest.sh ${PLAY:-92} /tmp/sb/click.wav 0 40000 > /tmp/sb/acoustic_run_$LABEL.txt 2>&1
sleep 14
$PY $ROOT/tools/acoustic_analyze.py /tmp/sb/rec_$LABEL.wav 3 /tmp/sb/pairs_$LABEL.csv
