# 77 — Física / partículas

## Qué se implementó

Paquete `core/engine/.../physics/`, Kotlin puro (solo stdlib), todo
determinista con semilla: misma semilla + misma secuencia de pasos =
mismo estado bit a bit (verificable por `stateHash()`), que es lo que
habilita checkpoints GOP y scrubbing de simulaciones.

| Archivo | Contenido |
|---|---|
| `Vec.kt` | `Vec2`/`Vec3` inmutables double: álgebra completa, rotación, reflexión, proyección, clamp |
| `SeededRng.kt` | xoshiro256** sembrado con SplitMix64, estado snapshot/restaurable (4 longs), distribuciones (uniforme sin sesgo de módulo, gaussiana Box-Muller), muestreo espacial (disco/anillo/caja), shuffle, fork |
| `Fields.kt` | Ruido gradiente (Perlin) 2D/3D sin tabla de permutación, fbm, ridged; campos `Vec2Field`: uniforme, gravedad, vórtice, atractor/repulsor, radial, onda, **curl 2D** desde potencial fbm (divergencia cero) y `CurlField3` |
| `Sdf.kt` | SDF 2D (círculo, caja, rounded box, cápsula, anillo, semiplano, elipse, triángulo, polígono regular, estrella, cruz, luna) y 3D (esfera, caja, toro, cápsula, cilindro, plano, elipsoide); CSG (union/intersect/subtract/smooth), offset/shell/transform/repeat, normales por diferencias centrales, raymarching por sphere-tracing |
| `Xpbd.kt` | Solver XPBD con substeps: partículas con masa/radio, constraints de distancia con compliance, bending, colliders estáticos (plano, círculo, caja, SDF arbitrario), auto-colisión posicional con hash espacial + restitución, builders de cuerda y tela, energía cinética, snapshot |
| `Boids.kt` | `SpatialHash` determinista (buckets ordenados por índice), flock con separación/alineación/cohesión, seek a objetivo, evasión de obstáculos SDF, bounds suaves, campo externo, métricas (centroide, polarización) |
| `ParticleSim.kt` | Emisores (punto/disco/anillo/caja/línea, spread/jitter de velocidad y vida), integradores semi-implicit Euler y RK2, drag, campo externo, bounds bounce/wrap/kill, snapshot completo con estado RNG, **`CheckpointRing` GOP** (snapshot cada N frames, seek = restaurar el más cercano + re-simular, eviction acotada, invalidación al editar) |

## Decisiones

- **XPBD, no PBD clásico:** la compliance `alpha` se escala por
  `1/h²`, así la rigidez no depende del número de substeps ni del dt.
  El test de compliance verifica que un constraint compliant se estira
  mediblemente más que uno rígido bajo la misma carga.
- **Determinismo como contrato.** Orden de iteración fijo en todos los
  solvers; el hash espacial devuelve índices ordenados para que la
  acumulación de fuerzas no dependa del orden de iteración del HashMap.
  El estado completo (partículas + RNG + acumuladores de emisión) es
  snapshot-able: restaurar y seguir produce el mismo hash que simular
  de corrido.
- **Checkpoints GOP estilo video:** snapshot cada `gopSize` frames en un
  anillo acotado; seek hacia atrás restaura el checkpoint ≤ target y
  re-simula como máximo `gopSize - 1` pasos. Editar la timeline invalida
  checkpoints posteriores. Es el mismo patrón que el `GopLayout` de
  preview (73), aplicado a simulación.
- **Curl para humo/flujo:** el campo curl deriva de un potencial fbm, es
  libre de divergencia por construcción (test numérico de divergencia
  ≈ 0), así las partículas se arremolinan sin apelotonarse.
- **SDF como forma de colisión y de render:** el mismo SDF sirve de
  collider XPBD, de obstáculo para boids y de superficie raymarcheable
  para fondos; smooth-union da metaballs.

## Límites / no incluido

- 2D para solvers (XPBD/boids/partículas); 3D solo en vectores, ruido,
  curl y SDF. Sin cuerpos rígidos con rotación (inercia angular, torque):
  partículas y constraints, no rigid-body dynamics.
- Auto-colisión XPBD es posicional sin fricción; restitución opcional
  por impulso. Sin CCD: partículas muy rápidas pueden atravesar
  colliders finos entre substeps (mitigación: más substeps).
- Elipse/elipsoide SDF son la aproximación de iq (exacta en los ejes),
  no la distancia exacta.

## Verificación

Tests JUnit5 en `physics/PhysicsTest.kt`: álgebra de vectores, RNG
(misma semilla, rangos, distribución, snapshot), ruido (acotado,
continuo, determinista), divergencia del curl, SDF (distancias exactas
conocidas, CSG, normales, raymarch con hit conocido, signos
polígono/estrella/triángulo), XPBD (caída libre, péndulo con rest-length,
compliance vs rígido, cuerda/tela, colliders, auto-colisión,
determinismo + restore), boids (hash espacial, rango de velocidad,
polarización, seek, determinismo) y partículas (tasa de emisión, culling
por vida, hash determinista y sensibilidad a semilla, snapshot, bounds,
seek GOP contra simulación de corrido, eviction/invalidación del anillo).
