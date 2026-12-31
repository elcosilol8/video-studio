# Número 96 — Adaptadores de librerías (carril H, paquete `libs`)

Regla aplicada (Jessica, 2026-12-30): **librerías primero**. Donde una
librería Kotlin/KMP existente es buena opción, se adopta detrás de una
interfaz propia con fake determinista testeado; escribir desde cero solo
cuando la librería no es buena opción, y eso queda declarado con motivo.

Investigación realizada el 2026-12-30 con búsqueda web (GitHub, Maven
Central, docs de cada proyecto). **Ninguna integración real fue verificada
en esta VM**: el código compilado acá es Kotlin puro sin dependencias, tal
como manda el contrato. Los adaptadores reales viven en el módulo
integrador (Android/JVM/CMP) donde se declara la dependencia; este paquete
es el contrato, la política, los parsers de validación previa y los fakes.

## Decisiones por rol

### Lottie → Compottie 2.4.0 (MIT)

- Coordenadas: `io.github.alexzhirkevich:compottie:2.4.0`
  (y `compottie-lite`, `compottie-dot`, `compottie-network`, `compottie-resources`).
- Renderer propio en Kotlin puro desde v2.0, sin delegados de plataforma;
  badge de conformidad Lottie 1.0. Targets: Android, iOS, JVM, macOS, JS,
  Wasm. Módulos: `compottie-lite` sin expresiones (~mitad de tamaño),
  `compottie-dot` para dotLottie/ZIP, `compottie-network` con Ktor+Okio.
- Mantenimiento: activo (412 commits, ~700 estrellas, releases recientes;
  2.4.0 en Maven Central a dic-2026). Riesgo: un solo mantenedor y
  lockstep de versiones con Compose Multiplatform (tabla de compatibilidad).
- Descartada: Airbnb `lottie-android` (Apache-2.0) — solo Android, sin
  camino JVM/desktop compartido; la fábrica de render no puede correr
  headless ni garantizar el mismo píxel entre plataformas.
- En el paquete: `LottieRenderer` (seek(t) puro), parser de composición,
  muestreo de keyframes con easing cubic-bezier y tangentes espaciales,
  auditoría de features (`LottieAuditor` decide compottie vs compottie-lite
  según haya expresiones), propiedades dinámicas, dotLottie
  (manifest + zip propio), fake que emite draw commands en orden de pintor.
- Fuentes: github.com/AlexZhirkevich/compottie,
  central.sonatype.com/artifact/io.github.alexzhirkevich/compottie-lite

### JavaScript → quickjs-kt 1.1.0 (Apache-2.0), Zipline como alternativa documentada

- Coordenadas: `io.github.dokar3:quickjs-kt:1.1.0` (1.1.4 visto en
  registros a dic-2026; se fija 1.1.0, la verificada en Maven Central).
- Binding QuickJS idiomático para KMP (Android/JVM/Native incl. Linux y
  Windows), coroutines/async, módulos ES con carga lazy y caché de
  bytecode, interrupción/timeout, QuickJS 2025-04-26, page size 64KB en
  Android. Mantenimiento activo (releases frecuentes en 2026).
- Riesgos: código nativo por ABI (JNI/cinterop), proyecto más chico que
  Zipline (~170 estrellas), API todavía moviéndose; en unit tests de
  escritorio hay que usar el artefacto `-jvm`, no el de Android.
- Alternativa: Zipline de Cash App (`app.cash.zipline:zipline:1.28.0`,
  Apache-2.0, sep-2026) — excelente para bundles Kotlin/JS descargables y
  firmados (Ed25519/ECDSA), pero su modelo es módulos guest compilados, no
  scripts de preset ad-hoc. Se revisita si aparecen packs descargables.
- En el paquete: `JsEngine`, marshalling de valores con semántica JS
  (truthiness, coerción, ==/===), política de sandbox (sin `Date.now` ni
  `Math.random`: tiempo y RNG inyectados con semilla), auditoría estática
  de fuente, grafo de módulos con detección de ciclos, presupuesto de
  fuel, y un intérprete fake real del subconjunto de presets (lexer,
  parser, closures, arrays/objetos, Math/JSON) que declara su alcance.
- Fuentes: github.com/dokar3/quickjs-kt,
  central.sonatype.com/artifact/io.github.dokar3/quickjs-kt/1.1.0,
  github.com/cashapp/zipline

### WebAssembly → Chicory 1.7.5 en JVM (Apache-2.0) + Chasm 2.5.0 en KMP (MIT OR Apache-2.0)

- Chicory: `com.dylibso.chicory:runtime:1.7.5`. Runtime Wasm nativo JVM,
  cero JNI, intérprete + compilador AOT a bytecode Java, módulo WASI
  preview1; lo usa Bazel 8 para bootstrap. Mantenimiento activo.
  Límite: solo JVM/Android.
- Chasm: `io.github.charlietap.chasm:chasm:2.5.0`. Runtime Wasm en KMP
  (JVM/Android/iOS/macOS/Linux/Windows/JS/Wasm), apunta a Wasm 3.0 menos
  Memory64 e instrucciones vectoriales; GC, tail calls, referencias
  tipadas, excepciones; plugin de Gradle que genera interfaces tipadas;
  en JS delega a la VM del host. 2.0 (sep-2026) fue breaking: fijar y
  re-auditar al actualizar.
- Descartadas: kwasm (experimental 0.1.0-SNAPSHOT, sin publicar, revisión
  de seguridad abierta — re-auditar en su primer release estable);
  wasmtime/wasmer vía JNI (artefactos nativos por ABI, el dolor que ya
  carga la ruta .so+JNI).
- En el paquete: `WasmRuntime`/`WasmInstance`, parser binario real
  (LEB128, secciones, tipos, imports/exports, código), validación por
  política (imports permitidos, WASI off por defecto, SIMD/memory64
  rechazados porque Chasm no los soporta, límites de memoria/funciones),
  registro de host imports con chequeo de firmas, ABI de plugin por
  memoria lineal (`WasmPluginAbi`), builder para fixtures, e intérprete
  fake del núcleo numérico (i32/i64/f32/f64, control estructurado,
  memoria, fuel) que trappea con opcode ante lo no soportado.
- Fuentes: github.com/dylibso/chicory,
  central.sonatype.com/artifact/com.dylibso.chicory/chicory,
  klibs.io/project/CharlieTap/chasm, github.com/Heapy/kwasm

### Imagen → Coil 3.7.0 para UI (Apache-2.0); decode de render detrás de interfaz propia

- Coordenadas: `io.coil-kt.coil3:coil-compose:3.7.0` (dic-2026).
- KMP (Android/JVM/iOS/macOS/JS/Wasm), red pluggable (OkHttp/Ktor), SVG
  multiplataforma; GIF/video solo Android. Mantenimiento muy activo.
- Matiz: Coil está orientado a ciclo de vida de UI, no a decode exacto
  por frame; por eso la fábrica usa `ImageDecoder` propio y Coil queda
  para superficies de UI. Glide/Picasso descartadas: solo Android.
- En el paquete: sniffing real de PNG/JPEG(+EXIF)/GIF/WebP/BMP/AVIF/HEIC/
  SVG con CRC de PNG verificado, planificación de resize con sampleSize,
  validación anti-bomba de descompresión, buffer de píxeles con resize
  bilineal/blur/composite/orientación, encoder PNG real (filtros
  Paeth/etc.), caché LRU por bytes y decoder fake de geometría real con
  píxeles sintéticos declarados.
- Fuentes: github.com/coil-kt/coil, coil-kt.github.io/coil/upgrading_to_coil3

### Fuentes → sin adopción todavía; HarfBuzz KMP como backend opcional a verificar

- `cn.enaium.harfbuzz:harfbuzz-kmp:1.0.0-fixed.15.2.0` envuelve HarfBuzz
  15.2.0 para JVM/Android/Native/JS/Wasm (JNI, nativo embebido, Emscripten
  en web). Pero el proyecto nació el 2026-12-13, es de un solo mantenedor,
  los klibs están atados a Kotlin 2.4.21 y **la licencia no quedó
  verificada** en los metadatos de Maven consultados. Veredicto: backend
  opcional detrás de `TextShaper` cuando verifique licencia y sobreviva
  releases; el shaper por defecto sigue siendo Skia/Skiko del stack Compose.
- En el paquete: parser sfnt real (head/hhea/maxp/name/OS-2/cmap
  formatos 4/6/12/hmtx/fvar, colecciones TTC, checksums), registro con
  matching CSS y cadena de fallback por cobertura, shaper fake
  determinista (advances de hmtx, sin ligaduras — declarado), layout
  (wrap/ellipsize/fit), ejes variables y plan de subset con unicode-range.
- Fuentes: github.com/Enaium/harfbuzz-kmp,
  central.sonatype.com/artifact/cn.enaium.harfbuzz/harfbuzz-kmp

### Audio → ninguna librería KMP adoptada (caso "existe pero no es buena opción")

- korau (KorGE, MIT) tiene su último release 4.0.10 en ago-2023:
  dormido. No hay códec KMP mantenido que cubra decode+encode para una
  fábrica de render. Se posee el modelo PCM, WAV y medición; el decode
  comprimido va por backend de plataforma/FFmpeg detrás de `AudioDecoder`.
- En el paquete: probing real de WAV/FLAC/MP3 (frames)/AAC-ADTS/Ogg
  Vorbis+Opus, códec WAV completo (8/16/24/32 bits), DSP (gain, mix con
  pan, resample windowed-sinc, fades, loudness LUFS estimado con gating,
  true peak, biquads RBJ, compresor/limitador), fake con WAV real y PCM
  sintético declarado para comprimidos.
- Fuentes: central.sonatype.com/artifact/com.soywiz.korlibs.korau/korau-android

## Maquinaria común

- `LibraryDescriptor` + `LibrarySelector`: scoring con bloqueos duros
  (licencia no distribuible en app cerrada, proyecto archivado/dormido,
  targets faltantes) y razones auditables por candidato.
- `LibraryCatalog`: los 11 candidatos investigados con hechos fechados;
  tamaños aproximados solo donde se midieron (en esta pasada: ninguno,
  quedan `null`, no inventados).
- `LibraryAudit`: re-auditoría por antigüedad de la investigación
  (fecha como parámetro, nunca reloj), licencias sin verificar,
  pre-releases.
- `VersionCatalog`: genera el fragmento TOML para `libs.versions.toml`
  y detecta drift. **rootLibs es de Jessica y no se toca.**
- `Sbom`: CycloneDX 1.5 + archivo de notices de terceros.
- `Lockfile`/`UpgradePolicy`: lockfile con diff clasificado
  (patch/minor/major/pre-release/downgrade) y política de aprobación;
  cambio de checksum sin cambio de versión = bloqueado.
- `CapabilityMatrix`: qué backend cubre qué capacidad en qué target, y
  los huecos que un release debe declarar (p. ej. Wasm SIMD/memory64).
- `AdapterResolver`: real si está registrado y sano, fake solo si la
  política lo permite y siempre reportado como degradado.

## Límites honestos

- Ningún adaptador real (Compottie/quickjs-kt/Chicory/Chasm/Coil) fue
  compilado ni ejecutado en esta VM; falta la prueba de integración en el
  repo con las dependencias declaradas, por target.
- Los fakes declaran su alcance en `health()`: el intérprete JS cubre el
  subconjunto de presets (sin clases/async/regex/prototipos), el de Wasm
  el núcleo numérico (sin SIMD/threads/GC/call_indirect), el shaper no
  hace ligaduras ni kerning, el decoder de imagen sintetiza píxeles y el
  de audio sintetiza PCM para formatos comprimidos.
- Versiones fijadas a lo verificado el 2026-12-30; re-auditar antes de
  cada release (`LibraryAudit` marca investigaciones viejas).
- El número 96 **no** queda cerrado por esta entrega: cierra tras merge,
  CI verde en el SHA exacto y verificación, según el flujo de Jessica.

## Verificación (2026-12-30, carril H)

- Compilación standalone del paquete `libs` (11 archivos main,
  10.928 líneas; 8 archivos de test, 2.454 líneas) con kotlinc y
  memoria limitada, en chunks por dependencia (la compilación
  monolítica murió OOM por carriles paralelos en la misma VM).
- Tests: **116/116 verdes** (JUnit Platform Console 1.11.3,
  11 clases). La primera corrida dio 105/116; se corrigió código,
  sin borrar ni renombrar tests:
  - `ByteWriter.u64be` faltante (lo usaba el fixture FLAC).
  - JS fake: mutación de contenedores `const`, closures devueltas
    que seguían invocables, valor de completitud de `if`/bloques,
    `parseInt` cortando en el primer dígito inválido del radix.
  - Wasm fake: `br`/`br_if` a un bloque saltean hasta su `end`
    (identidad de etiqueta, no solo profundidad) y los stores de
    memoria popean valor antes que dirección.
  - Imagen: la heurística de ratio de compresión solo flaggea a
    escala bomba (>25 Mpx), no imágenes chicas legítimas.
  - Compresor: lookahead offline real (detector sin delay, ganancia
    aplicada con delay) para que el attack atrape el primer pico.
  - Auditoría: `wasmJs` es target permitido faltante para el motor
    JS (el host browser ya trae motor); una aserción de fade
    equal-power estaba mal calculada (punto medio es progress 0.5).
