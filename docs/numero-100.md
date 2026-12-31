# Número 100 — 3D software, códec de texto, audio lab, dibujo matemático, stick figure (paquete `motion2`)

## Alcance

Ideas 37 (motor 3D mínimo por software), 39 (códec tipo Qwen-SVG en
Kotlin), 40 (laboratorio de audio matemático), 41 (dibujo matemático:
Fourier, SDF, Voronoi, L-systems, vectorización) y 42 (stick figure con
IK). La idea 38 (audio procedural) ya estaba cerrada y no forma parte de
este paquete. Todo determinista y `seek(t)`; el audio emite PCM
`DoubleArray` y WAV como bytes, sin I/O de archivos.

## Archivos

Ruta: `staging/core/engine/src/main/kotlin/com/rotalex/videostudio/core/engine/motion2/`

| Archivo | Idea | Contenido |
|---|---|---|
| `Software3D.kt` | 37 | Vec3/Mat4, meshes (cubo, esfera, cilindro, cono, toro, pirámide, octa/icosaedro, extrusión, palabra extruida, columnas voxel), parser/exportador OBJ simple, cámara orbit/dolly, luz Lambert + especular flat, renderer painter con clipping de plano cercano y back-face culling, grilla de suelo + sombras blob, turntable, vista explotada, terreno low-poly, morph y desplazamiento por ruido. Lathe (superficie de revolución) y globo wireframe en `DeepeningAudioMath.kt` |
| `TextCodec.kt` | 39 | MDCT/IMDCT con ventana seno (reconstrucción perfecta verificada numéricamente), encoder sparse que conserva los coeficientes mayores, cuantización, energía residual por bandas logarítmicas, decoder con overlap-add y relleno de ruido sembrado por banda, formato texto XML-like verboso `<cosine>/<band>` y compacto `<c>/<b>`, parser, bitrate estimado, encoder streaming, FFT radix-2, frames de waveform/espectro, SNR/RMS/peak. Varint LEB128 + RLE en `DeepeningAudioMath.kt` |
| `AudioLab.kt` | 40 | ADSR, osciladores + PolyBLEP, biquads RBJ, resonadores, soft clip/normalize/mix/fades, MIDI/escalas/acordes, fonemas y formantes para español, `FormantVoice` (plan de segmentos, entonación declinante/pregunta, whisper, canto de vocal, coro), vocoder, instrumentos (Karplus-Strong, tubo, membrana, campana, FM bass, pad, pluck), batería sintetizada + patrones, música generativa sembrada, Foley (lluvia, viento, fuego, motor, océano, trueno, typing, heartbeat), convolución directa y FFT overlap-add, reverb por impulso y Schroeder, echo, binaural ITD/ILD/head-shadow + órbita, sonificación, DTMF, morse, watermark spread-spectrum, WAV PCM 16-bit writer/reader |
| `AudioAnalysis.kt` | 40 | pitch tracking por autocorrelación, detección de onsets por flujo espectral, estimación de tempo, espectrograma/cromagrama `seek(t)`, loudness LUFS aprox. + normalización con techo, trim/segmentación por silencio, descriptores de timbre y waveform overview |
| `DeepeningAudioMath.kt` | 37/39/40/41/42 | chorus/flanger/phaser, compresor, limiter, pitch shift, time stretch WSOLA, nube granular, EQ de 3 bandas; Delaunay Bowyer–Watson, convex hull, truchet, laberinto con solución, autómata celular, campo Julia; lathe + globo; acciones stick (baile, flexiones, lanzamiento con proyectil); varint/RLE |
| `MathDrawing.kt` | 41 | epíciclos de Fourier desde outline por DFT con error RMS, SDF (círculo/box/segmento/anillo, unión/intersección/resta/smooth-union, translate/rotate/repeat) + marching squares, superformula y morph, curvas paramétricas, Voronoi exacto por clipping + relajación de Lloyd, L-systems con turtle (planta, árbol, Koch, Sierpinski, dragón, helecho), stippling ponderado, contornos y halftone de imagen, vectorización por Moore boundary tracing + simplificación, espiral áurea |
| `StickFigure.kt` | 42 | IK de dos huesos, FABRIK, esqueleto stick, locomoción idle/walk/run/jump/wave/sit/fall con pies por fase de gait + IK, stroke pencil-boil sembrado, cara/expresiones, ragdoll verlet por re-simulación determinista con constraints y suelo, entorno línea (suelo, pasto, sol, nubes, árbol, casa con humo) y escena completa ida/vuelta |
| `PresetCatalog.kt` | 37–42 | presets visuales de 37/39/41/42 y `AudioPresetCatalog` para 40, con IDs estables y validación |

## Integración en el repo

1. Copiar el paquete `motion2` tal cual: standalone, sin dependencias de
   otros paquetes ni externas.
2. Visual: mismo traductor `DrawCommand` → Compose/Skia del número 99.
3. Audio: los renders devuelven `DoubleArray` mono (o pares estéreo en
   binaural/WAV); el pipeline de mezcla del repo los suma y normaliza.
   `Wav.write` produce bytes PCM 16-bit listos para archivo o muxer.
4. Códec: `TextCodec.encode(samples)` → documento texto;
   `TextCodec.decode(document)` → PCM. El formato compacto es el pensado
   para transportar dentro de prompts/archivos de escena.

## Librerías (regla librerías-primero)

No se adoptó ninguna dependencia externa en el código compilado.
Justificación por idea: 37 es un renderer painter mínimo a propósito
(sin GPU ni texturas); 39 es el experimento mismo (representación texto
de audio), ninguna librería Kotlin/KMP ofrece ese formato; 40 es síntesis
matemática pura donde una librería de audio traería I/O y estado no
determinista; 41/42 son geometría/IK puros. Referencias conceptuales del
registro (Zdog MIT, canvas-sketch MIT, simplex-noise MIT, Motion Canvas
MIT) sin copiar código; GSAP/Remotion/p5.js solo concepto. No se
verificaron en esta VM mantenimiento/targets/tamaños de librerías
candidatas; cualquier adopción futura va detrás de interfaz propia con
fake testeado, según el contrato.

## Límites honestos

- 3D: sin texturas con perspectiva correcta, sin sombras reales ni
  reflejos; painter's algorithm puede fallar con geometría intersectante.
  Suficiente para cards/turntables low-poly, no un motor de juego.
- Códec de texto: no genera voz desde texto ni reemplaza TTS u Opus; a
  bitrates bajos suena metálico y el relleno por bandas es ruido
  sembrado, no detalle real. Es un formato de transporte/experimento.
- Voz formante: robótica por diseño; no reemplaza la voz Helio de
  producción. Sirve para efectos, placeholders y sonificación.
- Stick figure: genérico, no el personaje completo 64–67; el ragdoll
  re-simula desde t=0 (correcto, O(t/dt)).
- Audio lab: síntesis y efectos offline deterministas; no es un DAW ni
  procesa en tiempo real con latencia garantizada.
- Este número no queda cerrado por esta entrega: cierre solo tras merge,
  CI verde en SHA exacto y verificación.
