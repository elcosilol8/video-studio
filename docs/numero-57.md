# 57 — Pipe rawvideo a ffmpeg

## Idea
Los frames viajan del renderer a ffmpeg por stdin como rawvideo en vez de
una secuencia PNG en disco, cuando la medición dice que PNG cuesta una
fracción relevante del tiempo o no entra en disco.

## Piezas
- `PixelFormats`: catálogo ffmpeg con bpp exacto, planos, subsampling y
  alpha; tamaño de frame tight y requisito de dimensiones pares.
- `RawVideoPipe`: plan como datos (formato, fps racional, cola,
  backpressure); drop-frames solo preview, nunca export.
- `PipeBandwidth`: bytes/frame, throughput realtime, memoria de cola,
  tráfico de disco evitado, ajuste a presupuesto de memoria.
- `PipeDecision`: decisión PNG vs pipe por fracción medida de tiempo PNG
  (umbral 0.15), imposibilidad de disco, o forzado para debugging; la
  decisión guarda su justificación.
- `FfmpegCommands`: comandos como vectores de argumentos (pipe, PNG,
  segmento, probes), política GOP explícita y tags de color.
- `PipeWriterState`: máquina de estados del writer (EOF único, broken
  pipe distinguido, contabilidad de frames exacta).

## Números de referencia
1080x1920 yuv420p = 3.110.400 B/frame; a 30 fps ≈ 93,3 MB/s por el pipe.
RGBA serían 8.294.400 B/frame: elegir el formato del encoder, no el del
renderer, es la primera optimización.

## Verificación
Tests por formato del catálogo, tamaños de reel, decisión en los tres
regímenes, y máquina de estados del writer (happy path y fallos).
