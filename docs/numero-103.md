# Número 103 — Motor de guion, storyboard y planificación de escenas

Paquete: `storyboard`
(`core/engine/src/{main,test}/kotlin/com/rotalex/videostudio/core/engine/storyboard/`)

Estado: código entregado en staging, **número no cerrado** (cierre solo tras
merge + CI verde en SHA exacto + verificación, según flujo de Jessica).

## Qué hace

Pipeline determinista y puro (Kotlin JVM, sin dependencias externas en el
código compilado, sin reloj de pared ni aleatoriedad) que convierte texto de
guion en todos los artefactos de planificación de video-studio:

1. **Parser de guion** (`ScriptParser`): formato tipo Fountain — portada
   `Key: Value`, encabezados `INT./EXT./EST.` (también español: `DÍA`,
   `NOCHE`, `ATARDECER`, `CONTINUO`…), número de escena explícito `#12A#`,
   cues de personaje con extensiones `(V.O.)`, parentéticos, transiciones,
   notas `[[...]]`, letras `~`, centrado `>...<`, secciones `#` y sinopsis
   `=`. Nunca lanza por entrada mala: diagnósticos con línea 1-based.
   Render de vuelta a Fountain con round-trip testeado.
2. **Breakdown de beats** (`BeatBreakdown`): segmentación por cambio de
   hablante y presupuesto de palabras, clasificación de función narrativa
   (hook, conflicto, revelación, giro, payoff, CTA…) con reglas de palabras
   clave es/en transparentes y anulables, curva de intensidad, estructura
   en 3 actos por tiempo acumulado, hallazgos de ritmo (apertura débil,
   zonas muertas, pico temprano, talking heads).
3. **Timing de narración** (`NarrationTiming`): sílabas es (diptongos,
   hiatos, u muda en que/gui) y en (e muda, -le), expansión de números a
   forma hablada es/en hasta 999.999 (decimales y %), siglas deletreadas,
   pausas por puntuación, perfiles de voz (WPM), solver de WPM para una
   duración objetivo, delta de palabras, chunks de caption y timings
   karaoke por palabra.
4. **Shot list** (`ShotListGenerator`): cobertura por reglas declaradas
   (establecimiento salvo CONTINUO, master + singles según hablantes,
   cierre en beats intensos, cutaway de reacción tras revelación/giro),
   duración desde timing con clamp, división de líneas largas, lente por
   tamaño de plano, ajuste a duración objetivo (water-filling), hallazgos
   de cobertura (jump-cut, sin plano abierto, diálogo no cubierto, ASL).
5. **Continuidad** (`ContinuityChecker`): hablante no presentado, nombres
   parecidos (distancia de edición, probable typo), props usados antes de
   su introducción / nunca reusados, cambios de vestuario sin justificación
   de lugar/tiempo, CONTINUO con cambio de locación, día-noche-día, regla
   de los 180°, eyelines, saltos extremos de lente, matriz de presencia.
6. **Paneles de storyboard** (`StoryboardPanels`): modelo de panel con
   dibujo placeholder vectorial determinista (primitivas rect/círculo/
   línea/flecha/etiqueta derivadas de tamaño/ángulo/movimiento/sujetos),
   layout en páginas con grilla fija (aspecto 9:16 por defecto, salto de
   página por escena opcional), validación de layout (solapes, fuera de
   página) y render SVG por panel.
7. **Grafo de escenas** (`SceneGraph`): aristas secuencia/elección/
   dependencia/salto temporal/loop, validación (extremos desconocidos,
   ciclos de dependencia = error, inalcanzables, callejones, elecciones de
   una opción), orden topológico, camino más corto, camino crítico por
   duración, enumeración de caminos acotada, prerrequisitos, salida DOT.
8. **Exportación** (`StoryboardExport`): JSON determinista (orden de claves
   fijo) con lector propio para round-trip e importación de shot lists,
   CSV RFC 4180 con lector, Markdown (storyboard completo, informes).
   Todo funciones puras.
9. **Análisis** (`ScriptAnalysisEngine`): estadísticas por personaje y
   locación, legibilidad Fernández-Huerta (es) / Flesch (en), concentración
   de diálogo (Gini), líneas más largas, frecuencia de palabras sin
   stopwords, chequeos de formato corto contra duración objetivo.
10. **Schedule de producción/render** (`ProductionScheduler`): orden por
    locación → día/noche → lente para minimizar movimientos, costo de
    setup declarado, empaquetado en días/batches con capacidad, ahorro
    vs orden de guion, call sheet CSV.
11. **Diff de revisiones** (`ScriptRevision`): matching de escenas por
    número explícito / encabezado / posición, diff de elementos por LCS,
    similitud entre escenas, reordenar y renumerar con mapa.
12. **Subtítulos** (`SubtitleEngine`): cues desde shot list o narración,
    SRT y WebVTT (con voice tags), parser SRT, karaoke por palabra,
    validación CPS/líneas/solapes, shift/scale.
13. **Geometría de cámara** (`CameraPlan`): FOV por lente/sensor, distancia
    por tamaño de plano y su inversa, profundidad de campo hiperfocal,
    cobertura de dos personajes sobre el eje de acción con verificación de
    lado, dirección de pantalla implícita.
14. **Plantillas de formato** (`FormatTemplates`): hook-problema-solución,
    mini-historia, tutorial, lista, mito-vs-evidencia; esqueleto de guion
    generado con palabras objetivo por bloque y chequeo de conformidad.
15. **Fachada** (`StoryboardEngine`): una llamada produce el paquete
    completo + informe agregado ordenado + mapa de 15 artefactos
    (JSON/CSV/MD/SRT/VTT/DOT/Fountain) sin hacer I/O.
16. **Hojas de breakdown de producción** (`AssetPlan`): tagging por escena
    de cast/props/vestuario/set/sonido/música/VFX/luz práctica/vehículos/
    animales/comida/equipo especial por cues es/en + declaraciones
    explícitas, matrices día-fuera-de-días, elementos de un solo uso,
    CSV de hojas y checklist de assets.

## Librerías primero (regla 2026-12-30)

Evaluadas; ninguna integrada en el código compilado porque el contrato de
este paquete exige compilación standalone sin dependencias externas. Quedan
costuras de adaptador (`ScriptSourceAdapter`, `StoryboardSinkAdapter`) con
fakes testeados (`TextScriptSource`, `CollectingSink`).

| Pieza | Librería evaluada | Licencia / targets | Decisión |
|---|---|---|---|
| JSON | kotlinx.serialization (JetBrains) | Apache 2.0, KMP (JVM/Android/iOS/JS/Wasm) | Buena opción futura detrás del adaptador de exportación; acá escritor/lector propios deterministas para no acoplar el modelo a anotaciones ni romper standalone. Round-trip testeado. |
| CSV | kotlin-csv (jsoizo) | MIT, solo JVM | Descartada: no es KMP y el CSV RFC 4180 necesario es chico; escritor/lector propios testeados. |
| Parser Fountain | sin librería Kotlin/KMP mantenida conocida (las referencias son Python/JS: screenplain, fountain-js) | — | Desde cero declarado: gramática acotada a lo que usa la fábrica, con diagnósticos propios. |
| Sílabas/timing es | sin librería KMP adecuada conocida | — | Desde cero declarado: reglas fonéticas es/en explícitas y testeadas. |
| Grafos | sin necesidad: algoritmos chicos (Kahn, BFS, DFS, LCS) | — | Desde cero; una librería de grafos sería dependencia desproporcionada. |

No se finge integración no verificada en esta VM: lo compilado y testeado es
solo código propio.

## Verificación

Verificado el 2026-12-30 compilando **solo este paquete** en dos chunks
(main y test), con memoria limitada, sin tocar otros paquetes y sin
correcciones de código necesarias (compiló y pasó a la primera):

- **Main**: 17 archivos `.kt`, **8.979 líneas** → 165 clases.
- **Test**: 8 archivos `.kt` (7 clases de test + `Fixtures.kt`),
  **2.221 líneas**.
- **Tests**: **138 encontrados, 138 exitosos, 0 fallidos, 0 salteados**
  (JUnit Platform Console 1.11.3, corrida de 12,2 s).

```bash
export JAVA_HOME=$HOME/workspace/tools/jre-21/current
export PATH=$JAVA_HOME/bin:$PATH
MAIN=staging/core/engine/src/main/kotlin/com/rotalex/videostudio/core/engine/storyboard
TEST=staging/core/engine/src/test/kotlin/com/rotalex/videostudio/core/engine/storyboard

# chunk 1: main
~/workspace/tools/kotlin/kotlinc/bin/kotlinc -J-Xmx384m -J-XX:+UseSerialGC \
  -d /tmp/sb103/main $MAIN/*.kt        # EXIT=0, sin warnings

# chunk 2: test (contra main + JUnit de tools/)
~/workspace/tools/kotlin/kotlinc/bin/kotlinc -J-Xmx384m -J-XX:+UseSerialGC \
  -cp /tmp/sb103/main:tools/junit-jupiter-api-5.11.3.jar:tools/opentest4j-1.3.0.jar:tools/apiguardian-api-1.1.2.jar \
  -Xfriend-paths=/tmp/sb103/main \
  -d /tmp/sb103/test $TEST/*.kt        # EXIT=0, sin warnings

# tests
$JAVA_HOME/bin/java -Xmx384m -XX:+UseSerialGC \
  -jar tools/junit-platform-console-standalone-1.11.3.jar execute \
  --class-path /tmp/sb103/main:/tmp/sb103/test:$HOME/workspace/tools/kotlin/kotlinc/lib/kotlin-stdlib.jar \
  --select-package com.rotalex.videostudio.core.engine.storyboard
# 138 tests found / 138 successful / 0 failed / 0 skipped
```

Nota de entorno: los tiempos de pared de compilación (8m19s main, 3m46s
test) fueron por contención de CPU/memoria con otros carriles compilando
en paralelo en la misma VM (load ~26, swap activo); el tiempo de CPU real
fue 1m22s y 0m39s respectivamente.

## Límites honestos

- La clasificación de beats es heurística por palabras clave es/en: ayuda de
  planificación, no verdad narrativa; cada beat conserva su rango de
  elementos y el tipo se puede anular (`overrideKinds`).
- El timing es estimación por sílabas + pausas; la voz real (Helio) puede
  desviarse; el solver de WPM y el delta de palabras dan el ajuste, no una
  garantía.
- El dibujo de panel es placeholder vectorial (figuras de palo), no arte
  final; sirve para layout, golden tests y previsualización estructural.
- El schedule es heurística greedy determinista, no optimizador exacto.
- Readability compara borradores del mismo guion; no es juicio absoluto.
- Sin integración con paquetes del zip de diseño (design, script, preview…):
  paquete propio standalone, como manda el contrato.
