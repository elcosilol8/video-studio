# 86 — Data series, own FFT, beat detection, A/B variants, semantic script check

Package: `core/engine/.../data/`. Pure Kotlin stdlib; the FFT is ours,
no DSP dependency. Everything is deterministic: same input, same
animation, same variant assignment, on every machine.

## Data series (`DataSeries.kt`)

Immutable time series for data-driven animation (metrics, prices, logs,
CSV). Sampling is a pure function of time with step/linear/smoothstep/
Catmull-Rom interpolation, clamped outside the range. Statistics
(min/max/mean/median/stddev/change/percent change), normalisation to a
design range, z-score, moving average, derivative per second, cumulative
sum, resampling onto a regular grid, extrema-preserving downsampling
(min/max per bucket, spikes survive), threshold crossings with
interpolated times, prominence-filtered local extrema. CSV parsing
accepts `timeMs,value` or bare values with a header line; malformed
lines throw with the line number instead of being silently dropped.

## FFT (`Fft.kt`)

Iterative Cooley–Tukey radix-2 DIT with bit-reversal; inverse via the
conjugate trick. Non-power-of-two inputs are zero-padded by
`magnitudeSpectrum`, which windows (rectangular/Hann/Hamming/Blackman/
Bartlett) and normalises by coherent gain so a full-scale sine peaks at
its amplitude. Helpers: bin↔frequency, logarithmic band aggregation
(perceptual spacing for visualisers, max per band), spectral centroid,
spectral flux (onset workhorse), dominant frequency with parabolic
sub-bin interpolation, dB conversion, band-energy ratio.

## Audio-reactive and beats (`AudioReactive.kt`)

RMS/peak/crest factor, frame-wise RMS envelope, spectral-flux onset
envelope from raw samples. Onset picking: local maxima above an
adaptive threshold (median and local mean), minimum separation keeping
the stronger peak, confidence from threshold ratio. Tempo by
autocorrelation of the centred onset envelope over 60–180 BPM lags with
a half-lag term damping octave errors; `TempoEstimate` provides the
beat grid and phase at any time. Beat quantisation snaps events only
within tolerance (sync honesty). Attack/release envelope follower turns
levels into smooth animation parameters; dB normalisation with floor/
ceiling; zero-crossing rate.

## Deterministic A/B variants (`Variants.kt`)

Assignment hashes `(experimentId, subjectId)` with FNV-1a plus a
splitmix64 finaliser into a [0,1) bucket, then walks cumulative weights:
same subject, same variant, no stored state; weight changes only move
subjects crossing a boundary; experiments are independent via the salt.
Batch production uses `variantForRender(experiment, batchSeed, index)`
so a render batch splits by weight reproducibly. Analysis: two-proportion
z-test (lift, relative lift, z, p, significance at 95%), required sample
size per variant (α=.05, power=.8), Wilson score intervals, normal CDF
via Abramowitz–Stegun erf. Factorial generation builds capped cartesian
variant matrices (hook × colour × …) with stable ids.

## Semantic script check (`SemanticScriptCheck.kt`)

Editorial gate over the number-78 semantic ledger, before rendering, on
meaning rather than pixels. Rules are explicit and configurable:
hook latency and opening-sentence length, visual hook presence, speech
pace in wpm, sentence length, unterminated speech, silence gaps
(mid-video weighted worse than intro/outro), spoken numbers requiring
matching on-screen text, call-to-action in the closing quarter,
captionability in CPS, overlapping speech, forbidden/required phrases,
and ledger health (validation issues, uncovered critical events).
Report carries findings sorted by severity/time, word count, pace, hook
time, Flesch-style reading level (vowel-group syllable heuristic,
Spanish/English), and a 0–100 score (error −15, warning −4, info −1).
Repetition analysis flags the most repeated content word.

## Verification

`DataTest` (JUnit 5): interpolation modes, stats/normalise/derivative/
cumulative, resample/downsample-extrema/crossings/extrema, CSV header
and error reporting; FFT sine peak at the right bin, IFFT round-trip,
windows/bands/centroid/flux/dB/band-energy; RMS envelope, onset
detection and 120 BPM tempo on synthetic beats, flux burst localisation,
beat quantisation; variant determinism, 50/50 and 90/10 distributions,
render seeding, z-test significance, Wilson interval, factorial cap;
script check pass on a good script and each failure rule on a bad one,
reading level ordering, repetition, pace/silence findings.
