#!/bin/bash
# Run gradle on himtenduh: ./gw.sh <gradle args>   (log in ~/RJ/SyncBeat/logs/last.log)
ssh himtenduh "source ~/RJ/SyncBeat/env.sh; cd ~/RJ/SyncBeat && gradle --console=plain $* > logs/last.log 2>&1; echo exit=\$?; grep -E '^(e|w): |FAILED|BUILD|tests completed|error:' logs/last.log | head -60"
