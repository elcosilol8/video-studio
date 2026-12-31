# Número 89 — Catálogo de proyectos, videos, versiones y plantillas por cuenta (paquete `factory`)

Estado: código entregado en staging, **no cerrado** (cierre solo tras merge +
CI verde en SHA exacto + verificación).

## Qué resuelve

El catálogo por cuenta sobre el que trabajan webapp, Android, CLI/TUI y la
IA por MCP: proyectos, videos con versiones en grafo, plantillas con
parámetros tipados y versionado semver, carpetas, colecciones/series,
assets, renditions por plataforma, búsqueda con índice invertido, review,
compartidos, import/export con manifiesto y analítica del catálogo.
Determinista y sin dependencias, igual que el 88.

## Archivos (destino `core/engine/.../factory/`)

| Archivo | Contenido |
|---|---|
| `Projects.kt` | Proyecto (estados, tags, brand override), aspect ratios, reglas de tags (sugerencias, co-ocurrencia), árbol de carpetas con guard de ciclos/profundidad |
| `Videos.kt` | Video del catálogo (estados, scheduling, caption/hashtags con validación de plataforma), spec (frames, memoria), presets de rendition como datos |
| `Renditions.kt` | 30 presets de plataforma (Reel/Shorts/TikTok/YouTube/… con safe zones y bitrates), renditions con expiración, assets con dedup por checksum, licencias/atribución, MIME |
| `Versions.kt` | Versiones inmutables en DAG (ramas, tags, ancestro común), diff de metadatos, merge de tres vías con conflictos, retención de versiones |
| `TemplateParams.kt` | Parámetros tipados (13 tipos), validación/coerción, binding con defaults, migración entre schemas con renames, diff de schema (breaking o no), parámetros comunes |
| `Templates.kt` | Plantilla (visibilidad, estados, ratings, forks), versiones semver con bump según diff, instanciación a video, fork entre cuentas |
| `StarterTemplates.kt` | 48 plantillas iniciales en español (hook, PAS, datos, podcast, meme, anuncio…) materializables por cuenta |
| `Collections.kt` | Playlists/series/campañas ordenadas (mover, reordenar, shuffle con semilla, progreso), scheduler de episodios con cadencia y salto de fines de semana |
| `Sharing.kt` | Links compartidos (token, expiración, max usos, contraseña, descarga), grants por usuario/email, resolución de acceso miembro > grant > link |
| `CatalogSearch.kt` | Índice invertido con pesos por campo, prefijos y fuzzy, filtros, facetas, sugerencias, paginación por cursor opaco, boost recencia/popularidad |
| `SearchQueryParser.kt` | DSL de búsqueda (`tag:`, `status:`, `kind:`, `-excluir`, `"frase"`, `after:/before:`, `sort:`) + reportes CSV/Markdown |
| `ReviewWorkflow.kt` | Review con N aprobaciones, comentarios con hilos/menciones/timestamp, retención/papelera con legal hold, feed de actividad |
| `Dependencies.kt` | Grafo de dependencias del catálogo: impacto de borrado, orden topológico, detección de ciclos, huérfanos |
| `MiniJson.kt` | Modelo JSON + writer determinista (claves ordenadas) + parser recursivo con errores posicionales |
| `ImportExport.kt` | Manifiesto de proyecto versionado con checksum, plan de importación validado sin mutar, ejecución vía servicio, export de cuenta |
| `CatalogAnalytics.kt` | Storage por proyecto/tipo, producción por semana ISO, tags top, borradores stale, forecast de storage, uso de plantillas |
| `BulkAndSmart.kt` | Filtros inteligentes/vistas guardadas (+ vistas built-in), operaciones bulk con resultado por ítem, higiene de nombres y casi-duplicados |
| `TemplateMarketplace.kt` | Ranking público de plantillas (rating suavizado bayesiano, popularidad, frescura), featured con diversidad por categoría, trending, flags de moderación; score de salud de cuenta |
| `ContentCalendar.kt` | Calendario editorial: reglas de cadencia, slots y gaps, adherencia, sugerencias de relleno, días sobrecargados; transferencia de proyectos entre cuentas (agencia→cliente) con plan y bloqueantes |
| `AssetLibrary.kt` | Clasificación de licencias, reporte de compliance, archivo de créditos, parseo de fuentes (familia/peso/itálica), assets sin referencia |
| `CatalogRepository.kt` | Store en memoria: unicidad de slugs por cuenta, revisiones, índice de búsqueda sincronizado en cada escritura, aristas de dependencia, conteos/storage |
| `CatalogService.kt` | Fachada: crear proyecto/video (cuotas + permisos), video desde plantilla, versiones/rollback, transiciones con gate de review, duplicar proyecto, plantillas, instalar starters, búsqueda, overview |

## Decisiones

- **Versiones como DAG de metadatos**: cada versión es inmutable, apunta a
  su padre y hashea su contenido; rollback crea una versión nueva (nunca
  reescribe historia). Diff y merge de tres vías operan sobre el mapa de
  metadatos, sin depender del motor de render.
- **Plantillas con schema tipado**: instanciar valida y coerce; el bump
  semver se deriva del diff de schema (breaking = major). Las 48 starters
  se instalan respetando la cuota del plan (en Free entran las que caben).
- **Búsqueda propia determinista**: índice invertido en memoria con pesos
  título 5 / tags 3 / descripción 1; sin servicio externo. Para catálogos
  grandes el adaptador futuro puede ser FTS de SQLite detrás de la misma
  interfaz `SearchQuery/SearchPage`.
- **Manifiesto byte-determinista**: exportar dos veces lo mismo da los
  mismos bytes (claves ordenadas, checksum FNV); importar primero planifica
  y valida, después ejecuta.
- **Cuotas y permisos en la fachada**: crear proyecto/video/plantilla pasa
  por `Authorization` + `QuotaEngine` del 88; publicar respeta
  `requireReviewBeforePublish` de la cuenta.

## Librerías primero (investigación declarada)

Igual que el 88: propuestas detrás de interfaces propias, **no integradas
ni verificadas en esta VM**.

| Necesidad | Candidata | Licencia | Nota |
|---|---|---|---|
| JSON de manifiestos | kotlinx.serialization (JetBrains, Apache-2.0 verificado 2026-12-30) | Apache-2.0 | Reemplaza `MiniJson` en el adaptador; el formato ya es estable y versionado. |
| Búsqueda full-text persistente | SQLite FTS5 vía SQLDelight (Apache-2.0) | Apache-2.0 | Solo si el catálogo supera memoria; la interfaz de búsqueda no cambia. Alternativa descartada: Lucene/Elasticsearch (peso operativo desproporcionado para la fábrica local). |
| Persistencia del catálogo | SQLDelight | Apache-2.0 | Mismo criterio que el 88. |

## Límites honestos

- Sin almacenamiento de binarios: assets/renditions son metadatos +
  checksum; los bytes viven fuera (disco/objeto) y los sirve otra capa.
- La búsqueda es en memoria y por cuenta; fuzzy es similitud de edición,
  no embeddings.
- El grafo de versiones no fusiona escenas: mergea metadatos; conflictos
  de escena quedan para el editor.
- Presets de plataforma son valores razonables de 2026, no garantía de
  aceptación de cada plataforma; safe zones aproximadas.
- Las 48 starters comparten el set estándar de parámetros; su escena real
  (`sceneGraphRef`) la define el motor/presets, no este paquete.

## Tests

JUnit5: proyectos/carpetas/tags/videos/presets/assets, versiones/merge/
plantillas/starters, búsqueda/DSL/paginación, colecciones/compartidos/
review/dependencias, import/export JSON, analítica/bulk/vistas, y flujo
end-to-end de la fachada (bootstrap → invitar → video desde plantilla →
review → publicar → buscar). Comando y resultado en el reporte del carril.
