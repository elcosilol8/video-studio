# Número 104 — Motor de gestión de assets multimedia (`assets2`)

Carril M de la continuación ~300k de video-studio. Código nuevo en paquete
propio `core/engine/.../assets2`, sin depender de paquetes del zip de diseño
ni de otros carriles; compilación standalone del paquete. **Número no
cerrado**: cierre solo tras merge, CI verde en SHA exacto y verificación,
según el flujo de Jessica.

## Alcance

Motor puro Kotlin/JVM, determinista (tiempo como parámetro epoch-ms, RNG con
semilla propia, sin reloj de pared) para la fábrica de video:

| Archivo | Contenido |
|---|---|
| `CoreTypes.kt` | IDs, hash de contenido, `MediaKind`, registro MIME (~90 extensiones), `AssetResult`, validación, `Dimensions`, `Rational` (fps NTSC), `ByteSize`, rangos de tiempo, slug/tags con plegado de acentos, RNG SplitMix64, EWMA/percentiles/entropía |
| `Catalog.kt` | Modelo de asset (estados con transiciones legales, roles, visibilidad), colecciones anidadas anti-ciclos, queries declarativas con orden/paginado, concurrencia optimista por versión, tags (conteo/renombre/bulk), nombre único, auditoría, stats, snapshot/restore |
| `ContentHash.kt` | SHA-256 (JDK), hashing por chunks con manifiesto Merkle + pruebas de inclusión, chunking content-defined (gear hash), índice de deduplicación con refcount, hashes perceptuales aHash/dHash/DCT-pHash, clustering de casi-duplicados (union-find) e índice BK-tree |
| `License.kt` | Modelo de licencia explícito, catálogo de 28 plantillas (CC0, MIT, Apache, GPL, CC-BY/NC/ND/SA, stock RF/RM, editorial…), detección de CC desde texto, compliance checker (comercial, derivados, territorio, medio, vencimiento, usos/audiencia/seats, standalone/resale, conflictos share-alike), atribución (línea, Markdown, HTML, TASL, bloque de créditos), store con conteo de usos y gasto |
| `Probe.kt` | Modelo de streams video/audio/subtítulos/imagen/fuente, validación (dimensiones impares, VFR, loudness/true-peak, overhead de contenedor), parser de salida JSON de ffprobe, diff de probes, matemática de audio (dB/RMS/crest) |
| `VariantPlan.kt` | Codecs y compatibilidad de contenedores, perfiles de dispositivo, modelo de bitrate por bits/píxel y eficiencia de codec, escalera adaptativa (landscape/vertical/cuadrado, sin upscale, fps cap), plan de transcode (rungs, proxy, poster, thumbnails, sprite, waveform, audio) con presupuesto de bytes y estimación de cómputo, planificación de segmentos/GOP |
| `StorageTier.kt` | Tiers hot/warm/cold/archive con costo, reglas de ciclo de vida, política de retención (legal hold, pin, gracia de papelera, mínimo de originales), cuotas, contabilidad de uso, forecast de crecimiento (regresión lineal), scoring de eviction, estimación de restore |
| `SearchIndex.kt` | Tokenizer con plegado de acentos y stopwords ES/EN, índice invertido con campos ponderados, ranking BM25, lenguaje de consulta (`tag:`, `kind:`, `name:`, `"frase"`, `-exclusión`, `size:>10mb`), facetas, autocompletado por prefijo, sugerencias por distancia de edición, relacionados |
| `ImportPipeline.kt` | Sniffing por magic bytes (30+ firmas, refinamiento de brand MP4, SVG/SRT/VTT/JSON por contenido), sanitización de nombres (Windows, reservados, traversal), límites por tipo, pipeline de validación por etapas accept/quarantine/reject, planificación batch (dedup intra-batch, colisiones de nombre, cuota), manifiesto CSV |
| `UsageGraph.kt` | Grafo de referencias proyecto/render/derivado, huérfanos, análisis de impacto de borrado, dependientes transitivos, ciclos de linaje, orden topológico, contabilidad por proyecto |
| `Subtitles.kt` | Parser SRT/WebVTT, validación (solapes, velocidad de lectura, largo de línea), shift, corrección de drift, conversión de fps, merge de cues, export SRT/VTT |
| `DeliveryManifest.kt` | Playlists HLS master/media y MPD DASH generados desde la escalera, codec strings RFC 6381, renditions de audio/subtítulos |
| `AssetReports.kt` | Reporte de salud del catálogo (score por dimensión), riesgo de licencias, reporte de storage/cuota/oportunidades de lifecycle, reporte de duplicados; salida Markdown y JSON |
| `JsonCodec.kt` | JSON mínimo determinista propio (parser+writer, claves ordenadas) y codec de snapshot del catálogo con versión de esquema y checksum SHA-256 |
| `Adapters.kt` | Interfaces `MediaProber`, `ObjectStorage`, `GrayscaleDecoder`, `MalwareScanner`, `TranscodeExecutor` + fakes deterministas testeados + `AssetImportService` (flujo completo importar→hash→sniff→probe→scan→validar→catalogar) |
| `TestSupport.kt` + 12 archivos `*Test.kt` | Tests JUnit5 de todo lo anterior |

## Librerías primero (regla Jessica 2026-12-30)

El paquete compilado acá **no lleva dependencias externas** (contrato del
staging). Donde una librería existente es buena opción, queda el adaptador
detrás de interfaz propia con fake testeado; la integración real **no** está
verificada en esta VM y no se finge. Investigación declarada (conocimiento
de las librerías, sin verificación de red en esta sesión):

| Pieza | Candidata | Licencia | Targets / mantenimiento | Decisión |
|---|---|---|---|---|
| Probe de media | ffprobe (binario externo) | LGPL/GPL según build | Nativo multiplataforma, mantenimiento activo (FFmpeg) | Adaptador `MediaProber`; el parser de su salida JSON sí está implementado y testeado acá. No hay librería Kotlin/KMP de probe comparable |
| Metadata EXIF/IPTC | metadata-extractor (Java) | Apache-2.0 | Solo JVM, mantenimiento moderado | Detrás de `MediaProber` si hace falta EXIF fino; no KMP, por eso no en el núcleo |
| Detección de tipo | Apache Tika | Apache-2.0 | Solo JVM, pesado (muchas dependencias) | Descartada para el núcleo: el sniffing por magic bytes propio cubre los formatos de la fábrica sin el peso de Tika |
| Serialización JSON | kotlinx-serialization | Apache-2.0 | KMP (JVM/Android/iOS/JS/Wasm), JetBrains, activo | Candidata para reemplazar `MiniJson` en el repo real; acá JSON propio determinista porque el staging compila sin dependencias y el snapshot necesita claves ordenadas + checksum |
| IO / storage | Okio | Apache-2.0 | KMP, Square, activo | Candidata detrás de `ObjectStorage` para filesystem; object storage remoto iría con el SDK del proveedor detrás de la misma interfaz |
| Búsqueda | Lucene (Java) / Meilisearch (servicio) | Apache-2.0 / MIT | Lucene solo JVM; Meilisearch servicio externo | Índice BM25 propio como referencia determinista y fallback offline; Lucene/Meilisearch detrás de la misma forma de consulta si el catálogo crece |
| Antivirus | ClamAV (daemon) | GPL-2.0 | Servicio externo | Adaptador `MalwareScanner` con fake (firma de test EICAR + extensiones); nunca embebido por licencia GPL |
| Hashing | `java.security.MessageDigest` (JDK) | — (stdlib) | JVM | SHA-256 de la stdlib; en KMP multiplataforma el equivalente sería una librería de hashing KMP detrás de `Hashing` |
| Decodificación de imagen para pHash | Skia/Skiko (ya en el stack) o ImageIO (JDK) | BSD / — | Skiko KMP | Adaptador `GrayscaleDecoder`; la matemática perceptual es propia y testeada con píxeles sintéticos |
| Transcode | FFmpeg (binario) / motor propio de video-studio | LGPL/GPL según build | Externo | Adaptador `TranscodeExecutor`; la planificación (qué renderizar) es propia, la ejecución no |

Desde cero declarado: catálogo, dedup/Merkle, licencias/compliance,
planificación de variantes, tiers/retención, índice BM25, validación de
importación, subtítulos, manifiestos HLS/DASH y reportes. No se encontró
librería Kotlin/KMP que cubra ese dominio de fábrica; son reglas propias del
producto (cuotas por cuenta, compliance para publicación, escalera por
dispositivo).

rootLibs es de Jessica: no se marca como problema ni se vendora; el paquete
no lo referencia porque compila standalone en staging.

## Verificación

Comando (solo este paquete, como manda el contrato):

```bash
export JAVA_HOME=$HOME/workspace/tools/jre-21/current
export PATH=$JAVA_HOME/bin:$PATH
~/workspace/tools/kotlin/kotlinc/bin/kotlinc \
  staging/core/engine/src/main/kotlin/com/rotalex/videostudio/core/engine/assets2/*.kt \
  staging/core/engine/src/test/kotlin/com/rotalex/videostudio/core/engine/assets2/*.kt \
  -cp tools/junit-jupiter-api-5.11.3.jar:tools/opentest4j-1.3.0.jar:tools/apiguardian-api-1.1.2.jar \
  -d /tmp/assets2-build/classes
java -jar tools/junit-platform-console-standalone-1.11.3.jar \
  --class-path /tmp/assets2-build/classes:<kotlin-stdlib> \
  --select-package com.rotalex.videostudio.core.engine.assets2
```

Resultado verificado en esta VM: compilación exit 0 y **139 tests
encontrados, 139 exitosos, 0 fallidos** (JUnit Platform Console 1.11.3,
clases en `/tmp/assets2-build/classes`). Líneas reales: **8.687 main**
(15 archivos) + **3.236 tests** (13 archivos, incluye `TestSupport.kt`) =
**11.923** main+tests, frente al objetivo ~12.000 del carril.

## Límites honestos

- Sin persistencia real: catálogo e índices en memoria; snapshot JSON con
  checksum es el hand-off a storage. No hay base de datos ni migraciones.
- Precios de tiers/retrieval y factores de cómputo son indicativos y
  configurables en código, no tarifas verificadas de un proveedor.
- El modelo de licencias resume términos públicos; no es asesoramiento
  legal y los grants reales (stock) deben cargarse con sus límites exactos.
- BM25 en memoria pensado para catálogos de fábrica (miles–decenas de
  miles de assets); no reemplaza un motor de búsqueda dedicado a gran escala.
- El fake de probe deriva metadata plausible del tipo detectado; no parsea
  contenedores reales (eso es el adaptador ffprobe en el repo).
- Escalera y bitrates son heurísticas declaradas (bits/píxel por codec),
  no mediciones de calidad perceptual (VMAF) sobre contenido real.
