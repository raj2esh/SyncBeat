#!/bin/bash
# Mirror local sources to himtenduh (build happens there). Usage: ./sync.sh
rsync -a --delete --exclude build --exclude .gradle --exclude .gradle-home --exclude .android-user-home --exclude local.properties --exclude keystore.properties \
  /home/raj/SyncBeat/ himtenduh:RJ/SyncBeat/ --exclude docs/ARCHITECTURE.md.bak
