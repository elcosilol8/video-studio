# Número 105 — Motor de colaboración y revisión (`collab`)

Paquete nuevo `com.rotalex.videostudio.core.engine.collab`, Kotlin puro JVM,
determinista (tiempo e ids inyectados, RNG con semilla), sin dependencias
externas en el código compilado. No toca paquetes del zip de diseño ni los
500 presets. **Número no cerrado**: cierre solo tras merge + CI verde en SHA
exacto + verificación, según el flujo de Jessica.

## Qué incluye

- **Comentarios anclados a timeline/frames**: hilos con anclas por frame,
  rango, clip (con offset de fuente), track, elemento, escena o global;
  menciones `@usuario`, hashtags, checklists markdown, adjuntos, reacciones,
  prioridades, tipos (nota/pregunta/sugerencia/issue/blocker/praise),
  resolución con guarda de checklist en bloqueantes, reapertura, archivo.
- **Remapeo de anclas tras edición**: insert/delete/move/retime/trim de clip/
  borrado de clip o elemento, con confianza en permille, política de huérfanos
  (clamp/keep/demote), batch sobre hilos y reporte de drift.
- **Rondas de revisión**: ciclo de vida con transiciones validadas, decisión
  por participante, estado derivado, deadlines, recordatorios, ronda siguiente
  que hereda participantes y resetea decisiones, plantillas/blueprints.
- **Approval gates**: ALL_REQUIRED / ANY_ONE / MAJORITY / QUORUM_N / WEIGHTED,
  aprobaciones ligadas al hash de versión (las viejas no cuentan), expiración,
  bloqueo por blockers/change requests abiertos, rechazo que falla, cadenas
  de gates, políticas listas (solo/team/cliente/legal) y simulación what-if
  («qué falta para shippear»: aprobante pivotal, sets mínimos de desbloqueo).
- **Change requests**: severidad con SLA, checklist, estimación vs real,
  verificación por otra persona que el assignee, rechazo con motivo,
  derivación desde hilo, cola de triage, workload y sugerencia de assignee,
  auto-asignación por expertise/carga/round-robin/fijo/dueño del ancla.
- **Presencia/actividad**: sesiones con heartbeat y expiración, cursor y
  selección, colisiones de selección, follow, colores deterministas por
  usuario, feed de actividad con coalescing, typing indicators, borradores
  con autosave, read receipts exactos.
- **Notificaciones y digest**: reglas por usuario (ventana, batch mínimo,
  quiet hours que cruzan medianoche con offset UTC, kinds muteados, canales
  por kind, urgente que rompe quiet hours), router inmediato/digest/defer/
  suppressed, dedupe, inbox con unread, presets y preview, warnings de
  deadline, escalado por fracción de deadline/SLA con cooldown.
- **Conflictos de edición concurrente**: version vectors (causalidad,
  concurrencia, merge, encode/decode), detección por campo con clasificación
  (same-field/status/assignee/anchor/delete-vs-edit) y estrategia sugerida,
  merge tres-vías de campos y sets, OT de texto para inserts/deletes
  concurrentes con convergencia verificada, merge de réplicas offline
  (hilos, rondas, gates) con conflictos reportados, nunca adivinados.
- **Audit trail**: append-only con cadena SHA-256, verificación de
  manipulación, restore que rechaza cadenas rotas, queries, export,
  segmentos de archivo y plan de retención.
- **Soporte**: store en memoria con índices (assignee/tag/status), búsqueda
  con scoring/facetas/paginación + índice invertido incremental + DSL de
  consulta (`tag:audio status:open @editor is:orphaned`), métricas
  (resolución mediana/p90, heatmap, stale, burndown, digest semanal),
  serialización determinista canónica + JSON propio con parser estricto,
  snapshot completo con fingerprint, import CSV de herramientas externas,
  export Markdown/CSV, webhooks firmados HMAC-SHA256 con reintentos
  backoff+jitter determinista, share links con token hasheado/expiración/
  límite de usos, moderación (reportes, auto-hide, slow mode), rate limiting
  token-bucket, política de contenido/duplicados, disponibilidad y deadlines
  en horario laboral, anclaje a transcripción con relocalización fuzzy,
  playback de review (markers, playlist, capítulos), diff entre versiones,
  validación cruzada de entidades, modelo UI (atajos, autocomplete de
  menciones, respuestas canned) y servicio orquestador que enforce
  capabilities y emite auditoría/eventos/notificaciones.

## Librerías primero (investigación 2026-12-30)

| Pieza | Librería evaluada | Licencia | Targets / mantenimiento | Decisión |
|---|---|---|---|---|
| CRDT / merge concurrente | Automerge (core Rust) + bindings KMP comunitarios (`automerge-kmp` 0.1.x/0.2.x, UniFFI) | MIT (core y binding; parte Apache-2.0) | JVM/Android/iOS/macOS en el binding comunitario; **pre-1.0, mantenedor único** | No adoptar todavía: riesgo de madurez para datos de producción. Merge propio tres-vías + version vectors detrás de interfaces; reevaluar si llega a 1.x o binding oficial multiplatform. |
| CRDT texto | Yjs / y-crdt (yrs) | MIT | JS maduro; bindings Kotlin fragmentados/inactivos, JVM-only | Descartado para KMP: sin binding Kotlin completo y mantenido. OT propio acotado a cuerpos de comentario. |
| Serialización | kotlinx.serialization (JetBrains) | Apache-2.0 | KMP completo JVM/JS/Native/Wasm, mantenimiento activo, plugin en lockstep con Kotlin | **Buena opción para el host**: adaptador detrás de `TextCodec`/formas JSON propias; el core compilado acá no la incluye por contrato (sin dependencias externas en esta VM). |
| Transporte realtime | Ktor WebSockets (JetBrains) | Apache-2.0 | Cliente KMP (JVM/Android/Native/JS/Wasm), servidor JVM; activo | **Buena opción para el host**: adaptador detrás de `RealtimeTransport` con `FakeTransport` testeado; no fingir integración no verificada acá. |
| Presencia/comentarios hosted | Liveblocks y similares | Servicio JS hosted | Sin SDK Kotlin/KMP | Descartado: dependencia de servicio externo y sin cliente Kotlin. |
| Dominio review (anclas a frames, gates, rondas) | — | — | Ninguna librería Kotlin/KMP cubre semántica de revisión de video | Desde cero, declarado. Es el valor del paquete. |

No se finge integración: los puertos (`CollabStore`, `RealtimeTransport`,
`TextCodec`, `CollabClock`, `IdGenerator`) tienen implementación en memoria/
fake testeada, y el host conecta Ktor/kotlinx.serialization/persistencia real.

## Verificación

- 45 archivos main, 8.602 líneas; 20 archivos test, 3.156 líneas;
  total 11.758 líneas (objetivo ~12.000; se entrega levemente por debajo
  antes que rellenar).
- Compilación solo de este paquete con
  `~/workspace/tools/kotlin/kotlinc/bin/kotlinc` (main+tests, classpath
  JUnit Jupiter API 5.11.3 de `~/workspace/video-studio-300k/tools/`) y
  corrida con `junit-platform-console-standalone-1.11.3.jar`
  `--select-package com.rotalex.videostudio.core.engine.collab`:
  **208 tests, 208 verdes, 0 fallos**.
- Re-verificación independiente 2026-12-30 (solo este paquete, sin tocar
  otros): `JAVA_HOME=$HOME/workspace/tools/jre-21/current`,
  `kotlinc -J-Xmx384m -J-XX:+UseSerialGC`; main completo en una pasada
  (exit 0), tests en 2 chunks de 10 archivos (exit 0 en ambos), corrida
  JUnit console standalone: 208 found / 208 started / **208 successful /
  0 failed / 0 skipped**, 24 containers OK, exit 0. Sin correcciones de
  código necesarias y sin tests borrados ni renombrados. Paquete
  autocontenido: sin imports fuera de `kotlin.*`, `java.*`, `org.junit.*`
  y el propio `collab`. Esto no cierra el número: cierre solo tras merge +
  CI verde en SHA exacto + verificación en el repo.

## Límites honestos

- Sin persistencia real ni red: store en memoria y transporte fake; el host
  aporta DB/WebSockets.
- Sin base de datos de zonas horarias: quiet hours/disponibilidad usan offset
  UTC fijo que el host resuelve (DST incluido).
- OT acotado a un cuerpo de comentario; no es un CRDT de documento completo.
- Merge de réplicas resuelve lo no ambiguo y reporta el resto; no hay
  resolución automática de conflictos de estado/anchor (manual a propósito).
- Timecode no-drop; drop-frame 29.97 queda fuera.
- Percentiles nearest-rank, declarados como tales.
