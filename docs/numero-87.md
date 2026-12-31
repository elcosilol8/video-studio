# Número 87 — Residuos del motor estricto + desviaciones fase 4 + idea 60 con gate

Carril A, paquete `engine2` (nuevo, standalone: no toca paquetes del zip de
diseño ni otros carriles). Base conocida `origin/main`
`5b283282d61607c021a791d54cb3991bbb43ee55`. **No cerrado**: cierre solo tras
merge + CI verde en SHA exacto + verificación, según flujo de Jessica.

## Qué resuelve

### Residuos del motor estricto (fases 1–3 que casi/no cerraban)

- **Clave CAS v2 con account/density** (`cas/CasKeyV2.kt`): la identidad de un
  chunk incluye cuenta, proyecto, densidad exacta (racional, no float),
  canvas, rango de frames, fps exacto (30000/1001 no es 29.97), espacio de
  color, alpha, preset+versión, digest de parámetros, digest de assets,
  versión de motor y perfil de encoder. Codificación canónica con
  longitud-prefijo (sin colisiones por concatenación), parseo estricto con
  round-trip (rechaza grafías no canónicas como `2/2`), builder que exige
  account y density explícitos. Layout en disco
  `cas2/<account>/<density-bucket>/<shard>/<digest>`.
- **GC cableado** (`cas/GarbageCollector.kt`): planificador puro con raíces
  (pins, refcounts, manifiestos, período de gracia); las entradas sin raíz
  son caché y se retienen para reuso hasta que el presupuesto de bytes o la
  cuota por cuenta fuerzan evicción LRU (barrer todo lo inalcanzable
  destruiría el reuso CAS entre renders); dry-run y reporte; ejecutor que
  revalida pins/refs vía el store; `GcTrigger` (intervalo/bytes/entradas)
  invocado en cada tick del pipeline — ya no depende de que un operador se
  acuerde.
- **Fuera fallback legacy** (`cas/LegacyCutover.kt`): no hay flag para
  reactivarlo. `LegacyGate` rechaza claves v1 (transporte `cas1:`, digest
  pelado, ruta slash) con error tipado y cuenta intentos por forma y por
  productor; escáner de inventario y de layout en disco; checklist de
  cutover ordenado que exige ventana limpia probada por el gate.
  `MigrationPlanner` planifica re-render bajo identidad v2 o purga; sin
  identidad probada bloquea, nunca adivina cuenta/densidad.
- **Reserva del scheduler** (`scheduler/Reservation.kt`): un chunk solo corre
  con reserva atómica sobre CPU/memoria/encode/IO/GPU contra capacidad global
  y cuota por cuenta; leases con expiración en tiempo lógico; un pedido que
  solo no entra en capacidad/cuota se rechaza (no se difiere para siempre),
  uno que entra solo pero no junto a lo ya reservado se difiere; estimador
  de admisión.

### Desviaciones de fase 4 (#181)

- **Splitting canónico** (`scheduler/Splitting.kt`): siempre activo, sin
  opt-in. Boundaries = función pura de (rango, modelo de costo, política),
  alineación a GOP cuando el balance lo permite, re-split solo de huecos de
  cobertura CAS, asignación LPT determinista a workers.
- **Pool de encode** (`encode/EncodePool.kt`): workers acotados, cola con
  backpressure tipado, tope in-flight por cuenta, asignación determinista,
  reintentos con backoff con semilla, drain/stop, métricas. Perfiles
  versionados validados (`encode/EncodeJob.kt`), planificación de segmentos
  keyframe-aligned, escalera de bitrates, concat stream-copy vs re-encode
  probado (`encode/ConcatPlan.kt`) y gate de verificación de salida
  (-14 LUFS, true peak, frames exactos).
- **Medición sin swap** (`measure/Measurement.kt`, `Regression.kt`): cada
  muestra registra swap-in/out, major faults y GC; una medición con swap,
  varianza excesiva, pocas muestras o GC dominante es **inválida** y no puede
  fundamentar regresiones ni gates. Estadística robusta (mediana/MAD/p95),
  Mann-Whitney + Cliff's delta, huella de entorno comparable, planes A/B
  intercalados, presupuestos de performance sobre p95.

### Idea 60 — SkSL/JNI solo con gate de perfilado

`kernel/KernelGate.kt`: adopción por kernel y versión, nunca en bloque.
Exige paridad con la referencia Kotlin pura (tolerancia por píxel),
speedup material y estadísticamente significativo sobre mediciones válidas
sin swap en entornos comparables, amortización del costo de compilación y
presupuesto de memoria. Sin gate aprobado, el backend seleccionado es
`PURE_KOTLIN`. Incluye kernels de referencia reales (blur gaussiano/box,
composite/blend, color grade, convolución, resize, affine, vignette, chroma
key, morfología, histograma/Otsu, flood fill, distance transform, DSP de
audio, SDF, ruido procedural determinista) y validador del subconjunto SkSL
permitido (sin derivadas, loops acotados con literal, uniforms declarados y
usados, `half4 main`, binding host exacto).

## Motor completo alrededor

Reloj de frames exacto y playback seekable (`clock/`), easing/keyframes,
grafo de invalidación con offsets y escala temporal + operaciones de edición
de timeline (`invalidate/`), sync A/V exacto muestra↔frame con estimación de
drift Theil-Sen y corrección shift/resample (`sync/`), subtítulos/karaoke
frame-exactos, beat grid, fairness WFQ por cuenta, deadlines EDF/laxity,
work stealing, grafo de dependencias, cuotas rolling, concurrencia adaptativa
AIMD + circuit breaker, CAS en memoria/archivo/tiered con scrubber de
integridad y planificación de replicación, contrato de presets con digest
canónico, grafo de render con camino crítico y simulación, checkpoints con
resume por identidad, protocolo de workers con heartbeat, sesión end-to-end
plan→schedule→render→CAS→encode→concat→manifiesto, diagnósticos con
invariantes, tracing/logs/alertas locales.

## Librerías primero (regla 2026-12-30)

Este paquete es Kotlin puro JVM sin dependencias externas **a propósito**:
es el núcleo determinista del motor (identidad, scheduling, medición, gate),
donde una librería externa rompería la reproducibilidad bit a bit entre
máquinas. Donde sí corresponde librería, queda la costura detrás de interfaz
propia con fake testeado, sin fingir integración no verificada en esta VM:

- **Skia/SkSL** (runtime de shaders): el validador y el gate están acá; la
  compilación real de SkSL y el render GPU son del repo (Skia es la autoridad
  en runtime). Alternativa descartada: generar GLSL propio — SkSL es el
  lenguaje de Skia/Compose, que ya es el stack del proyecto.
- **Encoder** (ffmpeg/MediaCodec): `EncodeExecutor` es la costura; perfiles,
  segmentos, concat y verificación están modelados y testeados acá.
- **Profiler** (async-profiler/JFR): `Profiler` agrega muestras; la captura
  es del repo.
- Sin librería de hashing/serialización: SHA-256 de la JDK y codificación
  canónica propia (la canonicidad es el requisito, ninguna librería la da).

## Verificación (2026-12-30, esta VM)

- **13.516 líneas main** (64 archivos) + **4.364 líneas de tests**
  (28 archivos) = **17.880 líneas** en `engine2`. Objetivo ~18k.
- Compilación standalone del paquete completo con kotlinc 2.1.0 / JRE 21
  (por subpaquetes en orden de dependencias, heap chico por contención de
  la VM; el paquete no depende de ningún otro paquete del staging).
- **257 tests JUnit5, 257 verdes, 0 fallos**, corridos con
  junit-platform-console-standalone 1.11.3 sobre los jars compilados del
  paquete (`--scan-classpath` de los jars de test, kotlin-stdlib en el
  classpath). La primera corrida dio 244/257; los 13 fallos eran bugs
  reales corregidos en código (cuota que rechazaba en vez de diferir y
  mataba tareas del scheduler, GC que barría la caché, igualdad de
  racionales sin normalizar, bridge de `Outcome.recover`, alineación GOP
  que anulaba el balance por costo, fairness sin desempate por trabajo) y
  3 aserciones de test mal planteadas, corregidas sin debilitarlas.

## Límites honestos

- Integración con el repo (cableado a los paquetes del zip de diseño,
  procesos reales de encode/render, GPU) queda para la IA del repo, como
  manda el flujo.
- El pool de encode y el protocolo de workers son modelos deterministas de
  asignación/lifecycle; no lanzan procesos.
- Loudness integrada es aproximación K-weighted para planificación; la
  verificación de entrega usa el valor del probe.
- El validador SkSL es estructural, no un compilador: Skia valida en runtime.
- Idea 9 (metaballs) no se tocó; SDF/noise son matemática genérica de fondo.
