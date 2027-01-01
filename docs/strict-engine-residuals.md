# Strict-engine residuals — phases 1–4

Verified against `integracion-300k` code before fixing; the
`engine2/*` model library already carried some of these ideas
(swap-aware measurement, encode pool, GC) but none of it was
wired into the real render path (`core/engine/.../render`), so
every residual below was still live where pixels are produced.

| Residual | Verdict before | Fix |
|---|---|---|
| Legacy resume (no `resume.json`) reuses on weak identity | Live: `Frames.kt` hash + count + PNG header dims; card/binary/font changes invisible, truncated PNG passed | Legacy dirs are never resumable; re-render once, gain metadata (`ChunkResumeStore`) |
| Source identity only declared dirs | Live: fonts = `FAST_COMPOSE_FONTS` + user dirs; system font change silently reused | Font identity covers XDG + system font dirs too (`defaultRenderFontDirs`) |
| Lock recovery race | Live: delete-then-recreate let two recoverers delete each other's fresh lock | OS advisory file lock held for the render + token re-read; legacy pid/age guard kept (`RenderLock`) |
| Phase 2 fingerprint incomplete | Live: no cores, ffmpeg binary hash, card/font identity, engine version, JVM vendor | `ExtendedBenchFingerprint` + digest in bench protocol + `comparabilityDiff` |
| CAS key missing account + density/size | Live: key had pixel geometry only; 270x480@4 ≡ 540x960@2, account invisible | Key v2 adds `account`, `themeAccount`, `density`, `size` (`ChunkKeyInputs`) |
| Context ±1 sub-invalidates crossfade | Live: prev/next *frame*; a chunk starting mid-cue missed the previous cue exit-crossfade draws | Cue-granular context (prev/next cue of overlapping cues) + continuity group bounds (`ChunkIr`) |
| `gc()` unwired | Live: only tests called it | `collectGarbage()` (expired pins, stale staging, orphan blobs) runs after every render; full `gc(liveKeys)` stays explicit |
| Pinning no expiry | Live: empty marker, crashed render pinned forever | Pin records pid+started, TTL expiry (legacy pins expire by mtime) |
| Phase 4 adaptive splitting opt-in | Live: `splitThresholdMs = Long.MAX_VALUE` default | Deterministic pre-split adapts partition to worker count (pure function of plan+workers). Timing-based splitting stays opt-in on purpose: hashes differ across partitions, so a wall-clock split would make pixels load-dependent |
| No encode pool | Live: one ffmpeg process after all chunks | `SegmentedEncodePool`: GOP-aligned segments encoded in parallel, stream-copy concat + narration mux; engages ≥900 frames, workers via seam (default 4) |
| Swap measurement | Live: fingerprint recorded swap total only; contaminated benches accepted | `/proc/vmstat` pswpin/pswpout delta per run; measured-run contamination invalidates the bench (`correct=false`) and is named in the protocol string |

Notes:

- CAS key v2 and the new IR shape change chunk keys: existing
  cache entries simply miss once and re-render. No migration.
- Metaballs (idea 9) untouched, per owner decision.
- Local compile was not possible in the authoring VM (no JDK);
  CI is the compile/test gate for this change.
