# Número 102 — Profundizar personaje / director / diseño (65-67 / 76 / 59)

Paquete: `core/engine/.../platform/` (archivos `CharacterRig.kt`,
`CharacterFace.kt`, `CharacterBehavior.kt`, `Director.kt`, `DesignSystem.kt`,
`Composition.kt`). No toca `character2`, `design` ni ningún paquete del zip
de diseño: es una capa nueva, pura y determinista (seek(t), semilla propia),
que el renderer puede muestrear frame a frame.

## Qué incluye

- **Rig/esqueleto (65)**: `Vec2`, huesos con límites articulares y rigidez,
  esqueleto humanoide por defecto (19 huesos, proporciones de presentador),
  FK con clamp de límites, IK analítico de dos huesos (ley de cosenos,
  dirección de codo, clamp de alcance), FABRIK para cadenas, blending de
  poses (arco más corto, ponderado), mirror izquierda/derecha, clips de
  animación con keyframes + easing (loop/ping-pong/once, retime, reverse,
  cross-fade), resortes para movimiento secundario.
- **Cara (65)**: visemas por fonema (16 formas, mapeo español primero),
  lip-sync con coarticulación (anticipación + release a reposo), fonemas
  aproximados desde texto+tiempos de palabra para previews, 20 expresiones
  en espacio valencia/arousal, composición de cara por capas (habla gana en
  boca, emoción en cejas/mejillas/párpados), parpadeo y mirada con semilla
  (sacadas ~60ms), respiración/idle sway.
- **Comportamiento (66-67)**: emoción PAD con decay exponencial y beats
  guionados, máquina de estados de comportamiento con dwell mínimo
  (idle/speaking/explaining/pointing/thinking/celebrating/...), biblioteca
  de 38 gestos por categoría (saludo/énfasis/deícticos/icónicos/beat/
  emocionales/idle/transición) con keyframes de pose, timeline de gestos
  sin solapes, selección por energía emocional, idle scheduler para huecos
  de habla, gestos beat alineados al golpe de la palabra acentuada.
- **Director (76)**: beats de guion (hook/problema/explicación/evidencia/
  twist/payoff/CTA...), planificación automática de shots (20 tipos de shot
  en catálogo, scoring por energía/beat/asset, nunca repite escala+move
  seguidos, parte beats largos), framing con safe zones de plataforma,
  movimientos de cámara como función pura de t (push-in, pan, orbit,
  handheld con semilla, whip, dolly zoom, crane), análisis de pacing con
  score y warnings (hook, cuts/min, velocidad de habla), chequeos de
  continuidad (eyeline/saltos, gaps, safe zones, headroom).
- **Diseño (59)**: ciencia de color (sRGB/HSL, luminancia y contraste WCAG,
  armonías, escala tonal, `ensureContrast`), tokens de diseño con alias y
  detección de ciclos, set por defecto + variante light por overrides,
  escala tipográfica modular, escala de spacing y snap a grilla, motor
  `design-check` con 15 reglas propias como datos (contraste AA, target
  táctil 48dp, safe zones, overlap de texto, grilla 4dp, disciplina de
  paleta/radios/tamaños, un primario por superficie, validez de tokens...)
  con findings, fix sugerido y score.
- **Composición**: rectángulos normalizados, 6 layouts de escena vertical
  (presenter-left/center, content-full, split-compare, list-stack,
  quote-focus) con regiones y z-order, chequeo de composición (escape de
  región, texto en safe zones, overlaps), score de jerarquía visual y de
  balance, fit/fill con aspect, stacks y columnas.

## Librerías primero (investigación declarada)

Verificado por búsqueda web el 2026-12-30; nada integrado en esta VM:

| Necesidad | Librería | Licencia / mantenimiento / targets | Decisión |
|---|---|---|---|
| Animación esquelética | Spine Runtimes (Esoteric) | Licencia propia: distribuir exige licencia del editor; runtimes para Android/iOS/web/engines | **Descartada como base**: la licencia condiciona la distribución de la fábrica; un importador Spine JSON puede apuntar a `Skeleton`/`AnimationClip` si Jessica compra licencia |
| Animación interactiva | Rive Runtimes | MIT, gratis; Android (Kotlin sobre core C++), web, iOS, Flutter; editor propietario, export .riv con cuenta | Candidata a adaptador de reproducción; no da seek(t) puro Kotlin ni lip-sync/behavior, que es lo que este número aporta |
| Color HCT / temas | Material Color Utilities (Google) | Apache-2.0; Java con ports Kotlin | Recomendada para generación de temas de producción detrás de APIs tipo `ColorScience`; acá WCAG/HSL estándar sin dependencias |
| Lottie | Compottie / lottie-android | (carril H `libs` lo investiga) | Fuera de este número; no duplicar |

Desde cero solo donde no hay buena opción KMP: rig seek(t) determinista,
lip-sync por fonemas, behavior/emoción, director por beats y design-check
propio (regla de Jessica: reglas propias en el binario, Impeccable como
guía, no dependencia).

## Límites honestos

- Rig 2D; sin mesh deformation ni skinning (eso sería Rive/Spine o trabajo
  futuro sobre estos tipos).
- Lip-sync aproximado desde texto es para preview; producción necesita
  alineación forzada real contra el audio.
- El director planifica con reglas y scoring, no con un modelo aprendido;
  sus warnings son heurísticas de short-form declaradas.
- `design-check` opera sobre elementos ya colocados (dp), no parsea
  Compose/HTML; el adaptador de extracción queda para el wiring.
- Número no cerrado: cierre solo tras merge + CI verde en SHA exacto.
