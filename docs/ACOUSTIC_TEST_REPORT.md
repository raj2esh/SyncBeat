# Acoustic synchronization test
Setup: laptop host (JVM peer, built-in speakers, plays the 1.6 kHz channel only) and the vivo V2312 phone (ExoPlayer, plays the 2.6 kHz channel only, output scaled to avoid clipping), laptop internal microphone, 48 kHz mono recording, 90 s track, 500 ms beat period, Wi-Fi LAN. Devices were close to the microphone at unmeasured, unequal distances (1 m = 2.9 ms), so absolute offsets include an unknown constant; what the test measures reliably is stability over time and run-to-run repeatability. Analysis: bandpass + Hilbert envelope per tone, per-beat cross-correlation, outlier rejection (tools/acoustic_analyze.py).
| Run | Config | paired beats | dt = phone - laptop |
|---|---|---|---|
| o1 | controller OFF (observe-only), calibration 0 | 65 | median -30.3 ms, std 0.49, trend -0.010 ms/s over 43 s |
| c1 | baseline controller ON, calibration 0 | 42 | -23.1 ms, std 0.81, trend -0.020 ms/s over 56 s |
| cal-6 | calibration -6 ms | 22 | -5.1 ms, std 0.90, trend -0.020 ms/s over 75 s |
| c2 / c3 | calibration -23 ms | 10 / 24 | +20.7 (std 0.6) / +20.0 (std 1.2) |
| cal-12 | calibration -12 ms | 33 | unreliable (std 39: detection/pairing failure) |
Earlier (absolute-sensor controller): dt ramped -12 -> -89 ms in 10 s and jumped +59 ms on a seek; this is what motivated the redesign.
Conclusions: (1) once started, the two devices stay acoustically aligned to about +-1 ms for 40-90 s with the baseline controller; (2) start alignment varies about +-7 ms between runs; (3) a constant device offset exists (~25 ms here) and calibration moves it, but not linearly, so it must be tuned against measurements; (4) no run exceeded one minute of analysable beats, many beats were rejected for low SNR (the laptop's speaker is quiet next to the phone) - sample sizes are small; (5) only one phone model and one laptop were tested, so no device-combination matrix exists. Software "Excellent" never implies this acoustic result.
Reproduce: `tools/acoustic.sh LABEL CALIBRATION_MS` (needs adb, arecord, numpy/scipy venv at /tmp/sb/venv, the desktop peer; sets mic/speaker volumes with amixer/wpctl).


## Two real phones (2026-11-09 evening)
Setup: **vivo V2312 (Android 15) hosting** and **Samsung SM-S731B (Android 17) as guest**, same Wi-Fi (172.16.1.0/24, no internet on the router), the Samsung discovered the room automatically and joined with the typed code. Both phones played the 90 s stereo test tone, one channel each through the app's test-channel mixer (vivo 2.6 kHz, Samsung 1.6 kHz, output scaled to avoid clipping), laptop microphone recording, 500 ms beats. Analysis window +-245 ms (the most a 500 ms beat can resolve).
| Run | Config | beats | dt = vivo - Samsung |
|---|---|---|---|
| 2p1 | calibration 0 on both | 167 paired (88 kept after outlier rejection) | **-110.7 ms median, std 0.28 ms, jitter p95 0.34 ms, trend +0.001 ms/s over 46 s**; first 10-51 s constant at -119 ms, one 8 ms step near 52 s (a controller correction), then constant at -111 ms |
| 2p2 | Samsung calibration +111 ms | invalid | the Samsung dropped off USB (adb offline) during the run; only 45 of ~216 beats were detected; **not used** |
Reading: (1) two different manufacturers/Android versions held acoustic sync to ~0.3 ms jitter for the whole run; (2) a static speaker-path offset of ~111 ms exists between these two phones (the Samsung is later) which only calibration can remove; (3) the calibrated verification run was NOT completed, so it is unproven that +111 ms cancels it (earlier single-phone data showed the calibration mapping is not linear); (4) one run, one pair of phones, one network.
The phone UI labelled the Samsung "Unsynchronized"/"Recovering" during this run because it displayed raw position readings (+-100-200 ms sawtooth); the label now uses the filtered, baseline-relative error (fixed, not re-measured on the Samsung).


## Phone + tablet (vivo V2312 Android 15 host, Lenovo TB336FU tablet Android 16 guest, same Wi-Fi), 6 runs
Same method as above (vivo = 2.6 kHz, tablet = 1.6 kHz, laptop microphone). dt = vivo - tablet; a negative value means the tablet's sound is later. Four runs were unusable for reasons unrelated to sync: tab1/tab2 (both devices' music volume had been left at 0 / muted, recording near silent; found by checking `dumpsys audio`), tab5 (only 17 beats detected, garbage), and the earlier Samsung run 2p2 (device unplugged).
| Run | tablet calibration | beats kept | dt (median) | std | trend |
|---|---|---|---|---|---|
| tab3 | 0 ms | 50 | **-11.27 ms** | 0.68 ms | +0.010 ms/s over 78 s |
| tab4 | +11 ms | 79 | **-54.0 ms** | 0.38 ms | -0.008 ms/s over 54 s |
| tab6 | +11 ms | 134 | **-7.40 ms** | 0.33 ms | +0.002 ms/s over 89 s |
**Findings.** (1) Within a run the two devices stay aligned to 0.3-0.7 ms jitter with essentially zero drift for 54-89 s, for a phone/tablet pair of different makers and Android versions. (2) The offset at which they *start* is not reproducible: with identical settings (+11 ms) two runs landed at -54.0 and -7.4 ms, a 47 ms spread; so a static calibration cannot be validated or relied on. (3) Therefore the honest accuracy claim is: tight once running, but start alignment can be off by tens of milliseconds, and the app has no way to see or correct it because the position sensor it can read is +-100 ms noisy. (4) Three usable runs, one device pair; no statistics beyond that.
**What would fix it (not done):** a precise audible-position source (AudioTrack.getTimestamp through a custom audio sink, or a lower-level AudioTrack player) so the start offset becomes measurable and correctable in the field; or a per-session acoustic/tap calibration.
