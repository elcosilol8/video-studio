# Número 88 — Cuentas, proyectos, equipos, permisos y cuotas (paquete `factory`)

Estado: código entregado en staging, **no cerrado** (cierre solo tras merge +
CI verde en SHA exacto + verificación, según flujo de Jessica).

## Qué resuelve

La fábrica determinista de video-studio es multi-cuenta: varias cuentas,
varios proyectos por cuenta, equipos con roles, y una IA que opera por
MCP/CLI con permisos acotados. Este número es el núcleo de dominio de esa
capa: cuentas, planes, membresías, equipos, permisos, invitaciones, API
keys, cuotas, facturación (modelo), auditoría, políticas, notificaciones,
webhooks, compliance y onboarding. Sin dependencias externas, Kotlin puro
JVM, determinista (tiempo como parámetro epoch-segundos, RNG con semilla).

## Archivos (destino `core/engine/.../factory/`)

| Archivo | Contenido |
|---|---|
| `FactoryCore.kt` | Errores tipados, `FResult`, validación acumulativa, IDs deterministas por tipo, RNG con semilla, reglas de texto (slug/email/color/contraste WCAG/levenshtein), `Money` en unidades menores, ventanas de tiempo |
| `FactoryTime.kt` | Matemática de fechas civiles exacta (days-from-civil), períodos de facturación anclados, semana ISO, días hábiles, offsets fijos, etiquetas relativas |
| `Plans.kt` | 6 tiers (Free→Enterprise + Internal), 28 feature gates, evaluación de cambio de plan con bloqueantes, prorrateo, plan más barato para requisitos |
| `Accounts.kt` | Cuenta, estados con máquina de transiciones, brand kit con chequeo de contraste, settings, slugs reservados, feature overrides |
| `Members.kt` | Usuarios, membresías, equipos, contabilidad de asientos, guard de último owner |
| `Permissions.kt` | Catálogo de 129 permisos (recurso × acción × riesgo × roles por defecto), 9 roles, scopes, grants con expiración, roles custom con guard anti-escalada |
| `Authorization.kt` | Evaluación con precedencia deny > allow > custom > rol, intersección con scopes de API key, re-autenticación para permisos críticos, delegación, asignación de roles |
| `Invitations.kt` | Invitaciones con token hasheado, expiración, reenvío con cooldown/cap, validación de emisión (asientos, duplicados, owner), bulk |
| `ApiKeys.kt` | API keys con scopes, presets de mínimo privilegio, allowlist IP/CIDR, rotación con linaje, autenticación, claves stale |
| `Quotas.kt` + `QuotaEngine.kt` | 20 dimensiones (gauge/período/concurrente), ledger, reservas con TTL (reservar→commit actuals), overage con precio, alertas por umbral, forecast de agotamiento, atribución por actor/recurso, ajustes auditados |
| `Billing.kt` | Suscripciones (trial, asientos extra, renovación, cancelación), facturas con impuestos y numeración, escalera de dunning, MRR/ARR |
| `AuditLog.kt` | Auditoría append-only con cadena de hashes verificable, consultas, export CSV, poda con checkpoint |
| `RateLimit.kt` | Token bucket y ventana deslizante deterministas, registro por plan, backoff con jitter sembrado |
| `Ownership.kt` | Transferencia de ownership con aceptación, borrado con gracia de 30 días y legal hold, orden del switcher multi-cuenta |
| `PolicyEngine.kt` | Políticas ABAC que solo acotan (nunca amplían) permisos de rol; plantillas: IA no publica, no publicar fines de semana, cliente requiere review, guest solo compartidos |
| `Notifications.kt` | 25 tipos, preferencias, quiet hours con bypass urgente, digest, inbox |
| `Webhooks.kt` | Endpoints, eventos, firma con tolerancia de reloj, reintentos con backoff, auto-disable por fallos |
| `Compliance.kt` | Regiones/locales/monedas, ledger de consentimientos, solicitudes de datos con deadline 30d, SSO OIDC/SAML (modelo), plan de sincronización SCIM |
| `Onboarding.kt` | Plan de onboarding por tipo de cuenta/plan, progreso, scaffolding de carpetas/proyectos/tags |
| `AccountRepository.kt` | Store en memoria de referencia: concurrencia optimista por revisión, unicidad de slug/email, outbox de eventos, chequeo de integridad referencial |
| `AccountService.kt` | Fachada: crear cuenta, invitar/aceptar, cambiar rol, remover, equipos, cambio de plan, overview; auditoría + outbox en cada mutación |
| `AccessReview.kt` | Revisión periódica de accesos (owner único, claves stale, IA que publica), matriz de permisos Markdown, simulación what-if de cuotas |
| `Sessions.kt` | Sesiones web/Android/CLI/MCP con rotación de refresh y detección de reuso, elevación temporal, cap por usuario, guard de login con lockout progresivo |
| `FactoryFacade.kt` | Composition root: bootstrap completo de cuenta, health, mantenimiento (reservas expiradas, vencimientos, purga), switcher |

## Decisiones

- **Permisos como datos**: el catálogo es la única fuente de verdad; la UI,
  la API y el MCP leen de ahí. Riesgo por permiso alimenta confirmaciones y
  auditoría. La IA (`AI_AGENT`) no puede publicar por defecto y una política
  lo refuerza aunque se le conceda el permiso.
- **Cuotas con reservas**: un render reserva minutos estimados y commitea
  los reales; reservas abandonadas expiran. Dimensiones con overage
  (videos, minutos, exports) no frenan en seco: cobran excedente. Gauges
  (proyectos, storage, asientos) frenan.
- **Determinismo**: nada lee reloj de pared ni aleatoriedad sin semilla.
  Hashes FNV-1a propios (portables, no criptográficos: ver límites).
- **Dinero en unidades menores** (`Long`), nunca flotante.
- **Repositorios en memoria como contrato**: la semántica (revisiones,
  unicidad, outbox) es la que debe preservar el adaptador SQL futuro.

## Librerías primero (investigación declarada)

El contrato pide Kotlin puro sin dependencias en el código compilado acá;
las librerías quedan como adaptadores propuestos detrás de las interfaces
propias, **no integradas ni verificadas en esta VM**:

| Necesidad | Candidata | Licencia | Targets | Nota |
|---|---|---|---|---|
| Serialización JSON de manifiestos/API | kotlinx.serialization (JetBrains) | Apache-2.0 (verificado en Maven Central/GitHub, 2026-12-30) | JVM/JS/Native multiplatform | Reemplazaría `MiniJson` en el adaptador; el formato de manifiesto ya es JSON estable. Alternativa descartada: Gson/Moshi (solo JVM, reflexión). Tamaño no medido acá: medir al integrar. |
| Fechas con zonas/DST reales | kotlinx-datetime (JetBrains) | Apache-2.0 (verificado en GitHub/Maven Central, 2026-12-30) | Multiplatform; API marcada beta/alpha según versión | `FactoryTime` cubre UTC + offsets fijos sin DST; si se necesitan zonas IANA con DST, adaptador detrás de la misma interfaz. Alternativa descartada: java.time directo (rompe KMP). |
| Persistencia SQL | SQLDelight (Cash App) | Apache-2.0 (verificado en listados de licencias/Maven, 2026-12-30) | Multiplatform (Android/iOS/JVM) | Los repositorios en memoria definen el contrato; SQLDelight daría SQL tipado y migraciones. Alternativa descartada: Exposed (solo JVM). |
| Hashing de tokens en producción | — (JDK `MessageDigest`/HMAC) | — | JVM | FNV-1a es para determinismo de tests; en producción los hashes de tokens/claves deben ser SHA-256/HMAC con sal. Declarado como límite, no fingido. |

## Límites honestos

- Sin persistencia real, sin red, sin pagos: facturación es modelo y
  matemática (prorrateo, impuestos, dunning), no cobra.
- Hashes no criptográficos (ver arriba); comparación constant-time sí.
- Zonas horarias con DST no modeladas: offsets fijos.
- SSO/SCIM es modelo + plan de sincronización; no habla OIDC/SAML real.
- El motor de cuotas es en memoria y de un solo proceso; concurrencia real
  entre workers requiere el adaptador SQL con transacciones.
- Precios de planes/asientos son valores de ejemplo razonables, no
  decisión comercial de Jessica.

## Tests

JUnit5 en `core/engine/src/test/.../factory/`: núcleo/tiempo, cuentas y
planes, permisos/autorización/políticas, invitaciones/API keys/equipos,
cuotas/facturación, auditoría/rate-limit/notificaciones/webhooks/compliance
y fachada end-to-end. Comando y resultado en el reporte del carril.
