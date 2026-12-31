# Número 101 — Plataforma: seguridad, backup, migraciones, import/export, actualización

Paquete: `core/engine/.../platform/` (archivos `PlatformCore.kt`, `Crypto.kt`,
`AccessControl.kt`, `Sessions.kt`, `Audit.kt`, `Backup.kt`, `Migrations.kt`,
`ImportExport.kt`, `Updates.kt`, `Hardening.kt`). Kotlin puro JVM, sin
dependencias externas en el código compilado acá, determinista: el tiempo es
parámetro y la aleatoriedad es con semilla (`SeededRandom` SplitMix64). No
toca paquetes del zip de diseño ni de otros carriles; compila standalone.

## Qué incluye

- **Cripto detrás de interfaces propias**: SHA-256/512, HMAC, HKDF, PBKDF2,
  AES-256-GCM (JCA), sealed boxes con rotación de claves, envelope encryption,
  Merkle root/proofs, registro de algoritmos con política de importación
  (MD5 prohibido, SHA-1 legacy, etc.).
- **Autorización**: RBAC con herencia + condiciones de atributos (misma
  cuenta, step-up reciente, tipo de principal), deny explícito gana, decisión
  explicable con razones. Catálogo de 99 permisos de fábrica con riesgo
  (HIGH/CRITICAL auditados, CRITICAL exige step-up), roles viewer→owner y
  rol `ai-agent` de mínimo privilegio, reglas guardián (la IA no publica ni
  borra directo, anónimo no hace nada).
- **Sesiones/tokens**: tokens firmados HMAC `v1.<payload>.<tag>`, expiración
  con skew, revocación por token/familia/sesión, rotación de refresh con
  detección de reuso (revoca la familia), higiene de sesiones/dispositivos.
- **Auditoría**: log append-only encadenado por hash (57 tipos de evento con
  severidad y retención), verificación con primer índice roto, rechazo de
  claves secretas en detalles, reloj monótono.
- **Backup**: chunks direccionados por contenido (SHA-256) con dedup,
  chunking fijo y content-defined, diff incremental, retención GFS
  (diaria/semanal/mensual/anual + minKeep + padres de incrementales siempre
  conservados), verificación missing vs corrupt, plan de restore con guardas
  (cross-account, schema más nueva, chunks faltantes) antes de escribir,
  GC de chunks huérfanos, perfiles de backup.
- **Migraciones**: pasos versionados con checksum, planificación por BFS
  entre versiones, transforms declarativos sobre registros (add/rename/drop/
  split/merge/map/coerce/normalize/rename-table/drop-table), pasos
  destructivos exigen backup, dry-run, detección de pasos editados tras
  aplicar, estrategia de rollback (reversa vs restore), cadena de schema de
  plataforma v1→v20.
- **Import/export**: JSON estricto propio (sin claves duplicadas, profundidad
  y tamaño acotados, surrogates), bundle con hash de manifiesto y por
  entidad, validación previa (formato/schema/kinds/referencias/tamaños),
  estrategias de conflicto (skip/overwrite/newer/duplicate con remapeo
  determinista de ids/fail), orden topológico de importación.
- **Actualización**: SemVer completo (prerelease/build, rangos ^ ~ >= x),
  manifiesto firmado, rollout escalonado monótono por bucket determinista,
  canales nightly/beta/stable/LTS, mandatory/min-supported, elegibilidad de
  rollback según schema y backup pre-update, parseo de release notes,
  schedules de rollout.
- **Hardening**: paths relativos seguros (zip-slip, backslash, nombres
  reservados Windows), plan de extracción anti zip-bomb con allowlist,
  política de contraseñas (NIST: longitud + blocklist), rate limiter token
  bucket, throttle de login con backoff exponencial, redacción de secretos,
  sniffing por magic bytes y mismatch extensión/contenido.

## Librerías primero (investigación declarada)

Verificado por búsqueda web el 2026-12-30; nada de esto está integrado en
esta VM, son adaptadores propuestos detrás de las interfaces del paquete:

| Necesidad | Librería | Licencia / mantenimiento / targets | Decisión |
|---|---|---|---|
| AEAD + keysets | Tink (`com.google.crypto.tink`) | Apache-2.0; Java/Android, C++, Go, Python; **sin target Kotlin Multiplatform**; repo movido a `tink-crypto`, releases activas (1.24.0 según Maven) | Adaptador de `AeadCipher`/`KeyProvider` en JVM/Android; acá AES-256-GCM JCA como implementación standalone |
| Password KDF | Argon2id vía Bouncy Castle o libsodium | Bouncy Castle: licencia MIT-style; JVM/Android | Adaptador de `PasswordKdf`; PBKDF2-HMAC-SHA256 600k iteraciones como piso standalone |
| Migraciones SQL | SQLDelight | Apache-2.0; KMP (Android/iOS/JVM/JS/Native), migraciones `.sqm` verificadas en compilación, 2.4.1 (2026-10) | Motor SQL recomendado si el store es SQLite; este paquete aporta path/checksum/backup/rollback y transforms no-SQL |
| JSON + IO | kotlinx-serialization + Okio | Apache-2.0 ambos; JetBrains/Square; KMP completo; releases activas 2026 | Adaptador de parser/IO en producción; el JSON propio acá mantiene el paquete sin dependencias y la semántica testeable |
| Firmas de update | Ed25519 (JCA 15+ o Tink) | — | Mismo payload canónico que el HMAC actual; cambiar verificador, no formato |

Descartadas: criptografía casera (solo algoritmos estándar JCA), Flyway/
Liquibase para el cliente (pensados para servidor JVM; SQLDelight cubre KMP),
JWT con librería externa para sesiones internas (el formato propio es
mínimo y auditado; si se expone a terceros, evaluar JOSE).

## Límites honestos

- Nonces/sales/ids los aporta el caller: producción debe usar CSPRNG/UUID;
  acá son parámetros para determinismo y tests.
- La firma de manifiestos de update es HMAC (clave compartida) hasta pasar a
  Ed25519; no distribuir la clave HMAC en clientes públicos.
- Retención GFS usa buckets aritméticos UTC (día/semana=7d/mes=30d/año=365d),
  sin base de zonas horarias.
- El JSON propio no pretende reemplazar kotlinx-serialization en producción.
- Sin persistencia: manifests, cadenas y planes son valores; el wiring
  (archivos/SQLDelight/object storage) queda fuera del paquete.
- Número no cerrado: cierre solo tras merge + CI verde en SHA exacto.
