# Device discovery
Implemented (Android): (1) mDNS/NSD service `_syncbeat._tcp` with TXT keys rid, rn, hn, v; (2) UDP broadcast beacon on port 47474 every 1.5 s with the same data, also listened for. A multicast lock is held while discovering.
Verified: a phone advertised a room and the laptop (no mDNS stack) discovered it from the beacon, then joined with the typed code (`desktopPeer guest --discover CODE`).
Not verified: NSD resolution across vendors/iOS Bonjour; routers with client isolation block both mechanisms - fall back to QR/link/typed code and a phone hotspot.
Join paths: nearby list + 8-character code, QR (Google code scanner UI, no camera permission) or `syncbeat://join/<roomId>/<code>?h=<ip>&p=<port>` deep link (confirmation sheet, never auto-joins).
Preferred connection order the app can actually achieve: shared Wi-Fi, host hotspot (user enables it in system settings), Ethernet. **Not implemented:** Wi-Fi Direct, Bluetooth-assisted discovery, automatic hotspot creation/Wi-Fi joining (the OS requires user interaction; the app explains this).

Verified phone-to-phone (vivo host, Samsung guest): the Samsung found the room automatically (NSD and/or beacon) and joined. Network binding: while in a room the app requests the Wi-Fi/Ethernet network (no internet capability needed), keeps it up and binds the process to it; without this a phone whose Wi-Fi has no internet routes traffic over mobile data and cannot reach LAN peers.
