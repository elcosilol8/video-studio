# Número 98 — Observabilidad local: logs, trazas, métricas y alertas

Paquete: `core/engine/src/main/kotlin/com/rotalex/videostudio/core/engine/qa/`
(compite paquete con el 97 por asignación del carril; sin dependencias de
otros paquetes).

## Qué resuelve

La fábrica corre local primero (CLI, webapp, Android, MCP sobre la máquina
de Jessica). Este número da la observabilidad de esa máquina sin vendor:
logs estructurados seguros para compartir, trazas con propagación W3C,
métricas con exposición Prometheus, alertas que no despiertan a nadie a
las 3 AM salvo que sea crítico, health/SLO, journal auditable, retención
y bundle de diagnóstico redactado.

## Módulos

| Archivo | Contenido |
|---|---|
| `StructuredLog.kt` | `LogRecord` JSON-lines/logfmt con orden de claves fijo, redacción en escritura (campos sensibles, Bearer/API keys, emails, home paths, hex largos), ring buffer con conteo de drops, sampling determinista por trace, rate limiter por forma de mensaje con resúmenes de supresión, logger con contexto e hijos, parser tolerante de JSON-lines (línea final truncada = contada, no fatal). |
| `Tracing.kt` | `TraceContext` W3C `traceparent` parse/format validado, ids sembrados reproducibles, `Tracer` root/child/remoto + `traced{}` que marca ERROR y relanza, análisis: bosque de spans, self-time, critical path, waterfall ASCII, validación (huérfanos, skew, sin terminar), `SpanStore` con evicción que preserva errores. |
| `Metrics.kt` | Counter/Gauge/Histogram (buckets acumulativos, cuantiles interpolados estilo Prometheus)/Summary con ventana, registry con guard de cardinalidad (series rechazadas contadas), exposición Prometheus 0.0.4, EWMA, `WindowedRate`. |
| `AlertsAndHealth.kt` | Motor de alertas: `forMs`, histéresis, cooldown, escalación sin ack, ventanas de silencio con offset UTC (críticos nunca silenciados); health registry con criticalidad y readiness separada, probes de disco/cola; SLO con error budget y burn rate multi-ventana; detector de anomalías EWMA z-score + CUSUM con warmup declarado. |
| `ObservabilityStore.kt` | Journal append-only con cadena de hashes (tamper-evidente, compactación con checkpoint que re-encadena), query de logs (filtros, agregaciones, mini-lenguaje `level>=WARN logger:render msg~x`), política de retención/rotación como decisión pura, bundle de diagnóstico con redacción + cap de tamaño + manifiesto SHA-256, watchdog de heartbeats. |
| `TimeSeriesAndIncidents.kt` | Series temporales con inserción ordenada, interpolación, stats de ventana, downsampling LTTB (preserva picos), sparkline; timeline de incidente que fusiona alertas/errores colapsados por burst/trazas lentas; política de ruteo de notificaciones (inmediato/digest/drop, quiet hours, cap por hora) y digest. |
| `TrendAndExport.kt` (parte 98) | Exporter por lotes con backpressure: cola acotada, flush por tamaño/tiempo, backoff exponencial con jitter sembrado, drop contado tras reintentos. |
| `RedMetricsAndSweep.kt` (parte 98) | Métricas RED derivadas de spans/logs (rate/errors/duration, burn, breaches, publicación a registry). |
| `RunHistoryAndDashboard.kt` (parte 98) | Snapshot de dashboard componiendo health/alertas/métricas/series/QA en un valor único renderizable texto/JSON igual en web, TUI y Android. |

## Decisiones

- **Redacción en escritura, no en exportación**: un secreto que nunca entró
  al log no puede filtrarse en un bundle. Los fingerprints cortos (≤16 hex)
  se conservan porque son ids, no secretos.
- **Sampling determinista por trace**: todos los records de una traza se
  quedan o se van juntos, y un replay decide igual. Errores nunca se samplean.
- **Alertas precisas antes que rápidas**: histéresis + `forMs` + cooldown +
  silencio nocturno; la escalación es por falta de ack, no por repetición.
  Severidad crítica atraviesa el silencio siempre.
- **Cardinalidad con guard**: labels sin cota (ids de render) son la forma
  clásica de explotar memoria local; el registry rechaza y cuenta.
- **Tiempo como parámetro** en todo: alertas, retención, watchdog, exporter
  y SLO se evalúan contra un `now` explícito; testeable y replayable.
- **Journal con cadena de hashes**: truncar o editar el historial se detecta
  en replay; la compactación deja checkpoint y re-encadena.

## Librerías investigadas (regla librerías-primero)

Sin integración en el código compilado acá (contrato: Kotlin puro JVM
standalone). Interfaces propias listas para adaptador:

| Necesidad | Candidata | Licencia | Targets | Veredicto |
|---|---|---|---|---|
| Tracing/métricas/logs | OpenTelemetry Java/Kotlin | Apache-2.0 | JVM (KMP parcial vía API) | Estándar correcto si algún día se exporta a un collector; hoy es peso muerto local (SDK + exporters) para una fábrica single-user. El modelo de spans y `traceparent` ya es compatible: el adaptador futuro mapea `Span`→OTel sin tocar call sites. |
| Métricas | Micrometer | Apache-2.0 | JVM | Excelente en servicios Spring; acá la exposición Prometheus propia cubre el scrape local sin arrastrar el registry de Micrometer. |
| Logging | kotlin-logging + Logback/SLF4J | Apache-2.0 / EPL+LGPL (Logback) | JVM | El facade propio existe porque redacción/sampling/rate-limit debían ser deterministas y testeables sin configuración XML; un sink SLF4J puede colgar de `LogSink` en el repo. |
| Errores/crash | Sentry Kotlin | MIT (SDK) | KMP/Android/JVM | Útil si hay usuarios externos; para uso local el bundle de diagnóstico redactado cumple sin enviar datos a terceros. Decisión de producto, no técnica: no se asume envío externo. |
| Logs estructurados KMP | Kermit (Touchlab) | Apache-2.0 | KMP | Buena opción si el núcleo pasa a KMP compartido con Android; el `LogRecord` propio es el formato canónico y Kermit sería un sink más. |

Verificar versiones/mantenimiento al integrar; ninguna integración fingida.

## Límites honestos

- No hay transporte real (archivos, red, notificaciones del SO): sinks,
  exporter y ruteo son modelos puros; el cableado es de la IA del repo.
- El parser de logs lee el subconjunto que emite `toJsonLine`, no JSON
  arbitrario.
- Anomaly detection es EWMA+CUSUM univariado; no modela estacionalidad.
- La exposición Prometheus es texto 0.0.4 sin timestamps por muestra.
- Dashboard es modelo + render texto/JSON, no UI.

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
