# Número 95 — Publicación, distribución y analytics (`publish`)

Carril G de la continuación ~300k. Profundiza las ideas 51/52 (publicación y
analytics) sin tocar el paquete `design` del zip anterior ni ningún paquete
ajeno. Código nuevo en paquete propio
`com.rotalex.videostudio.core.engine.publish`, compilación standalone, Kotlin
puro JVM sin dependencias externas en el código compilado acá.

## Qué incluye

| Subpaquete | Contenido |
|---|---|
| `core` | Tiempo civil determinista (fecha/hora civil, zonas con transiciones DST como datos, gaps/overlaps con política explícita, ISO-8601), RNG con semilla (SplitMix64, gaussiana, beta/gamma), hashing estable, slugs, conteo de grafemas, claves de idempotencia |
| `platforms` | Perfiles de 10 superficies (Instagram Reels, TikTok, YouTube Shorts/Video, Threads, X, Facebook Reels, LinkedIn, Pinterest, WhatsApp Status) con límites de caption/hashtags/duración/aspecto, política de links, scheduling nativo y capacidades; validación de media con gate de loudness −14 LUFS (−15,5..−13,5) |
| `captions` | Parser (hashtags/menciones/links), selección de hashtags rankeada, adaptación por plataforma (hashtags a primer comentario, links no clicables → referencia a bio, truncado por frontera de oración/palabra/grafema), plantillas es/en/pt, linter con 40 reglas, scoring de hook/caption, UTM y rotación de bio link |
| `calendar` | Recurrencias tipo RRULE (diaria/semanal/mensual, excepciones, count/until), blackouts, detección de conflictos (espaciado, caps diarios/semanales, duplicados), planificador de cola, optimizador de horarios (prior semana×hora + superficie aprendida con shrinkage bayesiano), series y rotación de pilares, temas estacionales |
| `distribution` | Máquina de estados de jobs con transiciones legales, aprobación por post/lote/auto-con-gates, backoff determinista con jitter sembrado, token bucket, cuotas diarias, fanout (best-effort/all-or-nothing/primary-first), adaptadores con taxonomía de 35 errores y clasificación, fake guionado idempotente, verificación post-publicación (caption ausente, cover, visibilidad, deriva), scheduler de cola justo entre cuentas, inbox de aprobaciones con SLA, reglas de crosspost, gate de readiness que agrega todos los chequeos, audit log |
| `metrics` | Catálogo de 46 métricas con unidad/agregación, store de snapshots con dedupe y reparación de contadores, series (deltas, buckets, media móvil, EWMA), estadística (percentiles, MAD, correlación, Welch, dos proporciones, Wilson), retención (curva, diagnóstico, drop más empinado), funnel, cohortes, anomalías robustas y level-shift, velocidad, import CSV/JSON de exports de plataforma (alias es/en, números locales), benchmarks por cuartiles, insights por segmento |
| `decision` | Experimentos A/B con asignación determinista, gate de datos mínimos, tamaño de muestra, bandits (epsilon-greedy/UCB1/Thompson), motor de 40 recomendaciones sobre snapshot de cuenta, vigilancia silenciosa (umbrales de views/interacciones, sin reportar ceros), scoring de contenido, revisión semanal, guardrails anti-thrashing, forecast log-lineal con banda, metas y pace, playbooks de formato |
| `compliance` | Disclosure patrocinado/regalo/afiliado/IA por plataforma, créditos y licencias (CC0/CC BY/NC/ND, atribución), subtítulos SRT/VTT (parse/render/validación de velocidad de lectura), alt text, restricciones de audiencia/región, brand safety |
| `reporting` | JSON propio (writer+parser estricto), CSV RFC 4180, export ICS con folding, digest semanal Markdown y de chat, export de métricas CSV/JSON |
| `packaging` | Paquete de publicación con checksum de contenido (aprobar = aprobar el checksum), manifest estable, naming determinista, spec de cover y scoring de candidatos |
| `adapters` | Puertos para librerías (ver abajo): transporte HTTP + publisher genérico sobre él, reloj civil, códec JSON; fakes testeados |

## Librerías primero (investigación declarada)

Regla de Jessica 2026-12-30: si existe librería Kotlin/KMP buena, adaptador
detrás de interfaz propia + fake testeado; no fingir integración no verificada
en esta VM. Verificado por búsqueda web el 2026-12-30:

| Necesidad | Librería elegida | Licencia | Mantenimiento/targets | Alternativa descartada |
|---|---|---|---|---|
| Fecha/hora civil y zonas IANA | `kotlinx-datetime` (JetBrains) | Apache-2.0 | Oficial, activo (0.9.x), KMP: JVM/Android/iOS/JS/Wasm/Native; API aún marcada experimental/alpha y acoplada a versión de Kotlin | `java.time` solo (no portable a KMP); ThreeTen directo (es la base interna, no la API a consumir) |
| HTTP a APIs de plataformas | Ktor Client (JetBrains) | Apache-2.0 | Oficial, activo (3.6.x), KMP con engines por target (CIO/OkHttp/Darwin/Js); requiere elegir engine por target y coroutines | OkHttp/Retrofit (solo JVM/Android); Fuel (menor mantenimiento) |
| JSON de payloads/imports | `kotlinx-serialization` (JetBrains) | Apache-2.0 | Oficial, activo (1.11+), KMP JVM/JS/Native, plugin de compilador | Gson/Jackson (reflexión, solo JVM); Moshi (solo JVM/Android) |

Tamaño: no medido en esta VM (sin red de dependencias verificada para estos
artefactos en el carril); se declara como pendiente de medición al integrar,
junto con el pin de versiones contra el catálogo del repo. La integración
real (binding de cada puerto a la librería) queda para la IA del repo con CI
real; acá los puertos, los fakes y la semántica de referencia están testeados.
El núcleo civil propio queda como fallback offline y referencia de semántica,
no como reemplazo de la base tz IANA.

Sin librería (a propósito): estadística, bandits, recurrencias y linters son
lógica de dominio propia, chica y determinista; una librería de estadística
KMP madura y liviana no apareció como buena opción frente a ~300 líneas
propias testeadas.

## Determinismo y reglas de la casa incorporadas

- Sin reloj de pared ni aleatoriedad sin semilla en la lógica: tiempo como
  parámetro, jitter/asignación/bandits desde RNG sembrado o hash estable.
- Aprobación por post por defecto; batch y auto-con-gates son modos
  explícitos y quedan registrados por post (quién, cuándo, con qué caption).
- Threads sin scheduling nativo en su perfil: la fábrica publica en el
  instante; los posts programados que llegan sin caption se detectan en la
  verificación post-publicación y el arreglo es edición con su aprobación.
- Cover fijo al programar: la verificación lo chequea y lo marca no-arreglable.
- Vigilancia silenciosa: umbrales configurables (default 20 views / 1
  interacción en 7 días), los ceros no se reportan.
- Gate de loudness −14 LUFS del proyecto aplicado en validación de media.
- rootLibs es de Jessica: no se marca como problema ni se vendoriza.

## Límites honestos

- Los límites por plataforma son valores públicos conocidos al escribir,
  conservadores donde hay rangos; **no** se hizo verificación en vivo contra
  cada plataforma en este carril. Re-verificar antes de que un adaptador
  real publique.
- No hay adaptadores reales contra APIs de plataformas (sin credenciales ni
  red en el alcance): hay puerto, mapeo de payloads, taxonomía de errores,
  publisher HTTP genérico sobre transporte fake y fake guionado.
- Benchmarks y prior de horarios son valores editoriales de referencia
  declarados como datos reemplazables, no estadísticas prometidas.
- La zona horaria por defecto del fallback solo trae UTC y
  America/Argentina/Buenos_Aires; el resto llega por el binding
  kotlinx-datetime o registro explícito.
- Número **no cerrado**: cierre solo tras merge, CI verde en SHA exacto y
  verificación, según el flujo de Jessica.

## Conteos y verificación

Verificado el 2026-12-30 en esta VM (el agente anterior murió OOM/restart
antes de compilar; el paquete nunca había compilado entero):

- Main: 29 archivos, 10.235 líneas. Tests: 12 archivos, 2.995 líneas,
  149 tests JUnit5. Total 13.230 líneas (objetivo del carril ~14k; no se
  rellenó para llegar).
- Compilación standalone solo de este paquete, por chunks de subpaquete en
  orden de dependencias (core → platforms → captions →
  compliance+packaging → calendar → metrics+reporting+decision →
  distribution → adapters → tests), con
  `JAVA_HOME=$HOME/workspace/tools/jre-21/current` y
  `~/workspace/tools/kotlin/kotlinc/bin/kotlinc -J-Xmx384m -J-Xms32m
  -J-XX:+UseSerialGC -J-XX:MaxMetaspaceSize=128m` (heap menor que el 1g del
  contrato por contención de memoria con los demás carriles: 111 MB libres
  al arrancar). JUnit: `tools/junit-platform-console-standalone-1.11.3.jar`.
- Resultado: **149/149 tests verdes**, 0 fallos, 0 skipped.
- Correcciones hechas en esta verificación (sin borrar ni renombrar tests):
  imports faltantes en `adapters/LibraryAdapters.kt` (no compilaba); 7
  regex del linter con doble escape en raw strings que nunca matcheaban
  (placeholder, TODO, teléfono, email, hashtag/mention rotos, puntuación
  repetida); stagger del fanout contando targets duplicados; escalación
  del inbox excluyendo el slot a exactamente 1 h; `normalCdf(0)` inexacto
  y p-value sin clamp; `parseNumber` sin miles con punto estilo es
  (`5.400` → 5400).
