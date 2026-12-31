# Número 56 — Escenas y layers: modelo, invalidación por hash y cap anti-After-Effects

## Conclusión

Una escena es un árbol de layers tipados; **una card es un layer más**, no un
concepto especial del motor. Todo es inmutable: cada edición produce una
escena nueva, lo que habilita undo/redo, diff e invalidación por hash sin
estado oculto. Un presupuesto de complejidad (cap) mantiene las escenas en
tamaño preset y renderizables, con score y sugerencias concretas.

## Modelo

- `Scene`: canvas, fps, duración en frames, fondo, layers bottom-to-top,
  markers. Fábricas Reel 1080×1920, landscape y square.
- `Layer`: id estable, `kind`, nombre, transform, opacidad, blend mode,
  visible/locked, `LayerTiming` (start/end/in-point/stretch), props tipadas
  (`LayerValue`: Num/Str/Bool/Color/Vec/Rect/listas), children (solo
  contenedores), effects, masks, track matte, tags.
- `EffectInstance`: kind + parámetros numéricos por nombre + enabled.
- `MaskSpec`: path en espacio local + modo (Add/Subtract/Intersect/
  Difference) + feather + invert + opacidad.
- `MatteSpec`: layer fuente + Alpha/Luma (invertidos incluidos).
- Propiedades animadas: `AnimatedFloat/Vec2/Color/Transform` con keyframes,
  27 easings, extrapolación Clamp/Loop/PingPong/Extend, bake, derivada,
  simplificación de keyframes redundantes, envelopes fadeInOut/slideIn/popIn/
  kenBurns.

## Operaciones de árbol (`SceneGraph`)

flatten con posición (padre/profundidad/índice), find/pathTo/ancestors/
descendants, add/remove/update/map, move con rechazo de ciclos y de padres
no-contenedor, bringForward/sendBackward, duplicate con ids frescos,
diff por identidad + hash de subárbol (added/removed/changed/unchanged).

## Composición (`SceneComposer` + `LayerCompositor`)

- `SceneComposer.compose(scene, frame)` baja el árbol a display list en orden
  canónico: fondo, layers bottom-to-top; por layer transform → clip de
  máscaras → contenido → hijos. Opacidad/blend de grupo vía alpha layer.
- Cada kind tiene lowering propio: card (fondo, borde, sombra, hijos con
  padding), lower-third con barra de acento, texto con wrap, caption/badge
  medidos, imagen/video con fit cover/contain/fill y placeholder, shapes,
  gradientes, patrones (dots/grid/checker/diagonal con tope de marcas),
  partículas deterministas con semilla y deriva por frame, shader por nombre
  (waves/rings), chart barras/línea con labels, iconos vectoriales, divider,
  progress bar, adjustment → backdrop ops, light radial en Screen,
  visualizador de audio determinista.
- `LayerCompositor.renderScene` es la ruta de referencia exacta: renderiza
  layer por layer para dar semántica precisa a efectos (blur/glow/outline/
  color…), máscaras con feather, track mattes (la fuente directa encima se
  consume y no se dibuja, convención AE), grupos de aislamiento y
  adjustments sobre el backdrop acumulado.
- Bounds por layer en espacio de escena, hit-test topmost, opacidad efectiva
  con ancestros, layers visibles por frame.

## Invalidación por hash

- `StableHash` FNV-1a; `layerHash` cubre solo lo que afecta píxeles (kind,
  transform, opacidad, blend, timing, props ordenadas, efectos, máscaras,
  matte, visibilidad; nombre/tags/locked quedan fuera a propósito).
- `subtreeHash` propaga: un hijo que cambia marca a sus ancestros.
- `InvalidationEngine.compute(old, new, frame)`: ids cambiados/agregados/
  removidos + rects sucios mergeados desde los bounds de ambos lados.
  Redraw completo solo ante cambio de canvas/fondo o involvement de
  adjustment/matte (dependencia de backdrop).
- `DirtyTracker` para edición interactiva (marcar, propagar a ancestros,
  consumir región mergeada o full-redraw).
- `LayerRenderCache` LRU con clave (layer, hash de subárbol, frame, canvas)
  y estadísticas hit/miss/eviction.

## Cap anti-After-Effects (`ComplexityAnalyzer`)

Presupuestos por preset (Reel/thumbnail/hero): máximo de layers, profundidad,
hijos por grupo, efectos por layer y totales, máscaras, partículas totales,
adjustments, blend layers, anidamiento de precomps, text layers y score.

- Score ponderado por kind (video/shader/adjustment pesan más que solid),
  efectos, máscaras, mattes y partículas; grado A–F contra el límite.
- Violaciones duras + warnings al 80% + sugerencias accionables ("merge
  static layers into a precomp", "combine grades into one adjustment"…).
- `estimateFrameCost` y `heaviestLayers` para simplificar con datos.

La intención: que una escena no pueda crecer hasta volverse inmantenible sin
que el sistema lo diga en el momento, con el número y el arreglo.

## Validación, codec, timeline, historia

- `SceneValidator`: ids duplicados, schema de props, timing fuera de escena,
  texto vacío/tiny, fuentes faltantes, contenedores vacíos, chart sin datos,
  matte/mask rotos, parámetros de efectos fuera de rango, orden de escena y
  presupuesto. Diagnósticos con código estable, severidad y fix.
- `SceneCodec`: formato texto canónico versionado, una línea por registro,
  indentación por profundidad, props ordenadas; round-trip exacto
  (hash de escena idéntico) y diff-friendly en git.
- `Timeline`: trim/slip/stretch/in-point, split de layer, markers, timecode
  HH:MM:SS:FF ida y vuelta, snap a markers/bordes, overlaps, gaps, retime.
- `SceneHistory`: undo/redo con labels, transacciones (un drag = un paso),
  rollback, capacidad acotada. `Selection` con toggle/range/kind/tag/invert.
  `SceneCommands` produce pares (escena, label) listos para la historia.

## Límites declarados

- Precomp referencia otra escena por id; la resolución entre escenas es del
  host (los hijos inline se componen si están presentes).
- Cámara es dato de parallax (zoom/focal), no proyección 3D completa.
- El lowering display-list aproxima máscaras Subtract/Difference; la ruta
  exacta es `LayerCompositor`.
