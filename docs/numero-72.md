# 72 — Escalera de encode proxy/draft/final/master

## Idea
Cuatro rungs derivados de una misma fuente, con el mismo GOP y rango de
frames: cualquier rung sustituye a otro segmento a segmento y subir de
calidad nunca mueve bordes.

## Piezas
- `CodecProfiles`: presets x264 (factor de tiempo relativo) y SVT-AV1
  0-13 como datos, rate control (CRF/bitrate/lossless), fingerprint de
  perfil y argumentos ffmpeg con GOP fijo sin scene-cut keyframes.
- `EncodeLadder`: proxy ÷4 CRF32 ultrafast, draft ÷2 CRF26 veryfast,
  final CRF18 medium/SVT6, master CRF12 SVT4 10-bit (defaults de política).
- `Cicp`: code points H.273 (primaries/transfer/matrix) como datos,
  descripciones sRGB/BT.709/BT.2020 PQ/HLG, argumentos de color ffmpeg;
  unspecified se marca y se omite, nunca se adivina.
- `HardwareFingerprint`: identidad de clase de máquina (CPU normalizado,
  bucket de cores/memoria, SIMD, encoder HW) para calibrar velocidad;
  sin seriales ni hostnames.
- `LadderEstimation`/`LadderPlanner`: modelo bpp con halving por +6 CRF,
  eficiencia por códec, rango de tamaño honesto, recomendación explícita
  según presupuesto de tiempo.
- `PlatformPresets`: destinos de entrega y compliance en planificación.
- `QualityMetrics`: pisos PSNR/SSIM/VMAF por rung y veredicto de regresión.
- `TwoPassPlan`: límite duro de tamaño → two-pass bitrate; límite blando
  → CRF+VBV; sin límite → CRF.

## Verificación
Tests por preset x264/SVT, por plataforma, por dimensión de fuente,
monotonía de la escalera, CICP completo y estrategias de tamaño.
