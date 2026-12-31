# Número 106 — Motor de localización, subtítulos y voz (`i18n`)

Carril O. Paquete nuevo `com.rotalex.videostudio.core.engine.i18n`, Kotlin
puro JVM, determinista, sin dependencias externas en el código compilado,
sin tocar paquetes ajenos ni el staging de los 500 presets. Ningún número
se marca cerrado: cierre solo tras merge, CI verde en SHA exacto y
verificación, según el flujo de Jessica.

## Qué incluye

- **Modelo de locale** (`LocaleModel.kt`): `LanguageTag` BCP 47 canónico
  (lenguaje/script/región/variantes, alias legacy `iw→he`, `sh→sr-Latn`),
  cadena de fallback, dirección RTL por lenguaje y por script,
  filtrado básico RFC 4647, negociación con `Accept-Language` y valores
  q (incluidos rechazos `q=0`), nombres de idiomas/regiones/scripts.
- **Perfiles de locale** (`LocaleData.kt`): 56 perfiles con separadores
  numéricos, agrupación occidental e india, patrones de fecha/hora,
  primer día de semana, comillas, límites de subtítulo (CPS, caracteres
  por línea, líneas, duración mínima) y ritmo de narración (palabras o
  caracteres por minuto para CJK/tailandés).
- **Plurales y género** (`PluralRules.kt`): operandos CLDR desde la forma
  escrita (`1.0` ≠ `1`), reglas cardinales para ~110 idiomas (incluidos
  árabe de seis categorías, eslavo oriental, polaco, checo, rumano,
  lituano, letón, esloveno, irlandés, galés, hebreo, hindi, filipino,
  danés, islandés, maltés, bretón, gaélico), ordinales, categorías y
  ejemplos por idioma para UI de traducción, formas de género con
  fallback (artículos es/pt/fr/de/it).
- **Formato de mensajes** (`MessageFormat.kt`): subconjunto ICU —
  argumentos con nombre, `plural` con `offset:` y coincidencias exactas
  `=0`, `selectordinal`, `select` para género, subformatos `number`
  (entero/porcentaje/compacto/ordinal/moneda/fracción) y `date`,
  `#`, comillas de apóstrofo, anidamiento plural↔select, extracción de
  placeholders y ramas para validación.
- **Números, fechas, duración** (`NumberDateFormat.kt`): decimal con
  agrupación, parseo tolerante por locale, porcentaje, moneda ISO 4217
  (~50, dígitos menores por moneda), compacto de contadores
  (`1,2 M` / `1.2M`), ordinales, fecha civil propia (sin `java.time`
  locale: mismo input, mismos bytes en cualquier máquina), nombres de
  meses/días en 16 idiomas, tiempo relativo (`hace 3 días`), timecode
  por frames, números en palabras en/es para TTS.
- **Catálogo de strings** (`StringCatalog.kt`): claves punteadas,
  resolución con fallback al locale por defecto, cobertura por locale,
  validación completa (parseo, paridad de placeholders, ramas de plural
  que el idioma puede producir, claves de select, presupuesto de
  longitud, traducciones idénticas al origen), merge, subset,
  properties ida y vuelta, pseudo-localización con expansión.
- **Cues y tracks** (`SubtitleCue.kt`): cue con speaker/identificador/
  estilo/settings, CPS y WPM, split proporcional por palabras, track
  ordenado con estadísticas, corrección de deriva en dos puntos,
  conversión de fps (23.976↔25), merge de cues adyacentes, extensión
  en silencios, arreglo de solapes, slice/clip, re-timing como
  referencia, selección de track (un track forzado nunca le gana a uno
  completo como subtítulo principal).
- **Corte de líneas y QA** (`LineBreaking.kt`): wrapping balanceado por
  programación dinámica (penaliza artículos al final de línea y viudas,
  premia corte en puntuación, kinsoku para japonés/chino), reglas por
  perfil y variante infantil, QA completo (velocidad de lectura,
  duración, líneas, gaps, solapes, espacios dobles, puntuación) y
  auto-fix (re-corte + extensión + des-solape sin reescribir texto).
- **Formatos** (`SrtFormat.kt`, `WebVttFormat.kt`, `AssFormat.kt`):
  SRT con diagnósticos recuperables (índices fuera de secuencia,
  milisegundos con punto, coordenadas X1/Y2, cues invertidos, BOM,
  CRLF), WebVTT con bloques NOTE/STYLE/REGION, settings tipados,
  spans de voz `<v>`, karaoke con tags de tiempo; ASS con estilos
  V4+ y eventos Dialogue, export karaoke `\k`; conversiones entre
  formatos y detección por contenido/extensión (`Adapters.kt`:
  `SubtitleIo`, nombres de archivo `video.es-AR.forced.sdh.vtt`).
- **Estilo de captions** (`CaptionStyling.kt`): color sRGB con
  luminancia/contraste WCAG, `ensureContrast`, compositing alfa,
  estilo exportable a CSS `::cue` y a línea de estilo ASS, presets
  (Broadcast, Streaming, HighContrast, Karaoke, Forced), espejado RTL,
  áreas seguras vertical/horizontal con reserva de UI de plataforma,
  estimación de ancho, timings karaoke por palabra.
- **Guion de voz** (`VoiceScript.kt`): segmentación en oraciones que
  respeta abreviaturas de 8 idiomas, decimales, iniciales y elipsis;
  grupos de respiración, chunking para límites de TTS con empaquetado,
  parseo de guion de diálogo (`ANA:`, `[pause 500]`), expansión para
  habla (`50%`→«50 por ciento», `$5`→«5 dólares», `Dr.`→«Doctor»,
  URLs→«enlace»), deletreo de números, estimación de duración por
  ritmo del locale, SSML con prosodia/énfasis/breaks, léxico de
  pronunciación con export/import PLS, timeline de voz → track de
  subtítulos sincronizado por construcción.
- **Memoria de traducción y glosario** (`TranslationMemory.kt`):
  Levenshtein/Damerau/LCS, Dice/Jaccard de tokens, score fuzzy que
  penaliza cambios de números/placeholders/tags, bandas de leverage
  para costeo, TMX ida y vuelta, glosario con términos aprobados y
  prohibidos (check + enforce + TSV), QA de pares (placeholders,
  números con reformateo legítimo, tags, puntuación terminal,
  mayúsculas, ratio de longitud esperado por par de idiomas, palabra
  repetida).
- **Expansión y ajuste** (`ExpansionFit.kt`): factores de expansión por
  idioma relativos al inglés, estimación de longitud traducida con
  bonus de strings cortos, presupuesto recomendado, predicción de fit
  de cue (CPS/líneas/duración requeridos, veredicto FITS/TIGHT/
  OVERFLOW, cues sugeridos), fit de narración en slot y recorte por
  muletillas/cláusulas.
- **Métricas de texto** (`TextMetrics.kt`): grafemas (subconjunto
  práctico de UAX #29: combinantes, ZWJ, banderas, tonos de piel),
  ancho de display CJK/emoji, detección de script, dirección del
  primer carácter fuerte, aislamiento bidi, espejado de paréntesis,
  truncado sin partir grafemas.
- **Adaptadores** (`Adapters.kt`): interfaces propias con fakes
  deterministas testeados — `LocaleDataProvider`, `MessageEngine`,
  `TtsEngine` (+ `FakeTtsEngine` con timings por palabra y selección
  de voz), `MachineTranslationProvider` (+ fake de diccionario) y
  pipeline TM exacto → fuzzy → MT → QA que traduce tracks y catálogos
  sin pisar traducciones existentes.

## Librerías primero (investigación 2026-12-30)

- **ICU4J** (Unicode Consortium, licencia Unicode, mantenimiento activo
  — v77.x en 2025, datos CLDR completos, MessageFormat con
  plural/select/selectordinal): es la opción correcta si algún día se
  necesita CLDR completo en JVM. No entra como dependencia dura acá:
  es solo JVM (rompe el objetivo KMP del motor), pesa ~13 MB con datos,
  y el contrato pide código compilado sin dependencias externas en esta
  VM. Queda como adaptador detrás de `MessageEngine` /
  `LocaleDataProvider`, sin fingir integración no verificada.
- **moko-resources** (icerockdev, Apache-2.0, KMP Android/iOS/JVM/JS,
  plugin de Gradle, localización del sistema): sirve para recursos de
  las apps, no para el motor: no trae reglas de plural CLDR, ni
  subtítulos, ni QA de traducción, y acopla a su codegen. Descartada
  para este paquete; candidata en la capa de app si hace falta.
- **Lyricist** (adrielcafe, MIT, KMP Compose Android/Desktop/iOS/Web,
  KSP): strings tipados para Compose con plurales por `when`. Atado a
  Compose y a codegen; el motor necesita catálogos de datos (claves que
  vienen de proyectos/plantillas), no clases generadas. Descartada acá.
- **Subtítulos/voz/TM**: no se encontró una librería Kotlin/KMP buena y
  mantenida que cubra SRT/WebVTT/ASS + QA de lectura + segmentación
  TTS + memoria de traducción; se implementó desde cero, declarado.
  TTS y MT reales son servicios: quedan detrás de interfaces con fakes.

## Límites honestos

- Plural: subconjunto CLDR de los idiomas listados; el `many` de
  millones exactos en es/fr/it existe en la regla pero la validación de
  catálogo no lo exige (sería ruido para cada traductor). Idioma
  desconocido cae a `other`-only, seguro pero no completo.
- MessageFormat: subconjunto ICU, no MessageFormat 2.0; sin
  `choice`, sin formatos de fecha ICU completos (patrones propios).
- Fechas: calendario gregoriano proléptico, sin zonas horarias (el
  llamador es dueño de la zona); nombres de meses/días en 16 idiomas,
  resto cae a inglés.
- Grafemas/bidi: subconjunto práctico de UAX #29/#9, no el algoritmo
  completo; suficiente para medir y aislar captions, no para un
  renderizador de texto.
- Karaoke y fake TTS: timings proporcionales a la longitud de palabra,
  no alineación forzada real.
- Factores de expansión y límites CPS: heurísticas de práctica de
  localización/streaming, configurables por proyecto; no son norma.
- ASS: parsea el subconjunto que emite más archivos comunes; los
  override tags se pierden a texto plano (el timing queda).
- Sin integración verificada con ICU4J/moko/Lyricist ni con ningún
  servicio TTS/MT en esta VM: solo interfaces + fakes testeados.

## Verificación

Compilación y tests solo de este paquete con kotlinc de
`~/workspace/tools/kotlin/kotlinc/bin/kotlinc`,
`JAVA_HOME=$HOME/workspace/tools/jre-21/current` y jars JUnit 5.11.3 de
`~/workspace/video-studio-300k/tools/`. Comando y resultado exactos en
el reporte del carril.
