# Drift correction (and why it is baseline-relative)
Measured on the real phone (observe-only mode, corrections disabled): ExoPlayer's reported position is a **sawtooth of +-100 ms with a static bias of ~100 ms**, yet the sound itself (microphone recording) stayed **constant to 0.5 ms for 43 s**. A closed loop on the absolute sensor made things worse: the acoustic offset ramped -12 -> -89 ms in 10 s.
Design that came out of the measurement:
1. The coordinated start aligns the device open-loop (accurate).
2. The first 20 s of position readings define "aligned" (the baseline); the sensor's static bias cancels.
3. After that only CHANGES from the baseline are corrected, on a 24 s windowed trimmed mean (zero-mean sawtooth averages out), with detrending of the controller's own corrections (no lag/overshoot).
4. |error| < 10-20 ms: nothing (no audible artefacts). 20 ms .. 200 ms: gentle speed change, +-1.5% max, 5 s horizon, pitch-preserving time-stretch. > 200 ms for two evaluations: one seek (true expected position), speed reset to 1.0, re-baseline. Never more than one seek per 3 s.
Unit tests include the sawtooth shape, a genuine offset hidden in it, a static sensor bias, bad single readings, bounds on speed, and a 150 ppm crystal with noise.
Limits: it cannot see acoustic offsets (speaker path); changes inside the first 20 s are baked into the baseline; devices with better position sensors could use shorter windows (a lower-level AudioTrack.getTimestamp path is the next improvement).
