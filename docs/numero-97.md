# Número 97 — QA, golden, determinismo y presupuestos de performance

Paquete: `core/engine/src/main/kotlin/com/rotalex/videostudio/core/engine/qa/`
Tests: `core/engine/src/test/kotlin/com/rotalex/videostudio/core/engine/qa/`

## Qué resuelve

La fábrica promete renders deterministas; este número convierte esa promesa
en gates ejecutables: comparación golden por capas, determinismo como
contrato testeable (repeat-run, seek(t) purity, invarianza por chunks),
QA visual/secuencia/audio/captions/accesibilidad sobre el artefacto real,
presupuestos de performance con detección de regresión estadística, y la
suite que compone todo en una decisión de publicación.

## Módulos

| Archivo | Contenido |
|---|---|
| `QaTypes.kt` | Vocabulario: `CheckResult`, `QaReport`, severidades, mediciones con presupuesto, `PixelRect`, rangos, matemática determinista (percentiles, MAD, formato fijo sin locale), escape JSON. |
| `GoldenFrames.kt` | `ArgbFrame` ARGB, diff golden (mismatch exacto/tolerancia, MAE/RMSE/PSNR/SSIM por bloques 8×8, bounds, tiles, visualización amplificada), hashes perceptuales aHash/dHash + grupos near-duplicate, histogramas. |
| `GoldenManifest.kt` | Manifiesto golden texto diff-friendly, máquina de estados PROPOSED→APPROVED→STALE/RETIRED, promoción con guard de distancia perceptual, auditoría, diff de manifiestos, verificador por bytes/frame. |
| `Determinism.kt` | SplitMix64, xoshiro256**, FNV-1a/SHA-256, serialización canónica (maps ordenados, doubles por bits), repeat-run, seek purity, chunk invariance, auditoría de floats, Kahan/tree sum, `SeedBank`. |
| `FrameSequenceQa.kt` | Frames congelados, negros/blancos, flicker, cortes, motion/stutter, letterbox, loop seam, frame 0 completo, safe zones (Reels/Shorts/TikTok), contraste WCAG de captions, sharpness. |
| `AudioQa.kt` | PCM, peak/true-peak (interpolación sinc 4×), RMS, DC, clipping, LUFS integrado BS.1770 con gating absoluto/relativo, LRA, silencios, balance/correlación estéreo, FFT radix-2, centroide espectral, bandas. Gate de producción −15,5…−13,5 LUFS, true peak ≤ −1 dBTP. |
| `PerfBudgets.kt` | Presupuestos por estadístico (p95 frame 30/60 fps, encode, heap, tamaño), Mann-Whitney U con corrección de empates + tamaño de efecto, bootstrap sembrado de ratio de medianas, trimming MAD, harness con reloj inyectado y modo adaptativo por CV. |
| `QaSuite.kt` | Runner con dependencias topológicas deterministas, selección por tags (arrastra dependencias), aislamiento de excepciones, reporters texto/Markdown/JSON/JUnit XML/anotaciones GitHub, comparación de reportes, tracker de flakiness con cuarentena. |
| `PropertyTesting.kt` | Generadores sembrados (con sesgo a edge cases), shrinkers, property runner con replay por semilla, round-trip/idempotencia, fuzzer coverage-guided determinista, diff de texto (LCS) + snapshot check + similitud de palabras. |
| `ColorAndMediaQa.kt` | sRGB↔Lab, CIEDE2000, HSL, cumplimiento de paleta por delta-E, colores dominantes; spec de medio por plataforma (1080×1920, fps, códecs, bitrate, GOP, offset A/V, rotación) y deriva A/V. |
| `CaptionQa.kt` | Cues/karaoke: chars/s, líneas, duración, gaps, solapes, sync de palabras, cobertura de habla, calidad de corte de línea + breaker balanceado, SRT/WebVTT ida y vuelta, palabra activa seek-safe, deriva de sync. |
| `GoldenCorpus.kt` | Selección diversa greedy max-coverage en espacio pHash, matriz de cobertura por dimensiones con sugerencia de próximo golden, triage de cola de revisión (auto-aprobables, sistemáticos por preset), clasificación de fallos, bisección first-bad, ddmin. |
| `SyntheticFixtures.kt` | Patrones con ground truth: barras, rampa, checkerboard, círculos, caja móvil (loop opcional), bloques de texto, ruido sembrado; sweep, click track, ruido rosa, voz sintética; `QaSelfCheck` valida el toolkit contra sí mismo. |
| `AccessibilityQa.kt` | Flashes WCAG 2.3.1 (general y rojo saturado, máx. 3/s), carga vestibular por movimiento sostenido, tamaño de caption en mm sobre teléfono, touch targets. |
| `TrendAndExport.kt` (parte 97) | Regresión lineal/Theil-Sen, creep semanal, changepoint, forecast a techo, `BaselineStore` serializable. |
| `QaProfiles.kt` | Gate de render integrado (media, frame 0, secuencia, sharpness, paleta, loop, audio, captions, presupuestos), decisión de publicación (skipped ≠ aprobado), matriz de aceptación de presets, selección de tests por impacto de diff, cobertura de checks. |
| `RedMetricsAndSweep.kt` (parte 97) | Sweep de parámetros: celdas blank, renders distintos, parámetros muertos, celda más lenta, grid con cap y muestreo sembrado. |
| `RunHistoryAndDashboard.kt` (parte 97) | Historial de corridas QA con fingerprint de entrada, primera falla, rachas, pass rate, checks más falladores. |

## Decisiones

- **Determinismo primero**: tolerancia golden por defecto exacta; jitter de
  rasterizador y revisión perceptual son perfiles explícitos
  (`RASTER_JITTER`, `PERCEPTUAL`), no el default silencioso.
- **Skipped no es pass**: un check sin insumos se salta con motivo y la
  decisión de publicación lo rechaza salvo aceptación explícita. Un gate
  que pasa porque nadie conectó el audio es teatro.
- **Regresión = significancia + efecto práctico**: Mann-Whitney solo no
  alcanza; se exige cambio relativo y tamaño de efecto mínimos, y el caso
  "se movió pero hay ruido" es WARN pidiendo más muestras.
- **Sin reloj de pared ni RNG ambiental** en lógica: tiempo y semillas son
  parámetros; el harness de benchmark recibe el reloj inyectado.
- **LUFS declarado como estimación** fuera de 48 kHz: coeficientes K-weighting
  publicados para 48 kHz; a otra tasa se reusan como aproximación. El gate
  es un rango, no un punto, así que la aproximación es honesta.

## Librerías investigadas (regla librerías-primero)

No se integró ninguna en el código compilado acá: el contrato exige Kotlin
puro JVM standalone sin dependencias, y cada capacidad quedó detrás de
interfaces/valores propios donde una librería podría entrar después.

| Necesidad | Candidata | Licencia | Targets | Veredicto |
|---|---|---|---|---|
| Screenshot/golden Android | Roborazzi (takahirom) | Apache-2.0 | Android/Robolectric/Compose | Buena opción para goldens Compose en el repo; acá el diff es sobre frames ARGB puros (backend-agnóstico: Compose/Skia, HTML, .so), así que el núcleo propio es el adaptador correcto y Roborazzi puede alimentar frames. |
| Screenshot sin emulador | Paparazzi (Cash App) | Apache-2.0 | JVM/Android layoutlib | Misma conclusión: útil en CI del repo para UI, no reemplaza el diff perceptual/SSIM ni el manifiesto con aprobación. |
| Property testing | Kotest (property) | Apache-2.0 | KMP | Madura y KMP; el runner propio existe porque el contrato prohíbe dependencias en este paquete y porque shrinking/replay debían compartir el RNG sembrado del motor. Si el repo adopta Kotest, los generadores migran a `Arb` sin cambiar propiedades. |
| Benchmarks | kotlinx-benchmark | Apache-2.0 | KMP/JMH | Correcta para microbenchmarks en repo; acá el harness con reloj inyectado hace testeable la lógica de presupuestos sin JMH. |
| SSIM/perceptual | — | — | — | No hay librería Kotlin/KMP mantenida y liviana para SSIM/pHash; implementación propia con constantes publicadas (Wang et al.). |

Verificar versiones y estado de mantenimiento al momento de integrar en el
repo; acá no se fingió ninguna integración no verificada en esta VM.

## Límites honestos

- SSIM es por bloques 8×8 sin ventana gaussiana: suficiente como gate,
  no es el SSIM de referencia de papers.
- True peak es estimación por interpolación sinc 4×/16 taps, no el
  oversampling certificado de un medidor broadcast.
- Flash WCAG simplificado a luminancia media del frame (la norma define
  área y luminancia relativa por píxel); sirve como alarma temprana, no
  como certificación.
- El fuzzer es coverage-guided por features que declara el target; no hay
  instrumentación automática de ramas.
- Nada de esto corre contra renders reales del repo todavía: la integración
  (alimentar frames/audio reales, CI) queda para la IA del repo.

## Verificación

Compilación standalone del paquete `qa` con kotlinc (JRE 21), archivo por
archivo en orden de dependencias por contención de memoria de la VM
compartida entre carriles, y tests JUnit 5 con
`junit-platform-console-standalone-1.11.4.jar` + `kotlin-stdlib.jar` en el
classpath: **168/168 tests verdes** (RC=0). Conteos reales del paquete
completo (97+98): main 10.008 líneas en 24 archivos, tests 2.577 líneas en
12 archivos; total 12.585 líneas, por debajo del objetivo ~14k del carril:
se entrega menos antes que rellenar. Ningún número se marca cerrado por
entregar; el cierre requiere merge + CI verde en SHA exacto + verificación.
