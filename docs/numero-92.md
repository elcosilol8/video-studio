# Número 92 — Núcleo de la app Android (`androidapp`)

Carril D de la continuación ~300k de video-studio (contrato 2026-12-30).
Modelo KMP testeable del núcleo de la app Android: navegación, estado,
offline/sync, cola de render, notificaciones y todo lo que las rodea,
sin SDK de Android y sin dependencias externas en el código compilado.
El shell Android real (Compose, WorkManager, Room, DataStore, Media3)
se conecta detrás de las interfaces de `LibraryAdapters.kt`.

Destino en el repo:
`core/engine/src/main/kotlin/com/rotalex/videostudio/core/engine/androidapp/`
y tests en el espejo `src/test/.../androidapp/`. Paquete:
`com.rotalex.videostudio.core.engine.androidapp`. Sin dependencias de
otros paquetes del zip de diseño ni de carriles vecinos: compila
standalone.

## Qué contiene

| Archivo | Contenido |
|---|---|
| `CoreTypes.kt` | IDs validados, `AppResult`/`AppError`, RNG con semilla (SplitMix64), backoff con jitter, `Progress` ponderado, SemVer, códecs URL/líneas, hash estable |
| `Navigation.kt` | Destinos tipados, un stack por tab, launch modes, redirect a sign-in con retorno, back predictivo, códec de rutas y de estado completo |
| `DeepLinks.kt` | App Links + scheme propio, invite/auth/reset como side-effects, config `assetlinks.json` como dato |
| `Session.kt` | Tokens (solo metadata), refresh proactivo, reducer de sesión con gracia offline, roster multi-cuenta, cuotas por plan, gate rol+plan+sesión |
| `StoreCore.kt` + `AppStore.kt` | Store MVI puro (reducers, efectos, middleware log/throttle), `AppState` raíz, reducer raíz con banner offline y badges derivados, `LoadState`, paginación |
| `Connectivity.kt` | Estado de red, política por tipo de trabajo (metered/roaming/data saver), debounce de flapping, historial, Retry-After |
| `SyncOutbox.kt` | Outbox offline: coalescing, dependencias, batches por bytes, backoff, cascade-fail, reducer push→pull, recuperación tras muerte del proceso |
| `ConflictResolution.kt` | Vector clocks, merge de tres vías por campo (tags como set), delete-vs-edit a elección humana, tombstones, Lamport |
| `RenderQueue.kt` | Jobs, fases con transiciones válidas, progreso monótono, ETA, pause/resume/cancel, retry desde checkpoint, chunks reanudables, resumen para notificación foreground |
| `RenderConstraints.kt` | Batería/carga/térmica/storage/power-save, `WorkRequestSpec` como dato, modo de ejecución (in-process/foreground/WorkManager), perfil de dispositivo y sugerencia local vs cloud |
| `Notifications.kt` | Canales, permiso, quiet hours con wrap, dedup, agrupación, inbox en la app, política de pedido de permiso contextual |
| `EditorSession.kt` | Selección, undo/redo, preview/playhead, autosave con debounce y dirty honesto, snap, timecode, atajos |
| `ProjectLibrary.kt` | Filtros/orden/búsqueda rankeada, grupos por fecha, bulk actions por rol, papelera 30 días, home feed |
| `MediaImport.kt` | Validación de picker, plan copy/remux/transcode/proxy, duplicados por hash, batch, chunks de subida reanudable |
| `CacheStorage.kt` | Índice LRU+TTL con pinning y caps por categoría, reporte de storage, preflight con sugerencia |
| `Settings.kt` | Schema tipado, códec explícito, migraciones v1→v4, filas de pantalla de ajustes como dato |
| `LifecycleRestore.kt` | Tiers de estado (memoria/saved/persistente), códec saved-state con límite de tamaño y trim, restore con antigüedad y seguridad de sesión, cold-start routing |
| `AdaptiveLayout.kt` | Window size classes, chrome (bottom bar/rail/drawer), panes (list-detail/supporting/tabletop), columnas de grilla, accesibilidad y contraste WCAG |
| `ErrorsTelemetry.kt` | Presentación de errores a copy/acciones, taxonomía cerrada de analytics sin texto libre, cola con opt-out, scrubber de logs |
| `FeatureFlagsUpdate.kt` | Remote config con caché offline y rollout determinista por cuenta, política de actualización, what's-new, shortcuts y widget |
| `AuthFlows.kt` | Formularios sign-in/up, validación de email, fuerza de contraseña (NIST), OTP con paste/cooldown, onboarding |
| `PublishShare.kt` | Límites por plataforma (caption/hashtags/duración/aspecto), validación de borrador y scheduling, share targets e intent como dato |
| `Permissions.kt` | Catálogo de permisos por API, estrategia de pedido, degradación elegante por feature, búsquedas recientes |
| `TeamCollaboration.kt` | Miembros/invites con seats por plan, protección del último owner, comentarios anclados, actividad, presencia |
| `AssetLibrary.kt` | Assets, colecciones, uso por proyecto, borrado seguro, política de descarga on-demand |
| `DataExportBackup.kt` | Manifest de archivo de proyecto con checksums y validación anti path-traversal, plan de export, borrado de cuenta con gracia de 30 días, plan de wipe |
| `PresetGallery.kt` | Catálogo de presets: familias, búsqueda, favoritos/recientes, gating por plan, plan de aplicación, templates |
| `LibraryAdapters.kt` | Seams de librerías + fakes testeados (WorkManager, Room, DataStore, token store, Ktor, Coil, Media3, notificaciones, reloj) y cliente API con refresh-once e idempotencia |

Determinismo: sin reloj de pared ni aleatoriedad sin semilla en la
lógica; el tiempo entra como parámetro (`EpochMs`) y el RNG es propio
con semilla. Todo reducer es puro: estado + intención → estado + efectos.

## Librerías primero — investigación declarada

Regla de Jessica (2026-12-30): si una librería Kotlin/KMP buena ya hace
esto, se usa detrás de interfaz propia + fake testeado, sin fingir
integración no verificada en esta VM. Verificación hecha el 2026-12-30
(búsqueda web; licencias y mantenimiento citados de las fuentes).

| Necesidad | Elegida (detrás del seam) | Licencia | Mantenimiento / targets | Alternativa descartada y por qué |
|---|---|---|---|---|
| Navegación | **AndroidX Navigation 3** — la app es dueña del back stack; nuestro `NavState` ES ese stack y el shell lo mapea a `NavKey`/`NavDisplay` | Apache-2.0 | Google/JetBrains; Nav3 estable 1.0 en nov-2025, multiplataforma (Android/iOS/desktop/web) | **Decompose** (Apache-2.0, activo, 3.7.0 dic-2026): excelente y queda como fallback documentado si se quiere lifecycle de componentes; más framework del que este núcleo necesita. **Voyager** (MIT): último release 1.1.0-beta03 en oct-2024, mantenimiento enlentecido — descartado para proyecto nuevo |
| Trabajo en background | **AndroidX WorkManager** (`WorkScheduler`/`WorkRequestSpec`) | Apache-2.0 | Google, Android; constraints (red/carga/batería/storage/idle), unique work KEEP/REPLACE/APPEND, expedited, sobrevive muerte del proceso y reboot | AlarmManager/servicio propio: reinventar garantías que WorkManager ya da. Nota: WorkManager no modela térmica — esa parte la impone el foreground service con `RenderConstraints` |
| Persistencia entidades/outbox | **Room** (KMP desde 2.7) detrás de `OutboxRepository` | Apache-2.0 | Google; SQL verificado en compilación, Flow, migraciones | **SQLDelight** (Apache-2.0, KMP Android/iOS/JVM/native, SQL-first con API tipada generada): alternativa válida y documentada si el equipo prefiere SQL explícito; no se adoptan las dos |
| Preferencias | **DataStore** (Preferences) detrás de `SettingsRepository` | Apache-2.0 | Google; lecturas Flow, escrituras transaccionales, reemplaza SharedPreferences | SharedPreferences: lecturas síncronas en main thread, sin transacciones — descartado |
| Red | **Ktor client** + **kotlinx.serialization** detrás de `HttpClient`/`ApiClient` | Apache-2.0 | JetBrains; KMP con engine por plataforma (OkHttp en Android) | Retrofit+OkHttp: muy bueno pero Android-only; el núcleo es KMP. OkHttp solo: sin capa de serialización tipada |
| Imágenes | **Coil 3** detrás de `ImageLoader` | Apache-2.0 | Activo (3.7.0), KMP completo, caché memoria/disco, integración Compose | Glide: maduro pero pensado para Views; Picasso: sin mantenimiento comparable |
| Playback/transcode | **AndroidX Media3** (ExoPlayer + Transformer) detrás de `PlayerController` | Apache-2.0 | Google, Android | ExoPlayer standalone viejo: reemplazado por Media3. Player propio: no |
| Async | **kotlinx.coroutines** (Flow/StateFlow) solo en el shell | Apache-2.0 | JetBrains, KMP | RxJava: peso y modelo ajeno a Kotlin |
| DI | **Koin** (KMP) en el shell; este paquete recibe parámetros por constructor | Apache-2.0 | Activo, KMP | Hilt/Dagger: compile-time pero Android-only y más ceremonia para un núcleo KMP |
| MVI | **Propio mínimo** (`Store`/`Reducer`/efectos) | — | El contrato necesario es chico y así los reducers corren igual en Android/desktop/tests sin dependencia | **Orbit MVI / MVIKotlin**: buenas opciones KMP; si el equipo los adopta, `Store` es el seam y reducers/efectos se portan sin cambios. No se adopta un framework para 3 tipos |
| Credenciales | **Credential Manager** (passkeys/Google) en el shell; tokens en Keystore/EncryptedSharedPreferences detrás de `TokenStore` | Apache-2.0 | Google, Android | Guardar tokens en preferencias planas: inaceptable |

Tamaño: no se midió el peso en APK de cada librería en esta VM (sin
SDK ni build Android acá); queda declarado como no verificado y a
medir en la integración real con R8. Ninguna integración de la tabla
está verificada en esta VM: lo verificado es el modelo puro y los
fakes contra las interfaces.

rootLibs es de Jessica y se usa en todos sus proyectos: no se marca
como problema ni se vendoriza; las versiones concretas saldrán de su
catálogo al integrar.

## Verificación

Verificado 2026-12-30 (carril D, verificación tras OOM/restart):
29 archivos main / 9.501 líneas, 12 archivos test / 4.142 líneas
(41 archivos, 13.643 líneas), 216 tests JUnit5, **216/216 verdes**.
Compilación standalone solo de este paquete, en chunks por memoria
(la VM compartida mató por OOM la compilación de una sola pasada con
`-J-Xmx1g` y con `-J-Xmx384m`): 12 chunks main + 6 chunks test con
`kotlinc -J-Xmx224m -J-XX:+UseSerialGC` (JAVA_HOME jre-21), cada chunk
contra los jars anteriores, y corrida con
`java -Xmx256m -jar junit-platform-console-standalone-1.11.3.jar execute
--class-path <jars main+test+kotlin-stdlib> --select-class <29 clases
*Test> --details=summary` → 216 tests successful, 0 failed.
Correcciones de la verificación (sin borrar ni renombrar tests):
`AppStore` (tipos anidados que sombreaban `SyncIntent`/`RenderIntent`/
`NotificationIntent`, `return` en cuerpo expresión), `AppResult.getOrElse`
como extensión (el miembro heredado por `Err : AppResult<Nothing>`
casteaba a Void), `UrlCodec` ASCII-only, `daysUntilPurge` con techo,
`sanitiseFileName` todo-símbolos → `media`, YouTube prefiere 16:9.
JUnit:
`junit-platform-console-standalone-1.11.3.jar` bajado de Maven Central
a `~/workspace/video-studio-300k/tools/` (origen declarado; checksum
sha256 `33440476714985bda2584ed6c70d0d877085012343be67e961dcf80dac596227`).

## Límites honestos

- Es el **modelo** de la app, no la app: no hay Compose, ni manifest,
  ni Gradle, ni SDK. La integración (shell Android, wiring DI, CI real)
  queda para la IA del repo, con los seams ya definidos.
- Los payloads de sync viajan como strings JSON producidos por el
  serializer del shell; el parseo de veredictos en `ApiClient` es
  mínimo a propósito (el shell usa DTOs de kotlinx.serialization).
- Estimaciones (batería, ETA, tamaño de salida, costo) son modelos
  monótonos y razonables, no mediciones de dispositivo.
- Los límites por plataforma de publicación y los planes/cuotas son
  valores de modelo a confirmar contra el backend real (carriles
  factory/publish definen la verdad del servidor).
- Número **no cerrado**: cierre solo tras merge, CI verde en SHA
  exacto y verificación, según el flujo de Jessica.
