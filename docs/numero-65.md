# 65 — Personaje: assets y skins

## What it is

The asset/skin half of the 2D character system. The rig/IK lane (64)
owns how bones move; this number owns what a part *is* — vector,
PNG-alpha or video-alpha source, pivot, alpha behaviour — and how skins
fill slots with parts. Poses and animation reference slots, never asset
ids, so a skin swap changes the whole look without touching animation.

Package: `com.rotalex.videostudio.core.engine.character2`
(`CharacterAssets.kt`, `Skins.kt`, `Atlas.kt`)

## Asset kinds

| Kind | Use | Notes |
|---|---|---|
| `VECTOR` | Flat shapes, icons, simple parts | Scales losslessly; palette recolour |
| `PNG_ALPHA` | Painted parts | Straight/premultiplied alpha, colour-key option |
| `VIDEO_ALPHA` | Hair sway, cloth, effects loops | Frame rate + loop mode (loop/once/ping-pong/hold) |

Each asset declares design size and a normalised pivot (the point the
rig rotates/scales around). `CharacterAssetLibrary.validate()` catches
missing sources, opaque PNG parts, raster upscaling beyond the render
scale, video frame rates that would judder against the scene rate, and
colour-key assets without a key colour.

## Alpha tooling

`AlphaAnalysis` works on packed ARGB arrays: tight content bounds,
coverage, alpha-weighted centroid, premultiply/unpremultiply,
colour-key removal with despill, alpha erosion for fringe cleanup.
Pure functions — identical in tests and in the pipeline.

## Skins

- `CharacterSlot`: named attachment point with default asset, required
  flag, draw order, tintability.
- `CharacterSkin`: slot → attachment map (offset/scale/rotation/flip/
  tint/opacity), palette swaps, hidden slots.
- `SkinStack`: layered skins (body → outfit → accessory); later layers
  override per slot, hidden slots remove.
- `SkinValidator`: unknown slots/assets, missing required slots,
  tinting non-tintable slots; `withDefaults` fills from slot defaults.
- `SkinColor`: exact + fuzzy palette swaps, tint multiply, hue rotation
  (HSL, keeps shading), brightness/contrast/saturation.
- `resolveSkinParts`: draw-ordered resolved parts with bounds.

## Atlas

`AtlasPacker` is MaxRects bin packing (best short-side fit) with
optional 90° rotation, padding, power-of-two sizing and multi-atlas
splitting. Deterministic: sprites sort by height then id, so the same
set always produces the same atlas (golden-image safe).
`trimSprite` removes transparent borders keeping reconstruction
offsets; `buildAtlasPixels` blits (handling rotation);
`extrudeEdges` bleeds edge pixels into padding against mip bleeding.
A shelf packer is kept as a comparison baseline.

## Tests

`CharacterAssetsTest.kt` — video frame selection/loop modes, library
validation, alpha bounds/coverage/premultiply/colour-key, vector
palette, skin stack override/hide, validation, hue rotation, atlas
packing (no overlap, determinism, overflow, multi-atlas, trim+build).
