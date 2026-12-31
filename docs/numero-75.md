# 75 — Render distribuido

## Idea
Los segmentos GOP son la unidad de distribución: independientes,
content-addressed e idempotentes. La coordinación usa leases con fencing
para que un worker lento/particionado nunca pise un resultado nuevo.

## Piezas
- `WorkQueue`: cola con leases, fencing token monótono por tarea,
  heartbeat, expiración/reclaim, intentos máximos → DEAD, prioridad.
  Completar con token stale se rechaza antes que cualquier otra cosa.
- `RemoteCas`: contrato put idempotente con verificación de digest,
  conflicto de clave como alarma de integridad, uploads por chunks
  reanudables (rangos faltantes), implementación in-memory de referencia.
- `SegmentPartition`: bloques contiguos / round-robin / longest-first
  balanceando costo estimado y velocidad del worker; makespan e imbalance.
- `IdempotentRetry`: backoff exponencial con jitter determinístico
  sembrado por clave (sin thundering herd, reproducible en tests),
  clases de error y ledger de deduplicación (primer resultado gana,
  conflicto se reporta).
- `LogicalClock`: Lamport, vector clock (causalidad) y HLC con rechazo
  por drift; el reloj de pared del worker nunca decide corrección.
- `Coordinator`: manifiesto + cola; un segmento pasa a READY solo con
  completion aceptada por fencing y objeto verificado en el CAS.
- `WorkerProtocol`: mensajes como datos con codec de línea canónico y
  parseo estricto (campos desconocidos = error).
- `FailureRecovery`: salud por heartbeat, drenaje de workers, plan de
  recuperación y factibilidad de deadline.

## Invariantes
- Cada segmento se asigna exactamente una vez por partición.
- Ninguna completion stale modifica manifiesto ni CAS.
- Reintentar encode/upload es seguro: misma clave, mismo resultado.

## Verificación
Tests de fencing con worker lento, expiración, reintentos hasta DEAD,
CAS idempotente/conflicto, particiones en las tres estrategias,
relojes lógicos y round-trip del protocolo.
