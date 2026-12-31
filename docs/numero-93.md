# Número 93 — CLI completa de fábrica + TUI (`cli2`)

Carril E. Paquete nuevo `cli2`, sin tocar paquetes del zip de diseño ni
otros carriles. Compilación standalone: Kotlin puro JVM, cero dependencias
externas en el código compilado acá.

## Qué incluye

### Parser y especificación
- `Spec.kt`: el árbol de comandos como datos (`CommandSpec`, `OptionSpec`,
  `ArgSpec`, tipos de valor con validación: duración, bytes, resolución,
  fecha, hora, color, slug, porcentaje, fps, cron, tag). Una sola fuente de
  verdad para parser, ayuda, completions, man/markdown, paleta TUI y MCP.
- `Parser.kt`: subcomandos y alias, opciones globales antes/después del
  subcomando, `--opt=valor`, `-ovalue`, flags cortos agrupados (`-yq`),
  negación `--no-<flag>`, terminador `--`, números negativos como valor,
  listas por coma, fallback env/config/default con procedencia, abreviaturas
  por prefijo único (opt-in), sugerencias por distancia de edición,
  conflictos/requeridas y diagnósticos con código estable.
- `Lexer.kt`: tokenización shell (comillas, escapes, `$VAR`, `${VAR:-def}`,
  `~/`, comentarios, operadores `| && || ; > >> <`, globs) para batch,
  línea de comandos TUI y alias.
- `Help.kt`: ayuda con wrap y columnas, página man (roff) y referencia
  markdown generadas desde la misma spec; no pueden desincronizarse.
- `Completion.kt`: scripts bash/zsh/fish/PowerShell generados + motor de
  completado dinámico (`vs completion complete`) con valores vivos
  (slugs de proyecto/video/preset/cuenta).

### Catálogo de comandos (`Commands.kt`, ~70 comandos hoja)
Grupos: `account` (+`member`), `project`, `video`, `preset`, `template`,
`asset`, `render`, `queue`, `schedule`, `publish`, `analytics`, `cache`,
`config`, `auth`, `doctor`, `completion`, `batch`, `mcp`, `plugin`,
`search`, `export`, `audit`, `recipe`, `import`, `history`, `alias`,
`tui`, `demo`, `version`. Opciones globales en todos: `--format`,
`--color`, `--config`, `--profile`, `--account`, `--yes`, `--dry-run`,
`--verbose`, `--quiet`, `--no-input`, `--help`.

### Salida humana/JSON (`Output.kt`, `Query.kt`, `Json.kt`)
- Envelope estable `{ok, command, data|error, warnings, meta}` y formatos
  human/json/ndjson/csv/tsv/yaml desde el mismo payload.
- Tablas unicode/ascii/plain/markdown con ancho por display width (CJK,
  ANSI), truncado y ajuste a ancho de terminal; árboles; clave-valor;
  barras de progreso con bloques octavos, spinner determinista, sparkline,
  bar chart, histograma, pager.
- JSON propio sin dependencias: parser con errores línea/columna, writer
  pretty/compacto, consulta por path (`items[*].id`), merge profundo, diff
  estructural, flatten, forma canónica + SHA-256.
- Query de listas para todo comando `list`: filtros
  (`status=ready and views>100`, `in (...)`, `exists`, regex, contains),
  orden multi-clave, proyección de campos, paginación offset y por cursor
  opaco ligado al orden, agregaciones group-by.

### Dominio y servicio (`Domain.kt`, `Service.kt`, `Dispatch.kt`)
- Modelo de fábrica propio del paquete (cuentas/planes/miembros, proyectos,
  videos/versiones, presets, templates, assets, renders, agenda,
  publicaciones, métricas, auditoría, cuotas) con máquinas de estado que
  rechazan transiciones ilegales con hint de estados legales.
- `FactoryService` es la frontera; `InMemoryFactory` es una implementación
  completa y determinista (cuotas por plan, permisos por rol, soft-archive,
  duplicar, cola por prioridad+FIFO, tick de renders, conflictos de agenda
  a 30 min, reglas de caption por plataforma, snapshot exportable, seed
  demo). Sirve para tests, `vs demo`, dry-run y TUI offline.
- `Dispatcher`: argv → envelope + exit code; ayuda/versión, plan de
  `--dry-run` sin mutar, confirmación de destructivos (`--yes`/`--no-input`),
  idempotency-key, alias de usuario, historial, telemetría local opt-in.
- Exit codes estables documentados (0 ok, 2 usage, 3 validación,
  4 not-found, 5 conflicto, 6 permiso, 7 cuota, 8 red, 9 render,
  10 interno, 130 interrumpido).

### Config, batch, recetas, import (`Config.kt`, `Batch.kt`, `Recipes.kt`, `ImportExport.kt`, `History.kt`)
- Config TOML-subset en capas: defaults < archivo < perfil < env < CLI,
  schema con tipos y defaults, redacción de secretos, rutas XDG/macOS/
  Windows calculadas sin tocar filesystem, migración de claves v1→v2.
- Batch `.vsbatch`: variables, `each x in 1..30`, `if/else`, `retry`,
  `echo`, checkpoint/resume por paso completado, plan sin ejecutar.
- Recetas: generador de planes (30 días × 3, rotación de presets/
  plataformas, skip de fines de semana, captions ajustadas por plataforma),
  script batch generado, optimizador de horarios y mejores horas históricas.
- Import CSV en dos fases (plan con errores por fila → apply), export con
  manifiesto y SHA-256 por sección, historial con frecencia y redacción,
  alias con detección de ciclos.

### TUI (`Prompt.kt`, `TuiModel.kt`, `TuiRender.kt`, `Events.kt`)
- Modelo puro y determinista: 9 pantallas (dashboard, projects, videos,
  renders, presets, schedule, analytics, settings, help), modos
  normal/search/command/form/dialog, paleta de comandos con fuzzy match,
  formularios con validación, diálogos, toasts con TTL por tick, layout
  responsive (sidebar/detalle colapsan), mouse, keybindings configurables,
  vim keys opcionales.
- Renderer a cell-buffer con temas dark/light/mono, diff de frames ANSI
  (solo corridas cambiadas), snapshot de texto para CI (`vs tui --snapshot`).
- Prompts como máquinas de estado testeables: confirm, text con
  validación/completado/password, select con filtro, multiselect, number;
  decodificación de teclas desde secuencias de terminal crudas.
- Eventos de progreso tipados + NDJSON, coalescing, tracker de renders,
  tail/follow de logs.

### Diagnóstico (`Diagnostics.kt`)
- `vs doctor`: 12 checks (config, cuenta, cuotas, cola, conflictos de
  agenda, captions, caché, terminal, presets, políticas de publicación/MCP)
  y bundle de soporte redactado. Catálogo de errores estable con
  remediación. Redactor de secretos/PII. Telemetría local opt-in con
  percentiles (nunca sale de la máquina).

## Librerías primero: investigación (2026-12-30)

Verificado por búsqueda web en esta sesión; **ninguna integración se finge**:
el código compilado acá no depende de ellas. Cada una queda detrás de una
interfaz propia con fake testeado y mapeo explícito (`Adapters.kt`).

| Librería | Coordenadas | Versión observada | Licencia | Targets | Rol propuesto | Veredicto |
|---|---|---|---|---|---|---|
| Clikt | `com.github.ajalt.clikt:clikt` | 5.0.3 (feb 2025); 5.2.1 listada nov 2026 | Apache-2.0 | JVM, Native, JS, Wasm | parsing argv, subcomandos, ayuda, completions | **Adoptar** detrás de `ArgParserAdapter` |
| Mordant | `com.github.ajalt.mordant:mordant` | 3.0.2 (feb 2025); 3.1.1 listada nov 2026 | Apache-2.0 | JVM, Native, JS, iOS, Wasm | salida estilizada: color, tablas, paneles, progreso, markdown | **Adoptar** detrás de `TerminalAdapter` |
| Kotter | `com.varabyte.kotter:kotter` | 1.3.0 (may 2026); 1.4.0 listada jul 2026 | Apache-2.0 | JVM, Native | sesiones dinámicas de consola (repaint, input) | **Adoptar** detrás de `TuiSessionAdapter` |
| kotlinx-cli | `org.jetbrains.kotlinx:kotlinx-cli` | 0.3.6 (2023) | Apache-2.0 | JVM, Native, JS | parsing | **Descartada**: su README la declara obsoleta y sin mantenimiento |
| picocli | `info.picocli:picocli` | 4.7.x | Apache-2.0 | solo JVM | parsing (Java) | **Descartada**: Java-first, bloquea binario nativo, anotaciones/reflexión contra spec como datos |

Notas de la investigación:
- Clikt y Mordant son del mismo autor (ajalt) y componen; Clikt es usado
  por Kotest, Amper y otros. Mordant detecta capacidades del terminal solo,
  pero es librería de render/layout, no un event loop TUI completo; en JVM
  se parte en artefactos de interop (JNA/FFM/Graal) — elegir el mínimo.
- Kotter es declarativa e idiomática Kotlin, con artefactos de test
  support; ecosistema más chico y sin JS/Wasm.
- Tamaños de artefacto no verificados en esta VM (no se bajaron los jars);
  medir antes de fijar versiones en el catálogo del repo. rootLibs es de
  Jessica: si las versiones viven ahí, se declaran ahí, no se vendoriza nada.
- Por qué no escribir el parser/TUI desde cero como producto final: el
  parser propio de este paquete existe para que el núcleo compile standalone
  y sea la referencia de comportamiento (tests); la spec como datos hace que
  el binding a Clikt sea mecánico (`CliktMapping` ya genera el árbol de
  nodos/opciones que el binding construiría). Si el binding no se hace, el
  parser propio ya cubre la superficie POSIX que necesitamos.

Ejemplo de binding futuro (ilustrativo, no compilado acá):

```kotlin
// En el módulo CLI del repo, con clikt+mordant en el catálogo:
class VsCommand(private val dispatcher: Dispatcher) : CliktCommand(name = "vs") {
    override fun run() = Unit // subcomandos generados desde FactoryCommands.root()
}
// Cada AdapterCommandNode -> CliktCommand; cada AdapterOption -> option()/flag()
// con el tipo de CliktMapping.cliktType; la ejecución delega en Dispatcher.
```

## Verificación

- Verificación 2026-12-30 (agente de verificación, tras OOM del agente
  anterior): compilación SOLO de `cli2` por grupos de dependencia con
  kotlinc / JRE 21 y heap acotado (`-J-Xmx256m -J-XX:+UseSerialGC`;
  la pasada única con `-J-Xmx1g` fue OOM-killed repetidas veces por la
  memoria compartida entre carriles, no por el código) + JUnit Platform
  Console Standalone 1.11.3 de `~/workspace/video-studio-300k/tools/`
  (`java -Xmx256m -jar ... execute --scan-class-path
  --include-package=com.rotalex.videostudio.core.engine.cli2`).
- Resultado real: **24 archivos main / 10.075 líneas, 7 archivos test /
  2.051 líneas (12.126 total), 134 tests, 134 verdes, 0 fallos**.
  Objetivo del carril ~16k: no se alcanzó sin relleno; se entrega menos
  y se declara, según contrato.
- Correcciones de la verificación (sin borrar/renombrar tests): smart-cast
  en `Parser`/`Diagnostics`, `return` en expression-body en `Events`,
  `Pair` vs infix `to` de `jsonObj` en `Dispatch`, tipo de retorno de
  `McpSurface.Tool.toJson`, escape `$ACCOUNT` y cast en tests; y 11 fallos
  de comportamiento: sugerencias `TextUtil.suggest`, fallback env/config
  de `--account`, default inválido de `video snapshot --note`, lexer de
  filtros (`^=`/`*=`), tabla markdown sin padding, columnas humanas que
  entran en el ancho, completions fish de subcomandos, redacción de
  `--token <valor>`, anchos de columna TUI, paleta que elige el candidato,
  conteo de runs en historial/frecencia. Dos aserciones de test estaban
  mal calculadas y se corrigieron (conteo de eventos de tecla con DEL=
  BACKSPACE; regex `dia-[3-9]` también matchea `dia-4`).

## Límites honestos

- `InMemoryFactory` no persiste: la persistencia real (archivos/DB/API)
  entra por `FactoryService` en la integración; `config set` devuelve el
  contenido nuevo del archivo en vez de escribirlo (el caller escribe).
- `auth login` guarda el token en el modelo de config; keyring del SO es
  trabajo de integración. `publish now` marca publicado en el modelo; la
  publicación real a plataformas es del carril publish (#95).
- La TUI interactiva necesita el adapter de terminal (Kotter o raw mode);
  acá están el modelo, el renderer y el snapshot, no el loop de lectura
  de stdin. `render watch` devuelve un frame; el follow continuo es del
  adapter con `Events.kt`.
- Schedule con `--cron` se valida y se reporta como recurrente; la
  expansión a entradas concretas es del scheduler de publicación.
- Líneas: objetivo ~16k; ver conteo real en el reporte. Sin padding:
  catálogo y tests son comportamiento, no relleno.

## Integración sugerida (para la IA del repo)

1. Copiar el paquete a `core/engine/.../cli2` tal cual; no depende de otros
   paquetes nuevos.
2. Crear el módulo/binario CLI que instancie `Dispatcher` con el
   `FactoryService` real (o el in-memory para demo), config desde disco,
   `CapabilityProbe` con el entorno real y confirmer de terminal.
3. Decidir binding Clikt/Mordant/Kotter con versiones en el catálogo
   (rootLibs) midiendo tamaño; los tests de este paquete fijan el
   comportamiento esperado del binding.
4. Cablear `vs` en CI: `doctor`, `completion generate`, `tui --snapshot`
   y un batch de ejemplo como smoke tests.
