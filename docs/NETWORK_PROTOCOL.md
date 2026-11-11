# Network protocol (version 1)
Transport: TCP. Frame = `[u32 length][body]`. Max frame 1 MiB; larger length prefixes close the connection.
Handshake (plaintext frames, body = `[kind][json]`): Hello{v,roomId,deviceId,name,platform,nonceG} -> Challenge{nonceH, proofH} -> Auth{proofG} -> (encrypted) Welcome{sessionId, hostDeviceId, roster, RoomState, hostNowUs, roomName}.
After Auth both sides switch to AEAD frames: `[u64 counter][ChaCha20-Poly1305(kind||payload)]`, nonce = direction||counter, AAD = counter, counters strictly increasing per direction (replay/reorder = drop + close). Sealing and writing happen under one lock (a real-device bug fixed: concurrent senders produced out-of-order counters).
Kinds: 0 = control (JSON `Msg`), 1 = audio chunk (`trackHash(8) offset(8) crc32(4) data`).
Control messages: ping/pong (t1,t2,t3), roster, setqueue, playat, pauseat, stop, mode, setvol, request (guest control, host-permission-checked), ready, status, leave, kick, want (byte range request), nodata.
Commands carry `seq` (strictly increasing per session). Guests drop duplicates/stale ones (CommandGate).
Sockets: TCP_NODELAY on the guest side (without it Nagle+delayed-ACK made round trips 225-570 ms on the real Wi-Fi; with it 10-90 ms).
