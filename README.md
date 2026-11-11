# SyncBeat
**One music session. Multiple phones. One synchronized listening experience.**
Create a room, join with a code/QR, the host streams its own music files to every phone, and all phones start and stay together.
Local-network only: no account, no cloud, no ads. Kotlin Multiplatform shared engine + native Android (Compose) app + JVM desktop test peer + iOS source (unverified).

![home](docs/screenshots/01_home.png) ![room](docs/screenshots/03_room_host_qr.png) ![player](docs/screenshots/05_player.png) ![devices](docs/screenshots/06_devices_live.png)

## Status (be skeptical of anything not in the "verified" columns)
| Feature | Implemented | Unit tested | Integration tested | Physical device | Acoustically measured | Not yet verified |
|---|---|---|---|---|---|---|
| Rooms: create/join/leave/close, code + QR + deep link | yes | yes | yes (real TCP, simulated devices) | yes: vivo<->Samsung phone-to-phone, laptop<->phone | n/a | QR scanning on camera, iOS |
| Authenticated encrypted sessions (PBKDF2 pairing, mutual proof, ChaCha20-Poly1305, replay protection) | yes | yes (RFC vectors) | yes | yes | n/a | independent security review |
| Discovery: mDNS/NSD + UDP beacon | yes | - | - | beacon phone->laptop verified; NSD advertised but not cross-verified | n/a | NSD resolve across vendors, Bonjour (iOS) |
| Clock sync (4-timestamp, robust estimator) | yes | yes (noise, spikes, drift, asymmetry) | yes | yes: min RTT 14-17 ms, bound +-6.5-8.5 ms | indirectly | >2 devices, hotspot |
| Scheduled start | yes | yes | yes | yes | +-7 ms run-to-run start jitter (laptop-phone); two phones: constant offset, 0.28 ms jitter | calibrated two-phone run |
| Drift handling (baseline-relative slew/seek) | yes | yes (incl. real-phone noise shape) | yes | yes | offset flat to ~1 ms over 40-90 s | long (>10 min) sessions, battery |
| Host->guest file streaming + hash verification | yes | yes | yes | yes (7 MB over Wi-Fi) | n/a | large libraries, packet-loss Wi-Fi |
| Reconnect with backoff + resume | yes | yes | yes (forced drop) | one natural drop observed pre-fix | n/a | Wi-Fi roaming, Doze |
| Playback controls (play/pause/seek/next/prev/repeat/shuffle/volume/queue) | yes | partly | yes | play/auto-advance verified | n/a | guest-control permission UI |
| Real-audio visualiser (FFT of played PCM) | yes | - | - | yes | n/a | |
| Android UI (5 tabs, mini + full player) | yes | - | - | yes (screenshots) | n/a | automated UI tests (none), other screen sizes, TalkBack |
| Desktop JVM peer (WAV) | yes | - | - | yes | used as acoustic reference | |
| iOS app | source only | - | - | **never compiled** | - | everything |
| Wi-Fi Direct, Bluetooth-assisted setup, hotspot automation | **not implemented** | | | | | |
| Online music providers | **not implemented** (documented) | | | | | |
| Largest group tested | 24 simulated guests (one JVM, loopback); **2 real phones (+ the laptop as a third device in other tests)** | | | | | |

Start with docs/ARCHITECTURE.md, docs/TEST_REPORT.md and docs/ACOUSTIC_TEST_REPORT.md.
