# Número 90 — Backend webapp: rutas, sesiones, API de fábrica, SSE de progreso

Carril C, paquete `web`
(`core/engine/src/main/kotlin/com/rotalex/videostudio/core/engine/web/`).
Código/KDoc en inglés, este doc en español. Sin dependencias externas en el
código compilado acá; compilación standalone del paquete, sin tocar paquetes
del zip de diseño ni otros carriles.

## Qué quedó implementado

- **Primitivas HTTP propias** (`HttpCore.kt`): métodos/estados, headers
  case-insensitive multi-valor con rechazo de inyección/folding, percent-codec,
  query params, content-types, cookies con reglas `__Host-`/`__Secure-`,
  `Cache-Control`, ETags fuertes/débiles, rangos (simple/sufijo/multi),
  negociación `Accept`/`Accept-Encoding`, RNG con semilla (SplitMix64).
- **JSON estricto** (`Json.kt`): parser con límite de profundidad/tamaño,
  rechazo de claves duplicadas, números con lexema crudo (ids de 64 bits no
  pasan por `Double`), pretty-print, builder DSL, JSON Pointer (RFC 6901),
  merge-patch (RFC 7386), diff, forma canónica + fingerprint SHA-256.
  Seam `JsonCodec` para delegar a kotlinx.serialization en el adaptador.
- **Errores** (`Problems.kt`): RFC 9457 `application/problem+json` con código
  estable, errores por campo acumulados (`Validator`), cuota 402 con detalle,
  cursores de paginación opacos firmados (HMAC) atados al orden.
- **Router** (`Routing.kt`): patrones por segmentos con parámetros tipados
  (`<id>`, `<slug>`, `<int>`, `<uuid>`), wildcard final, precedencia
  estático > tipado > parámetro > wildcard, detección de conflictos al
  registrar, reverse routing, 405 + `Allow`, HEAD→GET, normalización de path,
  versionado `/api/v1` con headers `Deprecation`/`Sunset`.
- **Middleware** (`Middleware.kt`): pipeline componible y testeable sin socket:
  request-id, headers de seguridad (HSTS/CSP/COOP/Permissions-Policy), CORS
  con credenciales solo con orígenes explícitos, rate-limit token-bucket con
  tiempo inyectado, límite de body, content-type JSON, GET condicional (304),
  negociación de compresión + gzip, access log con ids redactados, manejo de
  errores sin filtrar stack traces, `Idempotency-Key` con replay y detección
  de reuso con body distinto.
- **Sesiones y auth** (`SessionsAuth.kt`, `AuthFlows.kt`): sesiones con cookie
  firmada HMAC, timeout idle/absoluto, remember-me, rotación, tope por usuario
  con expulsión de la más vieja, listado/revocación; CSRF double-submit +
  chequeo de Origin; PBKDF2-HMAC-SHA256 (210k iteraciones, rehash al subir el
  costo, verificación dummy para no filtrar existencia de emails); lockout de
  login exponencial; API keys `vsk_live_` guardadas solo como SHA-256 con
  scopes y expiración; tokens firmados de un propósito (reset/invite);
  códigos de un uso; TOTP RFC 6238 con ventana ±1, base32, códigos de
  recuperación; OAuth/OIDC authorization-code + PKCE S256 (modelo y
  validación; el intercambio HTTP es del adaptador); política de elevación
  para acciones sensibles.
- **API de fábrica** (`FactoryDomain.kt`, `FactoryApi.kt`,
  `FactoryApiMedia.kt`, `FactoryApiCollab.kt`): ~70 rutas versionadas —
  registro/login/logout/me/sesiones, cuentas, miembros e invitaciones,
  API keys, auditoría, proyectos (CRUD, duplicar, papelera/restaurar/borrado
  permanente), videos (CRUD, documento PUT/PATCH merge-patch, versiones,
  duplicar, mover, bulk), renders (crear/listar/cancelar/reintentar),
  assets con subida chunked resumible, plantillas, presets, búsqueda,
  webhooks, comentarios de revisión con hilos, notificaciones, share links
  públicos + oEmbed, feature flags, health/ready/OpenAPI.
  Reglas transversales: scope por cuenta (ids de otra cuenta = 404, no 403),
  permisos por rol (viewer/editor/admin/owner) + scopes de API key, cuotas
  por plan (proyectos/miembros/storage/minutos de render/concurrencia),
  ETag/`If-Match` para concurrencia optimista, paginación por cursor con
  búsqueda/filtros/orden validados, auditoría y eventos SSE por mutación.
  Repositorio detrás de interfaz `FactoryRepository` con fake en memoria
  testeado (`InMemoryFactoryRepository`): el paquete `factory` (#88/#89)
  implementa la interfaz real sin cambiar handlers.
- **SSE de progreso** (`Sse.kt`): codec wire + parser incremental (chunks,
  CRLF, comentarios), hub por tópicos `account:<id>`, `account:<id>:jobs`,
  `account:<id>:job:<id>` con aislamiento entre cuentas, buffer de replay
  para `Last-Event-ID` con señal `stream.resync` ante huecos, coalescing de
  progreso por job, cola acotada que descarta progreso viejo antes que
  eventos terminales, heartbeat, tope de suscripciones por usuario, estimador
  ETA EWMA, política de reconexión del cliente con backoff+jitter.
- **Subidas y estáticos** (`UploadsStatic.kt`): sesiones de subida por chunks
  con checksum por chunk y total, sniffing de magic bytes y compatibilidad
  con el MIME declarado, expiración y topes; parser multipart acotado;
  serving estático/SPA seguro contra traversal, caché immutable para assets
  con fingerprint, condicionales y rangos; cola de render con prioridad,
  aging anti-inanición, fairness por cuenta, leases/heartbeat de workers;
  planificador de chunks determinista.
- **Webhooks/comentarios/notificaciones** (`WebhooksComments.kt`): firma
  estilo Stripe `t=…,v1=HMAC`, ventana anti-replay, reintentos con backoff y
  auto-deshabilitado, validación de URL https; comentarios timecodeados con
  hilos, menciones, resolución; aprobaciones por versión; centro de
  notificaciones con colapso de duplicados.
- **Compartir y operación** (`SharingCollab.kt`, `AdminOps.kt`): share links
  con token hasheado, contraseña opcional, expiración/revocación, embed y
  oEmbed/OpenGraph; salud agregada (ok/degraded/down según checks críticos),
  estadísticas de cola de renders (espera/render promedio, antigüedad del
  más viejo), manifiesto de exportación de datos de la cuenta con conteos,
  límites anti-abuso por cuenta y acción con ventana deslizante y
  `Retry-After`, política de retención (papelera 30 días, auditoría 1 año,
  poda de jobs fallidos).
- **Emails transaccionales** (`EmailTemplates.kt`): plantillas texto+HTML
  es/en (verificación, reset, invitación, render listo/fallido) con escape
  HTML y reglas de links; el envío SMTP es del adaptador/mailer.
- **OpenAPI + adaptador** (`OpenApiKtor.kt`): documento OpenAPI 3.1 generado
  desde la tabla de rutas (paths, parámetros, seguridad, respuestas problem),
  lint de rutas para CI, `ServerConfig` con parseo de entorno validado,
  interfaz `HttpServerAdapter`, fake testeado `FakeHttpServer` y especificación
  declarativa del cableado Ktor (dependencias, snippet Gradle, sketch de
  rutas generado, checklist de plugins).

## Librerías primero: investigación y decisión

### Ktor Server — elegida como adaptador (no compilada acá)

- **Qué es**: framework asíncrono Kotlin de JetBrains, coroutines, plugins
  para routing/content-negotiation/auth/CORS/compression/status-pages/
  rate-limit/call-logging; motores Netty/Jetty/Tomcat (JVM) y CIO
  (JVM/Native/JS/Wasm). SSE de servidor desde Ktor 3.0
  (`io.ktor:ktor-server-sse`), con heartbeat y reconexión mejorados en 3.1.
- **Licencia**: Apache-2.0. **Mantenimiento**: activo, releases frecuentes
  (línea 3.x durante 2025-2026), respaldado por JetBrains.
- **Targets**: JVM primero para este backend; CIO deja puerta a binario
  nativo si el VPS lo pide. Cliente y servidor comparten modelo, útil si el
  editor web pasa a Kotlin/JS o Wasm.
- **Tamaño**: núcleo chico, todo plugin; se paga solo lo instalado
  (ver lista exacta en `KtorAdapterSpec.dependencies`).
- **Por qué encaja**: la visión es Kotlin en todo (webapp/Android/CLI/TUI +
  IA por MCP); SSE de progreso es requisito central y Ktor lo trae de
  primera clase; coroutines evitan un hilo por conexión SSE larga.
- **Honestidad**: en esta VM no se compiló contra Ktor (sin red de
  dependencias garantizada y el contrato pide standalone). La integración
  queda como adaptador detrás de `HttpServerAdapter` + spec generada; el
  fake prueba el comportamiento completo sin framework. La IA del repo
  transcribe la spec a un módulo `web-ktor` y corre la misma suite contra
  el servidor real.

### Alternativas descartadas

- **http4k** (Apache-2.0, Kotlin puro, funcional): excelente testeabilidad
  —de hecho este diseño copia esa idea—, pero SSE/WebSockets y el ecosistema
  de plugins son más chicos; quedaría más código propio de transporte.
  Es el plan B natural si Ktor diera problemas: los handlers no conocen el
  framework, solo cambia el adaptador.
- **Javalin** (Apache-2.0, sobre Jetty): API mínima y sólida, pero
  Java-first; coroutines y SSE son agregados, no el centro.
- **Vert.x** (EPL-2.0/Apache-2.0): toolkit reactivo muy capaz, pero impone
  su modelo de event-loop y es más superficie de la que esta API necesita.
- **Spring Boot**: ecosistema enorme, peso y arranque desproporcionados para
  una fábrica local/VPS liviana; va contra el criterio de software liviano.
- **kotlinx.serialization** (Apache-2.0, JetBrains): recomendada en el
  adaptador vía `JsonCodec`; acá el JSON propio evita la dependencia en el
  paquete standalone y garantiza lexemas numéricos crudos.

## Límites honestos

- Sin socket real: el transporte es el adaptador Ktor (spec + fake). TLS lo
  termina el túnel/VPS (decisión previa: sin TLS propio por ahora).
- Repositorio en memoria: persistencia real es de #88/#89 detrás de la
  interfaz. Webhooks/comentarios/notificaciones/share links viven en listas
  del `FactoryApi` hasta que exista esa persistencia.
- El envío de emails (reset/invite) es un seam: el token queda en
  `ctx.attributes` para el mailer; no hay SMTP acá.
- OAuth: se valida el flujo y PKCE; el intercambio de código y userinfo los
  hace el adaptador con el cliente HTTP de Ktor.
- SSE en el dispatch standalone devuelve los frames ya encolados; el adaptador
  mantiene la suscripción abierta y drena `SseSubscription`.
- Cuotas y planes son el modelo de la API; billing real queda fuera.

## Verificación

Paquete `web` completo (#90+#91): 40 archivos main, 10.501 líneas;
17 archivos de test, 3.862 líneas; total 14.363. Compilación standalone
por chunks con kotlinc `-J-Xmx320m -J-XX:+UseSerialGC` (script
`.web-build/compile2.sh`, jars en `.web-build/out/`) y JUnit5 console
standalone 1.11.3: **286 tests, 286 verdes, 0 fallos** (2026-12-30).
Número **no cerrado**: falta integración en el repo, CI verde en SHA
exacto y verificación, según el flujo de Jessica.
