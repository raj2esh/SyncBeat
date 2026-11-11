#!/bin/bash
for p in $(pgrep -f "syncbeat.deskto[p].MainKt"); do kill $p 2>/dev/null; done
