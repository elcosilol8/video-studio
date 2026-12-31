# 74 — Plugins Wasm

## Qué se implementó

Paquete `core/engine/.../plugins/`, Kotlin puro (solo stdlib). Incluye un
intérprete propio de un subconjunto de WebAssembly: parser binario,
validador de tipos y ejecutor con límites. Nada de esto delega en una
librería Wasm externa.

| Archivo | Contenido |
|---|---|
| `PluginModel.kt` | Niveles L0 firmado / L1 función pura / L2 display-list, `Capability`, `PluginVersion`, `PluginLimits`, `PluginManifest` (serialización canónica firmable), `PluginBundle`, `PluginAdmission` |
| `Sha256Hmac.kt` | SHA-256 puro (FIPS 180-4, streaming) + HMAC-SHA256 (RFC 2104) + comparación en tiempo constante |
| `SignatureVerifier.kt` | `PublisherKeyring` (rotación + revocación), verificador de firmas, `CapabilitySandbox` (grants, fuel, presupuestos, auditoría) |
| `DisplayList.kt` | 24 comandos de display list con bounds/validación/serialización, `DisplayList.validate` (geometría finita, balance de stacks, presupuesto), builder gateado por sandbox |
| `WasmParser.kt` | Parser binario: LEB128 u/s, secciones en orden, tipos/imports/funciones/memoria/globales/exports/start/code/data, decodificación de 178 opcodes, límites anti-abuso al parsear |
| `WasmValidator.kt` | Algoritmo estándar de pila de operandos con control frames y polimorfismo en código inalcanzable; checks de módulo (exports únicos, índices, memoria, start, const-exprs) |
| `WasmInterpreter.kt` | Ejecutor: control estructurado (block/loop/if/else/br/br_if/br_table/return), call + imports host, memoria lineal con grow acotado, globales, traps tipados, fuel por instrucción, profundidad de llamada acotada |

## Modelo de confianza

- **L0 firmado:** primera parte / tienda. Firma HMAC-SHA256 obligatoria
  sobre el manifiesto canónico (que incluye el SHA-256 del módulo: cambiar
  un byte del módulo o un campo del manifiesto invalida la firma).
  Revocar una clave invalida todos sus bundles al instante.
- **L1 función pura:** no confiable. Solo `DETERMINISTIC_MATH` + `LOG`
  pueden otorgarse; corre en el intérprete con fuel, memoria y deadline
  acotados. Sin imports host salvo los que el host bindee explícitamente,
  cada uno gateado por capability en el sandbox.
- **L2 display-list:** no confiable. Solo puede emitir una display list
  validada (geometría finita, stacks balanceados, presupuesto de
  comandos); nunca toca píxeles, archivos ni red.

`PluginAdmission.admit` chequea digest, consistencia nivel/capabilities,
grants del usuario y firma, y reporta **todas** las razones de rechazo de
una vez. Los límites efectivos son la intersección manifiesto ∩ nivel ∩
techo del host.

## Subconjunto Wasm soportado

Tipos numéricos i32/i64/f32/f64 completos: aritmética, comparaciones,
conversiones (con traps de truncamiento), reinterpret, sign-extend,
loads/stores con todos los anchos y signos, `memory.size/grow`, locales,
globales, select (ambas formas), control estructurado completo,
`call` e imports host. Fuera del subconjunto, rechazado en parseo con
error explícito (nunca adivinado): tablas y segmentos de elementos
(`call_indirect` valida pero trapea `UNDEFINED_ELEMENT`), tipos de
referencia, SIMD, threads, memoria compartida/64-bit, multi-memoria,
data pasiva. Secciones custom se registran y se saltan.

Semántica de traps fiel a la spec en lo cubierto: división por cero,
overflow `INT_MIN / -1`, conversión NaN/fuera de rango, acceso fuera de
memoria, `unreachable`. `f32/f64.min/max` propagan NaN y distinguen
`-0/+0`; `copysign` por bits. Fuel: una unidad por instrucción desde el
sandbox (o límite propio), así un loop infinito trapea `FUEL_EXHAUSTED`.

## Límites / no incluido

- HMAC es firma simétrica: el verificador necesita la clave del
  publicador. Sirve para bundles de tienda/primera parte donde el host
  custodia claves; no es PKI pública (eso sería Ed25519, fuera de alcance
  y no implementable razonablemente sin dependencias).
- Sin JIT: intérprete tree-walking sobre instrucciones decodificadas.
  Suficiente para efectos L1/L2 con fuel acotado; no para DSP pesado.
- `call_indirect` sin tablas: si un plugin necesita function pointers hay
  que agregar tabla+elementos (el parser hoy los rechaza a propósito).

## Verificación

Tests JUnit5: vectores SHA-256/HMAC conocidos (FIPS/RFC 4231), streaming
en bordes de bloque, admisión (happy path, rechazo múltiple, L0 sin
firma), keyring (revocación/rotación), sandbox (denegación auditada,
fuel, presupuestos), display list (bounds, validación, builder), y Wasm
con un builder binario en el test: parseo y rechazos (magic, orden de
secciones, tablas, truncado, opcode desconocido), ejecución (add, fib
recursivo con if/else, loop con br_if, memoria+data segment, grow,
globales, import host, br_table, i64, floats/conversiones), traps
(div0, unreachable, OOB, fuel) y validación (type mismatch, underflow,
local/branch inválidos, exports duplicados, polimorfismo unreachable).
