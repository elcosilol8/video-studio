# Strict engine phases 1-4 replacement + hybrid-F wave 1

Status: implemented on branch `integracion-motor-f` over
`integracion-300k`. No registry number is closed by this
delivery; closure needs merge + green CI on the exact SHA in
the real repo + verification.

## Phases 1-3 replacement (the 8 verified defects)

1. Legacy resume: directories without `resume.json` are never
   reused (truncated-after-header PNG included); they
   re-render once and gain metadata.
2. CAS key v2 includes `account`, `themeAccount` and `slug`.
3. CAS key includes `density` and `size` as separate factors.
4. Chunk IR context is exact: previous cue (exit crossfade +
   `previousCardId`), next cue (`nextCardId`) and the whole
   continuity group of every overlapping cue.
5. Bench runs with CAS disabled; `cache_hit` is reported per
   chunk in samples and CSV.
6. Fingerprint is collected after creating the work dir,
   ffmpeg version includes build/configuration lines, encoder
   threads are declared not-fixed, and p99 is reported only
   with >= 100 samples (otherwise declared not produced).
7. GC is wired in production via per-job live-key
   registration; pinning is per job with pid + expiry, so a
   crashed job cannot block eviction forever and concurrent
   jobs cannot unpin each other's keys.
8. Stale-lock recovery renames the stale lock atomically
   aside and verifies its content before creating the new
   lock; a racing recoverer's live lock is never deleted.

Font identity remains declared-directory identity; pinning
system fonts stays Phase 6.

## Phase 4 deviations

1. Timing-adaptive splitting is replaced by a canonical
   GOP-aligned partition (60-frame units) shared by sequential
   and parallel renders; hashes cannot depend on durations.
2. Encode runs on its own scheduler pool (`ChunkPool.ENCODE`),
   never the calling thread.
3. Parallelism bench requires swap = 0 or an explicit
   non-baseline declaration. Reservations learn real PNG
   bytes per frame instead of raw RGBA estimates.

## Hybrid-F wave 1 (54, 57, 72-draft; 55 gate)

- 54: encoded segments in CAS on the GOP grid, keyed by frame
  hashes + encode identity, stream-copy concat + narration
  mux, wired into `RenderVideoService` (workspace default).
- 57: rawvideo pipe encode (`FfmpegEncoder.encodeRawPipe`)
  with decode+pipe wall time reported for the PNG-fraction
  gate; not the default path until that measurement is taken
  on a real render.
- 72: draft segment rung (half scale, CRF 28, veryfast) with
  its own segment identity.
- 55: in-process raster stays behind its spike gate
  (`spike/cmp-render`); no production migration without the
  ms/frame number. The segment/encode wiring above does not
  depend on it.

## Character 64-67 and SFX

- `CharacterPreset` + Kotlin DSL: rig/skins/lip-sync/
  behaviours evaluated as deterministic `seek(frame)` into a
  renderer-ready draw list, with preset-contract card params.
- SFX (9A): short semantic effects (click/pop/blip/whoosh)
  placed at cue events, density-capped, mixed under the
  narration at exact samples without changing duration;
  workspace default on.

Idea 9 (metaballs) is untouched, per decision 6B.
