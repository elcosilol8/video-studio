# Número 94 — MCP/skill para IA (`mcp2`)

Profundiza la idea 53 sin tocar el paquete `mcp` del zip de diseño. Paquete
nuevo standalone: `core/engine/src/main/kotlin/com/rotalex/videostudio/core/engine/mcp2/`
y tests en la ruta espejo de `src/test`. Kotlin puro JVM, sin dependencias
externas en el código compilado acá; tiempo siempre como parámetro.

## Qué entrega

- **Catálogo de operaciones** (`Catalog.kt`, `Operations.kt`): 68 tools
  (`account.*`, `members.*`, `projects.*`, `videos.*`, `scenes.*`,
  `assets.*`, `presets.*`, `templates.*`, `renders.*`, `publish.*`,
  `channels.*`, `analytics.*`, `recipes.*`, `approvals.*`, `audit.*`,
  `search.global`, `factory.*`, `quota.get`, `comments.list`). Cada una
  declara scope, risk tier (read/write/expensive/destructive/publish/admin),
  schema de entrada, modelo de costo, ejemplo válido y modos de fallo. Del
  descriptor se derivan tools/list, validación, permisos, dry-run, costo,
  aprobación, skill y tests de conformidad: una sola fuente, sin drift.
- **Pipeline de ejecución** (`Executor.kt`): resolver tool → presupuesto de
  payload → validación de schema + defaults → política (cuenta, vigencia,
  deny rules, scope, proyecto, tier) → replay de idempotencia (un reintento
  ya ejecutado no ejecuta nada: no lo frenan los gates de dry-run/aprobación,
  sí la política) → gate de aprobación → gate de dry-run
  → rate limit + cuotas → handler → liquidación de costo,
  ledger y auditoría. Toda salida, incluidas denegaciones, se audita.
- **Permisos** (`Permissions.kt`): scopes `recurso:acción` sin `*:*`, roles
  viewer/creator/publisher/admin/owner, grants por cuenta y proyecto,
  deny-beats-allow, delegación solo atenuante (scope/proyecto/tier/vigencia
  subconjunto del padre), revocación en árbol. Defaults estrictos para
  agentes IA: dry-run obligatorio y aprobación desde destructive.
- **Dry-run** (`DryRun.kt`): el handler corre contra un snapshot del estado;
  el plan trae efectos, diff de estado campo a campo, costo estimado, score
  de riesgo, warnings y precondiciones. El `planToken` ata tool + argumentos
  efectivos + fingerprint de estado + expiración; aplicar con estado movido
  devuelve `plan_state_stale`, no aplica a ciegas.
- **Aprobaciones** (`Approvals.kt`): la llamada se congela con efectos y
  costo; decide un humano (nunca el solicitante), quorum por tier (admin=2),
  expiración, y consumo atado al fingerprint de argumentos: aprobar "borrar
  A" no ejecuta "borrar B".
- **Recetas** (`Recipes.kt`, `RecipeRunner.kt`): grafos de datos, no código.
  Variables tipadas, templates `{{var}}`/`{{steps.id.campo}}` con tipos,
  condiciones seguras (comparaciones + and/or/not/contains, sin funciones),
  loops acotados, dependencias con orden topológico, gates de aprobación,
  compensaciones en orden inverso, checkpoints para reanudar tras aprobación
  y reintentos con idempotencia determinista. Validación previa: tools
  desconocidas, ciclos, variables no ligadas y publish sin aprobación se
  rechazan antes de guardar. Incluye 3 recetas built-in (weekly-batch,
  publish-ready, audit-review) y codec JSON ida/vuelta.
- **Auditoría** (`Audit.kt`): log append-only encadenado por SHA-256 sobre
  JSON canónico, argumentos redactados + fingerprint del original, export
  JSONL, verificación con primer eslabón roto, archivo por prefijo con
  ancla verificable, resumen y señales de anomalía (ráfagas de denegación,
  destructivas, costo, barrido de tools).
- **Cuotas/costo/idempotencia** (`Quotas.kt`): token bucket por principal
  (lecturas/escrituras), cuotas por ventana capa cuenta+principal, ledger
  estimado-vs-real por tool, store de idempotencia con replay/conflicto.
- **Protocolo MCP** (`Protocol.kt`, `Resources.kt`): JSON-RPC 2.0, handshake
  `initialize` con negociación de versión (2025-06-18/2025-03-26/2024-11-05),
  sesiones con expiración, tools/list filtrado por grant y paginado,
  tools/call con extensiones de fábrica en `_meta` (`dryRun`, `planToken`,
  `approvalId`, `idempotencyKey`), errores de ejecución como `isError` para
  que el modelo se autocorrija y errores de protocolo para el cliente,
  resources por URI template con scope, prompts, completion, elicitation
  (rechaza campos secretos por construcción) y sampling denegado por
  defecto con presupuesto cuando se habilita.
- **Skill generada** (`Skill.kt`): SKILL.md + manifiesto JSON generados del
  catálogo y filtrados por grant, con reglas, workflow, tools, recetas y
  tabla de errores. Perfiles de servidor (read-only/creator/publisher/ci)
  validados como un todo.
- **Estado de referencia + handlers** (`FactoryState.kt`, `Handlers.kt`):
  implementación en memoria de las 68 operaciones con aislamiento por
  cuenta, concurrencia optimista (`expectedVersion`), precondiciones
  explícitas, efectos declarados y contenido no confiable cercado. Es el
  fake testeado contra el que se verifica toda la superficie; los adapters
  reales (factory/web/cli2) deben preservar esta semántica.
- **Batch, métricas, tokens, notificaciones, bundles** (`Batch.kt`,
  `Metrics.kt`, `TokenAuth.kt`, `Notifications.kt`, `ImportExport.kt`):
  lotes planificados como unidad (best-effort o rollback de estado atómico;
  publish/admin nunca en batch), métricas derivadas del audit (por tool y
  principal, percentiles, exposición Prometheus, health report), tokens
  bearer con hash almacenado/rotación con gracia/higiene, notificaciones
  por sesión con cola acotada que descarta progreso antes que eventos
  críticos, y bundles portables de recetas/presets/templates con checksum
  y modos de conflicto (fail/skip/rename) — la autoridad nunca viaja.
- **Conformidad** (`Conformance.kt`): cliente MCP falso + 5 escenarios
  (handshake/descubrimiento, dry-run→apply, gate de aprobación, filtrado
  por permisos, cadena de auditoría) reutilizables contra el transporte real.
- **Base** (`Json.kt`, `Schema.kt`, `Safety.kt`, `Errors.kt`): JSON con
  parser con límites, forma canónica, JSON Pointer/diff/merge-patch,
  SHA-256 puro, RNG con semilla; JSON Schema subset con validador que
  reporta todas las violaciones, formatos de fábrica, semver, defaults y
  ejemplos generados; redacción de secretos, guardas de path/URL (SSRF),
  cercado de contenido no confiable, presupuestos de payload; taxonomía de
  errores con códigos estables y clasificación de reintento.

## Librerías (regla Jessica 2026-12-30)

- **MCP Kotlin SDK oficial** — `io.modelcontextprotocol:kotlin-sdk`
  (verificado en Maven Central: 0.16.0, licencia MIT, organización
  Anthropic/modelcontextprotocol). Es la opción correcta para transporte
  stdio y streamable HTTP. Queda **detrás de la interfaz propia
  `McpTransport`** + fake testeado (`FakeTransport`, `FakeMcpClient`): el
  adapter de producción traduce mensajes del SDK a `JsonObject` y delega en
  `McpDispatcher`. No se fingió integración: el SDK no está en el classpath
  de esta VM y el paquete compila sin él, como exige el contrato.
  Alternativa descartada: implementar transporte HTTP/SSE a mano (reinventa
  el protocolo y sus bordes de auth/sesión) y SDKs de terceros no oficiales.
- **Serialización JSON**: no se adoptó kotlinx.serialization en este paquete
  porque la superficie necesita forma canónica, diff, redacción y
  fingerprint exactos sobre valores dinámicos; el modelo propio es chico y
  testeado. El adapter SDK convierte su `JsonElement` en el borde. Si el
  repo ya trae kotlinx en el módulo destino, la conversión es mecánica.
- **JSON Schema**: no hay validador KMP maduro y liviano que cubra el subset
  con errores orientados a modelo (todas las violaciones con punteros);
  validador propio con keywords no soportadas rechazadas en construcción,
  no ignoradas en silencio.

Dependencia propuesta para el repo (solo módulo de transporte, no core):
`io.modelcontextprotocol:kotlin-sdk` fijada tras verificar compatibilidad
con la versión de Kotlin del repo al integrar.

## Límites honestos

- El transporte real (stdio/HTTP con el SDK) y la autenticación OAuth del
  endpoint remoto no están en este paquete: quedan para la integración,
  detrás de `McpTransport` y del grant ya autenticado que recibe la sesión.
- Los handlers corren contra estado en memoria de referencia; persistencia,
  worker de renders real y publicación real pertenecen a factory/publish.
  El avance de renders es simulado y determinista (30 s) para poder probar
  el flujo completo.
- `recipes.run` ejecuta sincrónico con checkpoints; un scheduler que
  persista runs y reanude tras reinicio es trabajo de integración.
- Sampling y elicitation están modelados y guardados, no conectados a un
  cliente real.

## Verificación

Verificado 2026-12-30: compilación standalone del paquete (25 archivos
main, 12.035 líneas; 7 archivos de test, 1.905 líneas, 8 clases) con
kotlinc de `~/workspace/tools/kotlin` y JRE 21, en chunks por orden de
dependencias con heap acotado (`-J-Xmx320m`, SerialGC) porque la
compilación de una sola pasada murió OOM dos veces con los demás carriles
compilando en paralelo; tests con JUnit Platform Console Standalone
5.11.3 (`tools/`): **86 tests, 86 verdes, 0 fallos, 0 salteados**.
La primera corrida dio 82/86; se corrigió el código (no los tests):
replay de idempotencia antes de los gates de dry-run/aprobación,
ventanas de cuota que no se destruyen al consultar la siguiente, y
validación de recetas que reconoce outputs de pasos dentro de loops.
Número **no cerrado**: cierre solo tras merge, CI verde en SHA exacto y
verificación, según el flujo de Jessica.
