# Número 91 — Estado UI web: editor, timeline, paneles, atajos (modelo testeable)

Carril C, paquete `web`. Todo el estado del editor web como modelo puro
Kotlin: la shell del navegador (DOM/canvas) renderiza y despacha acciones;
ninguna regla de edición vive en la vista. Determinista: tiempo y azar como
parámetros. Código/KDoc en inglés.

## Qué quedó implementado

- **Timeline** (`Timeline.kt`): documento inmutable (pistas video/audio/
  texto/efecto/captions, clips con fuente/speed/opacity/blend/fades/grupos,
  marcadores, in/out), tiempos en frames enteros al fps del documento,
  timecode ida/vuelta, matemática de frames/ms/segundos, paso de regla según
  zoom, snap, keyframes con 11 easings, propiedades animadas interpoladas,
  consultas (clips en frame, audibles con mute/solo, gaps, overlaps,
  candidatos de snap), validación estructural y JSON ida/vuelta compatible
  con el documento que guarda la API (#90).
- **Operaciones de edición** (`TimelineOps.kt`): agregar (con overwrite),
  borrar y ripple-delete, mover con snap por borde y movimiento de grupo
  entre pistas del mismo tipo, trim normal/ripple/roll/slip/slide, split y
  split en playhead multi-pista, duplicar, cambio de velocidad con ripple,
  agrupar/desagrupar, pistas (agregar/quitar con destino/reordenar), cerrar
  gaps, insertar gap, lift de rango. Toda operación es pura: devuelve
  documento nuevo o rechazo con motivo anunciable; clips/pistas bloqueados
  nunca se mutan; nunca queda un solape silencioso.
- **Estado del editor** (`EditorState.kt`): reducer acción→estado+efectos
  (autosave, anunciar, seek de preview, persistir layout), selección
  simple/aditiva/rango, playhead con visibilidad, viewport con zoom anclado,
  zoom-to-fit y follow por páginas, layout de paneles acoplables
  (izquierda/derecha/abajo/flotante) con presets (edit/captions/audio/
  focus/render) y persistencia JSON, undo/redo con coalescing de arrastres
  y capacidad acotada, clipboard con paste en playhead, copiar/cortar/
  duplicar, in/out, marcadores, estado de guardado
  (saved/dirty/saving/error/conflict), navegación a marcador/corte
  siguiente-anterior.
- **Atajos** (`Shortcuts.kt`): catálogo de 102 atajos en 10 categorías con
  etiquetas es/en y scopes (global/timeline/preview/inspector/dialog),
  parseo/normalización de chords (alias, Cmd≡Ctrl, display macOS),
  resolución por scope, detección de conflictos (un global choca con todos
  los scopes; dos scoped distintos no), remapeo del usuario con
  export/import JSON, búsqueda, cheat-sheet por categoría, chords reservados
  del navegador, secuencias de dos teclas con timeout. El catálogo por
  defecto no tiene conflictos (test).
- **Inspector** (`Inspector.kt`): esquema tipado de 41 propiedades
  (número/%/grados/px/dB/segundos/color/bool/enum/fuente) con rango, paso,
  default, animable y grupo; controles por tipo de pista; parseo de texto
  con unidades y coma decimal, formato localizado, scrub con modificadores
  fino/grueso, step; valores mixtos en multiselección; aplicar a todos los
  seleccionados o escribir keyframe en el playhead; reset y detección de
  modificado. Color sRGB con HSL, contraste WCAG, mezcla y paleta de marca;
  editor de easing cubic-bezier estilo CSS con solver.
- **Preview y paneles** (`PreviewPanels.kt`): reproductor (play/pause/stop,
  shuttle J/L 1x-8x, loop in/out, buffering, step, volumen), calidad de
  preview automática según costo de frame, áreas seguras por plataforma
  (Reels/TikTok/Shorts/broadcast) con overlay inferior, navegador de assets
  (búsqueda/filtros/carpeta/favoritos/orden/grid-lista/selección), reglas de
  drag&drop por tipo de pista, presets de exportación por plataforma con
  validación y estimación de tamaño, panel de render con progreso agregado,
  ETA localizada, nombre de archivo seguro y formato de bytes es/en.
- **Captions y tema** (`CaptionsTheme.kt`): cues con validación de lectura
  (duración, caracteres/segundo, líneas, solapes), wrap, split de cues
  largos proporcional, shift, tiempos karaoke por palabra, SRT/VTT
  ida/vuelta; estilo de captions con contraste WCAG; tokens de tema
  claro/oscuro/sistema con chequeo de contraste AA y emisión de variables
  CSS; densidad; breakpoints responsive y layout por ancho (en teléfono el
  editor colapsa a preview+timeline); targets táctiles.
- **Cliente web y sincronización** (`WebClientSync.kt`): política de retry
  (solo idempotentes o con Idempotency-Key, backoff+jitter, Retry-After),
  cliente API con transporte inyectado, caché GET con ETag y
  stale-while-revalidate, autosave con debounce+max-wait, cola offline con
  coalescing de guardados y descarte de veneno, documento optimista con
  rollback y rebase ante conflicto, presencia (usuarios, color estable,
  quién edita qué clip, expiración), paleta de comandos con fuzzy scoring y
  recientes, formularios con touched/dirty/errores visibles, accesibilidad
  (orden de tabulación, roving tabindex, anuncios de clip para lector de
  pantalla).
- **Catálogos** (`EffectCatalog.kt`, `FontCatalog.kt`, `I18n.kt`):
  90 efectos/transiciones en 8 familias con parámetros, rangos y defaults
  (la UI arma controles y valida solo desde el catálogo); 30 fuentes y 16
  estilos de texto con contraste verificado; 188 mensajes es/en con
  paridad de claves y placeholders testeada, formato de números/fechas/
  tiempos relativos localizado (fecha civil determinista sin tz database);
  tour de onboarding.
- **Paneles extra y validación** (`PanelsExtra.kt`, `DocumentBundle.kt`):
  stack de efectos (agregar/mover/toggle/mix/duplicar), mixer de audio con
  solo/mute/pan constant-power y riesgo de clipping, panel de texto con
  estimación de líneas/altura, color grade con presets y aplicación por
  píxel de preview, render por lote con validación y agenda; validador
  profundo de documento (assets faltantes, propiedades fuera de rango,
  keyframes) y checklist pre-render; manifiesto de bundle de proyecto
  import/export con checksum y plan de importación; ranking de búsqueda con
  highlight; UI de planes/uso con recomendación de upgrade.
- **Matemática de medios** (`MediaMathUi.kt`): peaks de waveform por columna,
  dB/RMS/LUFS aproximado, medidor con decay y clipping, tira de miniaturas
  según zoom, listas/grillas virtualizadas, histograma luma/RGB con
  clipping, sparklines y saludo por hora.
- **Colaboración acotada** (`CollaborationOps.kt`): operaciones
  move/trim/propiedad/add/remove/rename con detección de conflictos por
  clip+aspecto, ganador determinista (timestamp+actor), merge local/remoto
  con descartes declarados, vectores de versión y op-log con dedup y
  capacidad. No es OT/CRDT completo: el servidor sigue serializando por
  versión + `If-Match`.
- **Audio, beats y portada** (`AudioBeatCover.kt`): grilla de beats por
  BPM con snap, estimación de BPM y detección de onsets sobre envolvente,
  automatización de ducking de música bajo voz (attack/release, merge de
  intervalos, keyframes), diseño de portada con validación de contraste y
  chequeo de crop 3:4 de grilla, detección de escenas y de silencios con
  plan de jump-cuts.
- **Calendario y analítica** (`PublishCalendarUi.kt`): posts programados
  por plataforma con límites de caption/hashtags, buckets por día con
  offset, conflictos por gap mínimo, próximo slot libre con horas de
  silencio, métricas por video (engagement/retención), curva de retención
  y veredicto accionable; búsqueda de stock con filtro de licencia
  comercial y atribución. Publicar en sí es del carril de publicación.
- **Navegación y ajustes** (`NavigationUi.kt`): rutas de la app con
  ida/vuelta path↔ruta y deep-links, historial atrás/adelante, breadcrumbs,
  estado de listas (selección/orden/vista/cursor), resumen de dashboard con
  alerta de storage, ajustes de usuario validados con JSON ida/vuelta y
  cliente de subida (plan de chunks, progreso/ETA, tipos aceptados).
- **Comandos y geometría** (`EditorCommands.kt`, `TimelineGeometry.kt`):
  cada atajo del catálogo resuelve a un comando con enablement y motivo de
  deshabilitado localizado, ejecutado sobre el reducer (transporte de
  preview queda para el reproductor de la shell); geometría píxel↔frame/
  pista, hit-testing con zonas de trim, regla con ticks según zoom,
  selección marquee, candidatos de snap y sesiones de arrastre con commit
  vía operaciones puras; columnas de waveform y miniaturas por ancho.
- **Cliente tipado y feedback** (`FactoryClient.kt`, `ToastsDialogs.kt`):
  builders de request para toda la API de fábrica con rutas account-scoped
  idénticas a las del servidor (un test cruza cada path contra el router
  real: cliente y servidor no pueden divergir), parseo de páginas y
  mensajes de error localizados por código; cola de toasts con dedup y
  expiración (errores no expiran), diálogos con confirmación tipeada para
  acciones destructivas, stack de diálogos, focus trap, banners por estado
  de cuenta y tiempos relativos/bytes localizados.

## Librerías primero

El modelo es Kotlin puro a propósito: es la parte que debe compartirse entre
web, Android (#92) y tests, y no necesita framework. Para la shell:

- **Kotlin/JS o Wasm + Compose Multiplatform** permitiría reusar este modelo
  tal cual en el navegador; **TypeScript + framework web** exigiría portar o
  generar tipos. La decisión de shell queda abierta y declarada: este número
  entrega el modelo y los contratos (acciones/efectos/JSON), no el DOM.
- Si la shell es Kotlin, Ktor Client (Apache-2.0) comparte modelo con el
  servidor (#90) y trae SSE de cliente; si es TS, el contrato es la API
  OpenAPI generada + SSE estándar (`EventSource`).
- Ninguna librería de timeline/editor existente en Kotlin/KMP cubre este
  modelo (edición determinista por frames, ripple/roll/slip, keyframes,
  captions karaoke) sin imponer su propio documento; por eso se escribe el
  modelo propio y se deja la vista a la shell. Editores JS (p. ej. basados
  en canvas) serían la vista, no el estado.

## Límites honestos

- No hay DOM/canvas ni CSS de la app: es el modelo testeable que la shell
  consume. La verificación visual queda para cuando exista la shell.
- Colaboración: presencia, rebase optimista y merge de operaciones con
  ganador determinista están modelados; no hay OT/CRDT completo (el
  servidor serializa por versión + `If-Match`, conflicto = rebase o
  recargar).
- LUFS es aproximación sin K-weighting, para medidor de preview; el gate de
  audio final sigue siendo el del motor.
- La estimación de líneas de texto usa ancho medio de carácter; el layout
  real lo hace el renderizador con la fuente cargada.

## Verificación

Paquete `web` completo (#90+#91): 40 archivos main, 10.501 líneas;
17 archivos de test, 3.862 líneas; total 14.363. Suite JUnit5
standalone por chunks: **286 tests, 286 verdes, 0 fallos** (2026-12-30,
ver detalle en numero-90.md). Número **no cerrado**: falta shell,
integración y CI en el repo.
