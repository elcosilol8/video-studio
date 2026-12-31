# 54 — Segmentos encodeados en CAS alineados a GOP 60

## Idea
La timeline se corta en segmentos independientes cuyos bordes caen en la
grilla GOP (60 frames por defecto). Cada segmento empieza con keyframe,
se encodea/cachea/reemplaza solo, y el archivo final es una concatenación
stream-copy sin re-encode.

## Piezas
- `SegmentPlanner`: plan puro, snap de scene cuts/markers a la grilla,
  min/max de segmento, split/merge, replan de cola conservando bordes.
- `Sha256`: SHA-256 propio (FIPS 180-4), streaming, framing por longitud.
- `CasKeys`: identidad del segmento = hash de escena, rango, canvas,
  encode, versión de engine; raíz Merkle del manifiesto + pruebas de
  inclusión.
- `SegmentManifest`: manifiesto canónico serializable, diff/reuso por
  (rango, clave), completitud ponderada por frames.
- `ConcatPlan`: precondiciones de stream-copy validadas como datos
  (keyframe inicial, parámetros idénticos, continuidad, alineación GOP)
  y comando ffmpeg como vector de argumentos.
- `SegmentInvalidation`: blast radius por tipo de cambio
  (local / desde-rango / global / ninguno), guard frames, lookup CAS.
- `EarlyCutoff`: bytes idénticos cortan la propagación; clave idéntica
  corta incluso el encode.
- `DraftSegments`: draft real (mismo rango/GOP, menor resolución/calidad,
  clave CAS propia), preview mixta final/draft honesta.
- `SegmentVerification`, `LocalCasLayout` (shard + evicción LRU con pins),
  `AudioSegmentPlan` (muestras exactas, priming AAC, loudness),
  `SegmentScheduler` (longest/playhead/timeline), `SegmentExportPlan`
  (go/no-go de export).

## Invariantes
- Bordes interiores siempre en la grilla GOP; segmentos contiguos sin huecos.
- La clave CAS cambia si cambia cualquier entrada que altere los bytes.
- Reuso solo si rango y clave sobreviven; concat solo con manifiesto completo.
- Un draft nunca es placeholder: es un segmento encodeado reproducible.

## Verificación
Tests JUnit5 en `core/engine/src/test/.../segments/`: vectores SHA-256
conocidos, invariantes de plan para múltiples totales/GOP/fps, Merkle,
codec de manifiesto con tampering, invalidación por cada `ChangeKind`.
