# Design system
Process: three HTML/CSS prototypes (design/a_aurora.html, b_console.html, c_pulse.html, screenshots in docs/screenshots) were built and compared.
**Chosen: C "Pulse" for Home/Player (emotional centre: concentric rings + big type) with A's glass cards for lists and B's monospace "console" for the diagnostics screen** (real numbers, shown as data). A had an overlap bug in its hero card.
Tokens: midnight #070512, panel #14102E, violet #7C3AED, purple #A855F7, magenta #D946EF, cyan #22D3EE, pink #F472B6, ink #F3F0FF, muted #A79DCB; good/warn/bad #34D399/#FBBF24/#FB7185. Brand gradient magenta->violet->blue. Type: sans (system) for UI, monospace for measurements.
Components: AuroraBackground (3 animated radial gradients), PulseRings (reacts to the REAL measured output level), SpectrumBars (FFT of played PCM), GlassCard, GradientButton, GhostButton, Pill/QualityPill, DeviceCard, MiniPlayer, QR image.
Android implementation: Compose Canvas/Brush/InfiniteTransition. iOS: Canvas/TimelineView/materials (source only).
Visual audit cycles on the real phone (screenshots captured with adb):
1. Cycle 1: headline rendered black (text colour not inherited), stat labels truncated, translucent bottom bar showed content through it -> fixed (Surface contentColor, shorter labels, opaque bar).
2. Cycle 2: bottom-sheet titles black -> contentColor; Music tab crashed on tracks without artwork (LruCache null) -> fixed; "*" format label -> hidden; "Jvm" platform label -> "Desktop".
3. Cycle 3: player overlay translucent (Music screen ghosting through) -> opaque aurora; spectrum clipped at max (un-normalised FFT) -> normalised, real dynamics.
Reduce-motion setting calms background and rings. Not done: TalkBack pass, large-font pass, tablet/landscape layouts, dark-only (no light theme).
