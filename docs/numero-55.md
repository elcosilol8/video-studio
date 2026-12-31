# Número 55 — Raster en proceso: contrato, display list y rasterizador software

## Conclusión

El motor no depende de Skia/Compose para producir píxeles: la composición baja
a una **display list tipada** (`DisplayList`/`DrawOp`) y un **rasterizador
software propio** (`SoftwareRasterizer`) la ejecuta sobre un buffer ARGB con
antialias por supersampling. Cualquier backend futuro (Skia, GPU, .so+JNI)
implementa el mismo contrato `Rasterizer` y se compara con el bench harness y
el gate de decisión antes de reemplazar al software.

## Contrato

- `Rasterizer.rasterize(list, width, height, background): PixelBuffer`
  - Determinista: misma lista + tamaño ⇒ píxeles idénticos (checksum estable).
  - No muta la lista; devuelve buffer nuevo.
  - `capabilities` declara supersampling máximo, backdrop effects, bicubic,
    mipmaps, determinismo y tamaño máximo. Los llamadores preguntan
    capacidades, nunca el nombre.
- `CountingRasterizer` y `CachingRasterizer` (LRU por hash canónico de la
  lista + tamaño + fondo) envuelven cualquier implementación.

## Display list tipada (completa)

Ops selladas (`sealed interface DrawOp`), el compilador obliga a manejarlas
todas en cada backend:

| Grupo | Ops |
|---|---|
| Estado | `Save`, `Restore`, `SetTransform`, `ConcatTransform` |
| Clip | `ClipRect`, `ClipRRect`, `ClipPath` (Intersect/Difference/Replace) |
| Fill | `FillPath` (NonZero/EvenOdd), `FillRect`, `FillRRect`, `FillCircle`, `FillEllipse` |
| Stroke | `StrokePath`, `StrokeRect`, `StrokeRRect`, `StrokeCircle`, `StrokeEllipse`, `DrawLine`, `DrawPolyline` |
| Imagen | `DrawImage` (srcRect, alpha, blend, FilterQuality, shadow) |
| Texto | `DrawText` (TextStyle, maxWidth, maxLines, alineación) |
| Composición | `DrawColor`, `BeginAlphaLayer`/`EndAlphaLayer`, `ApplyBackdropEffect` |

Cada op expone `bounds()` conservador y `opName()` estable. La lista ofrece
`validate()` (balance save/restore y alpha layers, coordenadas finitas,
paints válidos, radios positivos), `canonicalForm()` + `stableHash()` para
caché/golden tests, `optimized(viewport)` (culling por bounds, colapso de
save/restore vacíos) y DSL builder.

Sombras: `Shadow` viaja en las ops de fill/imagen; el rasterizador dibuja la
silueta desplazada, la desenfoca (gaussiano) y la compone debajo.

`ApplyBackdropEffect` es la única op que lee el destino: es el lowering de
las adjustment layers (blur, sharpen, color matrix, brillo, saturación,
viñeta) dentro del clip vigente.

## Geometría, paths, brushes, paint

- `Vec2`, `Size2`, `Rect`, `Insets`, `Transform` afín completo (composición,
  inversa, TRS con ancla, rect-to-rect, lerp, ángulos por arco corto).
- `Path` inmutable: Move/Line/Quad/Cubic/Arc/Close, flatten adaptativo por
  tolerancia, `contains` NonZero/EvenOdd (winding + cruces), longitud,
  `pointAtDistance`, dashing con fase, fábricas rect/rrect/círculo/elipse/
  polígono/estrella.
- `Brush` muestreado en espacio de usuario: Solid, Linear/Radial/Sweep
  gradient (stops, TileMode Clamp/Repeat/Mirror/Decal), Pattern bitmap,
  AlphaBrush y TransformedBrush envoltorios.
- `Paint`: brush + Fill/Stroke/FillAndStroke + `StrokeStyle` (ancho, cap,
  join, miter limit, dash) + alpha + blend mode + flag AA.
- `ArgbColor` straight con conversión premultiplicada, HSL/HSV, luminancia,
  contraste WCAG, lerp premultiplicado (sin franjas oscuras), hex parse/format.

## Rasterizador software

- Supersampling 1–4× (default 2): renderiza a resolución multiplicada y
  resuelve por promedio de caja premultiplicado. Edges, strokes y texto
  antialian uniformemente sin casos especiales.
- Fill por scanline con winding (NonZero) o paridad (EvenOdd).
- Stroke por distancia exacta a segmentos: joins y caps redondos correctos,
  dash previo al trazado.
- Brushes se muestrean en espacio de usuario (inversa del transform), así un
  gradiente no se deforma con el transform de la capa salvo que se pida.
- Clip como máscara alfa en espacio de dispositivo; Intersect/Difference/
  Replace exactos.
- Alpha layers offscreen con alpha + blend al componer.
- Imágenes: nearest/bilinear/bicubic Catmull-Rom premultiplicado, mipmaps
  trilineales en `FilterQuality.High`.
- Texto: fuente bitmap 5×7 propia (mayúsculas, small caps, acentos del
  español á é í ó ú ñ ü ¡ ¿), layout con wrap por palabras, elipsis,
  alineación y ajuste de tamaño. Un backend de plataforma reemplaza el
  shaping; el contrato de layout queda.
- Efectos de buffer: convolución genérica, box/gaussian blur separable,
  sharpen, Sobel, emboss, drop shadow, dilate/erode alfa, outline, viñeta,
  posterize, threshold, ruido determinista con semilla, pixelate, glow,
  máscaras con feather.

## Bench harness y gate de decisión

- `RasterBench.standardScenes()`: cards con sombra+texto, gradientes,
  paths/strokes/dash, imagen+blend+backdrop, clips+texto (270×480 default,
  cuarto de Reel) + `cardGridScene(count)` como sonda de escala.
- `run()`: warmup + iteraciones cronometradas (reloj inyectable), mediana,
  media, p95, min/max, desvío, px/s y checksum con detección de inestabilidad.
- `evaluateGate()` contra `GateThresholds`: mediana máxima por escena, px/s
  mínimos, ratio p95/mediana (estabilidad), determinismo y backdrop effects
  requeridos. Veredicto con razones concretas, no un booleano pelado.
- `compare(baseline, candidate)`: speedup por escena + match de checksum;
  un candidato solo reemplaza al actual si es más rápido **y** pixel-idéntico
  o con diferencia aprobada.
- Reportes Markdown y JSON para pegar en el PR.

## Análisis de display list

- `DisplayListCost`: costo relativo por op/categoría (fill/stroke/imagen/
  texto/backdrop) y overdraw estimado sin renderizar.
- `Tiling.partition`: ops por tile para render parcial/paralelo; las ops de
  estado van a todos los tiles para que cada lista sea autocontenida.
- `DirtyRegions.diff`: rects sucios entre frames por comparación de ops;
  devuelve `null` (redraw completo) ante backdrop reads o cambios de estado.

## Límites declarados

- Sin shaping tipográfico real (ligaduras, kerning, RTL): la fuente bitmap es
  el piso determinista, no el techo visual.
- Stroke por distancia es O(área × segmentos): correcto y simple; escenas con
  miles de segmentos piden outline poligonal (el contrato no cambia).
- El supersampling multiplica memoria por SS²; a 1080×1920 SS2 son
  2160×3840. Para preview se baja SS o resolución, no se cambia el modelo.
