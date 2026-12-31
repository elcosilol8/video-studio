# 73 — Preview / scrubbing

## Qué se implementó

Paquete `core/engine/.../preview/`, Kotlin puro (solo stdlib), sin hilos
ocultos: el host maneja `pump()` desde su hilo de render y pasa timestamps
reales; los tests usan tiempo sintético y un renderer falso.

| Archivo | Contenido |
|---|---|
| `PreviewTypes.kt` | `PreviewQuality` (PROXY/HALF/FULL), `FrameKey` (composición+frame+revisión, hash estable, forma canónica), `PreviewFrame`, `PreviewRequest`/prioridades, `PreviewOutcome`, `CancellationToken`, `FrameClock`, `RenderCostModel` (EWMA por tier) |
| `GenerationGate.kt` | Latest-wins por generaciones, `InFlightRegistry`, `LatestWinsMailbox`, `SettleDebouncer` |
| `RamLruCache.kt` | Caché RAM LRU acotada por bytes, pinning del frame en pantalla, upgrade proxy→full sin downgrade, invalidación por revisión |
| `CasContract.kt` | Contrato CAS (`CasStore`), implementación in-memory de referencia con verificación de integridad, GC por referencias + LRU, `StillIndex` (solo stills exactos, serializable) |
| `ScrubPlanner.kt` | 31 easings, `ScrubVelocityTracker` (EWMA + predicción), `GopLayout`, `ScrubPlanner` (proxy predicho / proxy→full / full directo + prefetch), `PreviewWorkQueue` (heap por prioridad, luego generación más nueva) |
| `PreviewCoordinator.kt` | Orquesta todo: scrub/settle/still, edición de documento, métricas, regla de display |

## Decisiones

- **Latest-wins por generaciones.** Cada intención del usuario abre una
  generación nueva y cancela el token de la anterior. Solo la generación
  actual puede publicar; un render viejo que termina tarde se descarta en
  la frontera de publicación y se cuenta en `droppedStale`. Re-publicar la
  misma generación está permitido para el upgrade proxy→still.
- **Proxy nunca es still exacto.** `PreviewFrame.isExactStill` solo es
  verdadero en FULL. La caché no satisface un lookup FULL con un proxy, el
  `StillIndex` rechaza proxies, y `requestStill` nunca se sirve desde un
  proxy. La UI puede badgear el proxy con `displayedIsExactStill`.
- **Orden de servicio:** RAM LRU → CAS (solo FULL) → render. El still
  exacto renderizado se guarda en CAS y se indexa por `FrameKey`, así
  sobrevive reinicios y evictions de RAM.
- **Clave con revisión.** Editar el documento bumpea la revisión: las
  claves viejas quedan huérfanas sin recorrer la caché, y
  `onDocumentEdited()` además purga cola, cancela en vuelo e invalida
  entradas viejas de RAM e índice.
- **Planificador según velocidad y costo.** Scrub rápido (>120 fps de
  playhead): proxy del frame de aterrizaje predicho primero. Scrub lento /
  settle: full directo si el `RenderCostModel` dice que entra en el
  presupuesto de frame; si no, proxy y después full. Prefetch en la
  dirección de viaje, con bonus si comparte GOP con la posición actual.
- **Cancelación cooperativa.** El renderer recibe un `CancellationToken` y
  debe abortar con `PreviewCancelledException`; si igual devuelve un
  frame, el gate lo descarta como stale. Deadlines por request incluidos.

## Límites / no incluido

- Sin concurrencia interna: la serialización es contrato del llamador
  (hilo UI/coordinador). Un host multihilo debe serializar `pump()` o
  envolver el coordinador.
- CAS: solo contrato + in-memory. La implementación en disco debe matchear
  la semántica observable de `InMemoryCasStore` (idempotencia, integridad,
  GC con referencias). La dirección de contenido es un hash FNV-1a de 128
  bits propio, no SHA-256: alcanza para dedup local, no es una garantía
  criptográfica.
- El renderer es una interfaz (`PreviewRenderer`); conectar el motor de
  composición real queda fuera de este número.

## Verificación

Tests JUnit5 en `preview/PreviewTest.kt`: tipos/claves, gate latest-wins,
mailbox, debouncer, LRU (eviction, pinning, no-downgrade), CAS
(idempotencia, corrupción, GC), planner (fast/settle/still), cola de
trabajo y coordinador end-to-end (settle exacto, still nunca desde proxy,
recarga desde CAS, supersede en scrub, edición, fallo de render, upgrade
sin downgrade).
