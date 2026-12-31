# Número 82 — Taxonomía completa de layers y orden de operaciones canónico

## Conclusión

Hay **un** catálogo de tipos de layer (`LayerTaxonomy`) y **un** orden de
operaciones (`CanonicalOrder`). Composición, validación, codec, cap de
complejidad y UI leen el mismo catálogo; nadie inventa kinds ni reordena
etapas por su cuenta. Los blend modes tienen matemática completa W3C +
Porter-Duff, no aproximaciones por backend.

## Taxonomía: 27 kinds en 6 categorías

| Categoría | Kinds |
|---|---|
| Background | Solid, Gradient, Pattern |
| Container | Group, Precomp, Card, LowerThird |
| Content | Text, Caption, Image, Video, Shape, Particle, Shader, Chart, Icon, Divider, ProgressBar, Badge, AudioVisualizer |
| Adjustment | Adjustment |
| Mask | MaskLayer |
| Utility | NullObject, Camera, Light, Guide, Spacer |

Cada kind declara: categoría, si puede tener hijos, si dibuja píxeles, si
requiere fuente externa, descripción y **schema de propiedades tipado**
(nombre, tipo, requerido, default, min/max, descripción). Ejemplos:

- `Card`: width/height/cornerRadius/fill/strokeWidth/strokeColor/padding.
- `Text`: text/fontSize/color/maxWidth/maxLines/align/weight/fontFamily.
- `Chart`: values/labels/width/height/chartKind/color/showValues.
- `Particle`: count (tope schema 2000)/seed/width/height/size/color/speed.

El schema se usa para: validar props (faltantes, tipo errado, fuera de rango,
desconocidas, hijos en no-contenedor), crear layers con defaults
(`createDefault`), y documentar la UI. Las fábricas tipadas (`Layers.card`,
`Layers.text`, …) llenan el schema correctamente; la validación es la red.

Clases de orden de render por categoría: Background(0) < Content(1) <
Overlay/Mask(2) < Adjustment(3) < Utility(4). Guías y spacers nunca llegan
al export; cámara es dato, no píxeles.

## Orden de operaciones canónico (por layer)

| Rank | Etapa | Qué decide |
|---:|---|---|
| 0 | Timing | si el layer existe este frame (trim/stretch) |
| 1 | Source | resolver píxeles/texto/datos en espacio local |
| 2 | Transform | local → padre |
| 3 | Mask | máscaras propias recortan |
| 4 | Matte | track matte modula alfa |
| 5 | Effects | efectos del layer en orden de lista |
| 6 | Opacity | opacidad del layer |
| 7 | Blend | blend contra el backdrop |
| 8 | Composite | componer en el padre/backdrop |
| 9 | AdjustmentBackdrop | adjustments leen todo lo compuesto debajo |
| 10 | Output | canvas final |

Y entre layers: **bottom-to-top** siempre (el primero de la lista es el
fondo). Los hijos componen dentro del padre: fuente del padre, hijos,
composite del padre.

### Reglas ejecutables

La tabla de reglas (`CanonicalOrder.rules`) se verifica, no se documenta y
se olvida: timing antes que source, transform antes que mask, mask antes que
matte, matte antes que effects (glow/shadow siguen la silueta matteada),
effects antes que opacity, opacity antes que blend, composite antes que
adjustment, etc. `validateOperations` detecta etapas fuera de orden y
lecturas de backdrop fuera de Blend/AdjustmentBackdrop; `canonicalize`
ordena establemente; `operationsFor(layer)` y `operationsForScene(scene,
frame)` generan la lista canónica real de una escena.

### Validación de orden de escena

- Adjustment en el fondo: no ajusta nada ⇒ violación.
- Background encima de content ⇒ violación.
- Fuente de matte no adyacente encima de su consumidor ⇒ violación
  (convención: la fuente se consume y no se dibuja).

## Blend modes: matemática completa

30 modos en `BlendMode`:

- **Separables W3C**: Normal, Multiply, Screen, Overlay, Darken, Lighten,
  ColorDodge, ColorBurn, HardLight, SoftLight (fórmula completa con la
  rama D(cb)), Difference, Exclusion, Plus, Modulate.
- **No separables W3C**: Hue, Saturation, Color, Luminosity con
  Lum/Sat/SetLum/SetSat/ClipColor exactos (coeficientes 0.3/0.59/0.11).
- **Porter-Duff**: Src, Dst, SrcOver, DstOver, SrcIn, DstIn, SrcOut, DstOut,
  SrcAtop, DstAtop, Xor, Clear con factores Fa/Fb.

Composición de blend modes según W3C:
`co = αs(1−αb)Cs + αs·αb·B(cb,cs) + (1−αs)αb·Cb`, `αo = αs + αb − αs·αb`,
en canales straight con escala de alfa de fuente (opacidad/coverage AA).
El mismo `BlendMath.composite` usan el rasterizador, el compositor de
layers, los alpha layers y los blits: un solo lugar donde la matemática
puede estar mal, y está testeado contra valores conocidos
(Multiply rojo×azul = negro, Screen, dodge/burn en bordes, luminosidad
preservada, etc.).

## Por qué importa

- Un preset nuevo no puede inventar un kind sin schema ni saltear etapas:
  el catálogo y el orden son el contrato.
- Dos backends que respetan la taxonomía y el orden producen los mismos
  píxeles; las diferencias se detectan con checksum en el bench (número 55).
- La invalidación por hash (número 56) asume este orden: si el orden
  cambiara por layer, el hash no alcanzaría para decidir qué re-renderizar.
