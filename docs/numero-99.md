# Número 99 — Motores de movimiento 11–36 (paquete `motion2`)

## Alcance

Completa las ideas 11–36 del registro de movimiento como motores puros
deterministas `seek(t)`: tipografía cinética (11–15), datos animados
(16–19), partículas y física (20–24), transiciones y cámara (25–28),
íconos y estilos (29–32) y efectos de superficie (33–36). No toca la
idea 9 (metaballs), ni los 500 presets, ni Lutter, ni paquetes ajenos.

## Contrato de diseño

- Todo motor visual es función pura del tiempo: `frameAt(t)` devuelve un
  `MotionFrame` con comandos `DrawCommand` agnósticos del renderer
  (rect, polígono, polilínea, círculo, elipse, arco, texto, clip).
- Coordenadas normalizadas: origen arriba-izquierda, x a la derecha,
  y hacia abajo; la unidad la elige el caller (típico: dp en card
  270×480). El backend Compose/Skia traduce comandos a `Canvas`.
- Determinismo total: sin reloj de pared ni aleatoriedad sin semilla.
  RNG propio SplitMix64 (`Rng`), hash posicional (`hash01`), ruido
  valor/fBm/simplex/curl con semilla. `MotionFrame.contentHash()` permite
  verificar que el mismo `t` produce el mismo frame, en cualquier orden
  de seek (hacia adelante o hacia atrás).
- Física en forma cerrada cuando se puede (confeti con drag analítico,
  precipitación, pila con serie de rebotes, órbitas, malla de resortes
  analítica) y re-simulación con timestep fijo cuando no (boids con
  caché por step, invalidada si el seek retrocede).
- Medición de texto detrás de la interfaz `TextMetrics`; `ApproxMetrics`
  es el stand-in determinista para tests standalone. En producción el
  backend inyecta métricas reales de Skia/Compose sin tocar los motores.

## Archivos

Ruta: `staging/core/engine/src/main/kotlin/com/rotalex/videostudio/core/engine/motion2/`

| Archivo | Ideas | Contenido |
|---|---|---|
| `MotionCore.kt` | base | Vec2/Rect2/Rgba/HSV, comandos, easings, spring cerrado, RNG, ruido, Bézier con arc-length, Catmull-Rom, stagger, keyframes, beat grid, seek clock, rampas de color, ticks |
| `Typography.kt` | 11–15 | keyword anclada a voz, reveal con máscara sólida/outline, split + scramble/decode, texto en path, typewriter terminal con tintado, karaoke, wave, marquee, contador, headline, quote card y countdown en `DeepeningVisual.kt` |
| `DataViz.kt` | 16–19 | escalas lineal/log/sqrt/band, interpolación monótona Fritsch–Carlson, barras/stacked/línea/área/multi/donut/radar, gauge, reloj polar, draw-on (check/cruz/flecha/ruta), carrera/ranking, waterfall, heatmap, funnel, slope |
| `DeepeningVisual.kt` | 16–36 | treemap squarified, sankey con flujo, scatter/bubble con tendencia y correlación, candlestick + media móvil, box plot con outliers, flip mosaico, page curl, neón con flicker, humo, chispas, ribbon trail |
| `ParticlesPhysics.kt` | 20–24 | confeti balístico cerrado + cañones, precipitación (nieve/lluvia/brasas/pétalos), caída con squash y pila, Lissajous/órbitas fake-3D/espirografo, partículas que forman palabra (fuente bitmap 5×7), boids, malla de resortes, fuegos artificiales, burbujas, pozo gravitatorio |
| `TransitionsCamera.kt` | 25–28 | wipe direccional/diagonal, iris, cortina, split, persianas, checker, clock/star wipe, disolución por píxeles, wave wipe, cobertura por muestreo, flip/tilt 2.5D + light sweep, túnel de anillos, starfield, dolly-zoom fake, `Camera2D` (Ken Burns/handheld/shake), morph de tema y de formas con alineación cíclica, parallax |
| `IconsStyles.kt` | 29–32 | 38 íconos propios dibujados en grilla 24×24 (idioma Lucide/Feather, código propio), draw-on/pop, grilla de íconos, estilos chalk/line-art/cómic/neón/lápiz/marcador, halftone, hatch, panel de cómic, pizarra, isométrico falso (proyector, escena, barras, ciudad), presentador vectorial genérico con gestos/expresiones/parpadeo/habla |
| `SurfaceEffects.kt` | 33–36 | glitch RGB/slices/bloques/scanlines, viñeta, grano de película, spotlight, lupa, reflejo con bandas y ripple, shimmer/skeleton, split-flap numérico y de palabras, odómetro |
| `MotionComposer.kt` | 25–28 + integración | timeline secuencial que encadena clips `seek(t)` con transiciones, capas con alpha/offset/escala, contact sheet, exportador SVG para previews, QA de frames (bounds, flash, congelado, contraste WCAG) |
| `PresetCatalog.kt` | 11–42 | registro de presets con IDs estables, categoría, idea, duración y render demo; validación de unicidad |

## Integración en el repo

1. Copiar el paquete `motion2` tal cual: no depende de ningún otro
   paquete del repo (standalone verificado compilando solo).
2. El renderer traduce `DrawCommand` a Compose `Canvas`/`DrawScope`:
   `Rect/Polygon/Polyline/Circle/Ellipse/Arc` → `drawPath/drawCircle/…`,
   `Text` → `drawText` con la fuente del tema, `Clip/Restore` →
   `clipPath`. El orden de comandos es el orden de pintado.
3. Para presets en cards: `MotionPresetCatalog.byIdea(n)` /
   `byCategory(...)`; cada preset expone `frameAt(t)` demo con datos de
   ejemplo; en producción se instancia el motor con datos reales.
4. Texto real: implementar `TextMetrics` sobre `TextMeasurer` de Compose
   y pasarlo a los motores tipográficos que lo aceptan.

## Librerías (regla librerías-primero)

No se adoptó ninguna dependencia externa en el código compilado.
Justificación: estos motores son matemática pura `seek(t)` sobre
comandos propios; las librerías Kotlin/KMP candidatas (p. ej. Vico para
charts, Apache-2.0, según el registro de ideas) resuelven UI interactiva
con estado, no frames deterministas seekables para render de video, y
acoplarían el paquete a Compose antes de tiempo. Las referencias del
registro (anime.js, tsParticles, flubber, D3, canvas-confetti, Konfetti,
compose-shimmer, Zdog) se usaron solo como concepto; no se copió código.
Licencias conocidas por el registro: MIT (anime.js, tsParticles,
flubber), ISC (D3, canvas-confetti), Apache-2.0 (Vico, Konfetti,
compose-shimmer). No se verificaron en esta VM mantenimiento, targets ni
tamaños de esas librerías; si en integración se quiere Vico u otra, va
detrás de interfaz propia con fake testeado, según el contrato.

## Límites honestos

- `ApproxMetrics` aproxima anchos de glifo: el layout tipográfico final
  depende de las métricas reales del backend.
- El presentador de la idea 32 es vectorial genérico (Path), no el
  personaje completo de las ideas 64–67 (labios/esqueleto/comportamientos).
- Boids re-simula desde t=0 en seeks hacia atrás lejanos: correcto pero
  O(t/dt); para timelines largas conviene cachear keyframes.
- Transiciones operan sobre listas de comandos de ambas escenas; el
  caller debe renderizar A y B como comandos (no bitmaps).
- Este número no queda cerrado por esta entrega: cierre solo tras merge,
  CI verde en SHA exacto y verificación.
