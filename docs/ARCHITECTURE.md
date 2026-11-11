# Architecture
```
shared/ (Kotlin Multiplatform: jvm + android + ios targets; iOS targets are not buildable on Linux)
  core/      monotonic clock, secure random, byte codecs
  security/  SHA-256/HMAC/PBKDF2/ChaCha20-Poly1305 (pure Kotlin, RFC vectors), pairing + handshake, join-rate limiter
  protocol/  Msg (kotlinx-serialization JSON), frame cipher (AEAD, replay counters), audio chunk (CRC32)
  sync/      ClockEstimator (offset+drift+uncertainty), SyncQualityRater, ProbeSchedule
  playback/  Timeline, CommandGate, StartPlanner, DriftController, LatencyProfile
  audio/     RangeSet, ChunkPlanner, MusicSource registry
  net/       FrameConnection + TCP transport (ktor-network), RoomDiscovery interface
  room/      HostSession, GuestSession, SyncPlayer, PlayerPort/TrackSource/TrackBuffer interfaces
androidApp/  Compose UI, ExoPlayerPort, NSD+beacon discovery, library, foreground service, SessionManager
desktopPeer/ JVM host/guest with a javax.sound WAV port (test peer used for LAN + acoustic tests)
iosApp/      SwiftUI + AVAudioEngine + Bonjour source (unverified)
```
Platform audio output and discovery are native; protocol, security, clock sync, scheduling and drift logic are shared and unit-tested.
Transport abstraction: `FrameConnection` (send/receive/close/status) and `RoomDiscovery` (discoverRooms/advertiseRoom). `HostSession`/`GuestSession` only talk to these.
The host is the reference clock. Every playback command (PlayAt/PauseAt/Stop) has a session-wide strictly increasing sequence number and a host-time start; guests convert it with their own clock estimate. Seek = a new PlayAt; late joiners adopt the timeline from the Welcome message.
