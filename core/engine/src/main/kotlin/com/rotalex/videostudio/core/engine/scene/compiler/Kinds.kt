package com.rotalex.videostudio.core.engine.scene.compiler

import com.rotalex.videostudio.core.engine.scene.ir.*

/**
 * Catálogo de tipos de nodo/layer del motor.
 *
 * Cada kind declara puertos, parámetros y propiedades animables: es el
 * contrato completo que el compilador valida. Agregar un efecto nuevo =
 * registrar un kind + implementarlo en el render; el compilador, el hash,
 * la serialización y los diagnósticos funcionan sin cambios.
 */
object BuiltinKinds {
    private fun opacity() = PropertyDef("opacity", PortType.SCALAR, Value.Scalar(1.0))

    private fun position() = PropertyDef("position", PortType.VEC2, Value.Vec2.ZERO)

    private fun scale() = PropertyDef("scale", PortType.SCALAR, Value.Scalar(1.0))

    private fun rotation() = PropertyDef("rotation", PortType.SCALAR, Value.Scalar(0.0))

    private fun visualProps() = listOf(opacity(), position(), scale(), rotation())

    private fun imageIn(
        name: String = "in",
        required: Boolean = true,
    ) = PortDef(PortName(name), PortType.IMAGE, required)

    private fun imageOut() = PortDef(PortName.OUT, PortType.IMAGE)

    private fun audioOut() = PortDef(PortName.OUT, PortType.AUDIO)

    val CARD =
        NodeKind(
            name = "card",
            outputs = listOf(imageOut()),
            params =
                listOf(
                    ParamDef("preset", PortType.TEXT, required = true),
                    ParamDef("seed", PortType.SCALAR, default = Value.Scalar(0.0)),
                    ParamDef(
                        "variant",
                        PortType.TEXT,
                        default = Value.Text("default"),
                    ),
                ),
            properties = visualProps(),
            timeDependent = true,
            opaque = true, // caja negra: preset determinista, interior no compilado
        )

    val TEXT =
        NodeKind(
            name = "text",
            outputs = listOf(imageOut()),
            params =
                listOf(
                    ParamDef("text", PortType.TEXT, required = true),
                    ParamDef("fontSize", PortType.SCALAR, default = Value.Scalar(64.0), min = 1.0, max = 2000.0),
                    ParamDef("color", PortType.COLOR, default = Value.Color.WHITE),
                    ParamDef(
                        "align",
                        PortType.TEXT,
                        default = Value.Text("center"),
                        allowedValues = setOf("left", "center", "right"),
                    ),
                    ParamDef("weight", PortType.SCALAR, default = Value.Scalar(400.0), min = 100.0, max = 900.0),
                ),
            properties = visualProps() + PropertyDef("tracking", PortType.SCALAR, Value.Scalar(0.0)),
        )

    val IMAGE =
        NodeKind(
            name = "image",
            outputs = listOf(imageOut()),
            params =
                listOf(
                    ParamDef("asset", PortType.TEXT, required = true),
                    ParamDef(
                        "fit",
                        PortType.TEXT,
                        default = Value.Text("cover"),
                        allowedValues = setOf("cover", "contain", "fill", "none"),
                    ),
                ),
            properties = visualProps(),
        )

    val SOLID =
        NodeKind(
            name = "solid",
            outputs = listOf(imageOut()),
            params =
                listOf(
                    ParamDef("color", PortType.COLOR, default = Value.Color.BLACK),
                ),
            properties = listOf(opacity()),
        )

    val GRADIENT =
        NodeKind(
            name = "gradient",
            outputs = listOf(imageOut()),
            params =
                listOf(
                    ParamDef("from", PortType.COLOR, default = Value.Color.BLACK),
                    ParamDef("to", PortType.COLOR, default = Value.Color.WHITE),
                    ParamDef("angle", PortType.SCALAR, default = Value.Scalar(0.0)),
                ),
            properties =
                listOf(
                    opacity(),
                    PropertyDef("phase", PortType.SCALAR, Value.Scalar(0.0)),
                ),
        )

    val SHAPE =
        NodeKind(
            name = "shape",
            outputs = listOf(imageOut()),
            params =
                listOf(
                    ParamDef(
                        "shape",
                        PortType.TEXT,
                        default = Value.Text("rect"),
                        allowedValues = setOf("rect", "circle", "line", "polygon"),
                    ),
                    ParamDef("fill", PortType.COLOR, default = Value.Color.WHITE),
                    ParamDef("cornerRadius", PortType.SCALAR, default = Value.Scalar(0.0), min = 0.0),
                ),
            properties = visualProps() + PropertyDef("size", PortType.VEC2, Value.Vec2(100.0, 100.0)),
        )

    val CHARACTER =
        NodeKind(
            name = "character",
            outputs = listOf(imageOut(), PortDef(PortName("pose"), PortType.POSE)),
            params =
                listOf(
                    ParamDef("rig", PortType.TEXT, required = true),
                    ParamDef("expression", PortType.TEXT, default = Value.Text("neutral")),
                ),
            properties =
                visualProps() +
                    listOf(
                        PropertyDef("blink", PortType.SCALAR, Value.Scalar(0.0)),
                        PropertyDef("mouthOpen", PortType.SCALAR, Value.Scalar(0.0)),
                    ),
            timeDependent = true,
        )

    val BLUR =
        NodeKind(
            name = "blur",
            inputs = listOf(imageIn()),
            outputs = listOf(imageOut()),
            params =
                listOf(
                    ParamDef(
                        "mode",
                        PortType.TEXT,
                        default = Value.Text("gaussian"),
                        allowedValues = setOf("gaussian", "box", "motion"),
                    ),
                ),
            properties =
                listOf(
                    PropertyDef("radius", PortType.SCALAR, Value.Scalar(0.0)),
                    opacity(),
                ),
        )

    val COLOR_GRADE =
        NodeKind(
            name = "colorGrade",
            inputs = listOf(imageIn()),
            outputs = listOf(imageOut()),
            properties =
                listOf(
                    PropertyDef("exposure", PortType.SCALAR, Value.Scalar(0.0)),
                    PropertyDef("saturation", PortType.SCALAR, Value.Scalar(1.0)),
                    PropertyDef("contrast", PortType.SCALAR, Value.Scalar(1.0)),
                    PropertyDef("tint", PortType.COLOR, Value.Color.WHITE),
                ),
        )

    val TRANSFORM_NODE =
        NodeKind(
            name = "transform",
            inputs = listOf(imageIn()),
            outputs = listOf(imageOut()),
            properties =
                listOf(
                    PropertyDef("matrix", PortType.TRANSFORM, Value.Transform.IDENTITY),
                    opacity(),
                ),
        )

    val MASK_FROM_ALPHA =
        NodeKind(
            name = "maskFromAlpha",
            inputs = listOf(imageIn()),
            outputs = listOf(PortDef(PortName.OUT, PortType.MASK)),
            params =
                listOf(
                    ParamDef("invert", PortType.BOOL, default = Value.Bool(false)),
                ),
            properties =
                listOf(
                    PropertyDef("feather", PortType.SCALAR, Value.Scalar(0.0)),
                    PropertyDef("threshold", PortType.SCALAR, Value.Scalar(0.0)),
                ),
        )

    val MATTE =
        NodeKind(
            name = "matte",
            inputs =
                listOf(
                    imageIn(),
                    PortDef(PortName.MATTE, PortType.MASK),
                ),
            outputs = listOf(imageOut()),
            params =
                listOf(
                    ParamDef(
                        "mode",
                        PortType.TEXT,
                        default = Value.Text("alpha"),
                        allowedValues = setOf("alpha", "luma", "alphaInverted", "lumaInverted"),
                    ),
                ),
            properties = listOf(opacity()),
        )

    val COMPOSITE =
        NodeKind(
            name = "composite",
            inputs =
                listOf(
                    PortDef(PortName.BASE, PortType.IMAGE),
                    PortDef(PortName.OVER, PortType.IMAGE),
                    PortDef(PortName.MATTE, PortType.MASK, required = false),
                ),
            outputs = listOf(imageOut()),
            params =
                listOf(
                    ParamDef(
                        "blend",
                        PortType.TEXT,
                        default = Value.Text("normal"),
                        allowedValues =
                            setOf(
                                "normal",
                                "multiply",
                                "screen",
                                "overlay",
                                "darken",
                                "lighten",
                                "add",
                                "difference",
                            ),
                    ),
                ),
            properties = listOf(opacity()),
        )

    /** Compuerta temporal de imagen: fuera de [start,end) produce transparente. */
    val GATE =
        NodeKind(
            name = "gate",
            inputs = listOf(imageIn()),
            outputs = listOf(imageOut()),
            params =
                listOf(
                    ParamDef("start", PortType.SCALAR, required = true),
                    ParamDef("end", PortType.SCALAR, required = true),
                    ParamDef("fadeIn", PortType.SCALAR, default = Value.Scalar(0.0), min = 0.0),
                    ParamDef("fadeOut", PortType.SCALAR, default = Value.Scalar(0.0), min = 0.0),
                ),
            timeDependent = true,
        )

    val AUDIO =
        NodeKind(
            name = "audio",
            outputs = listOf(audioOut()),
            params =
                listOf(
                    ParamDef("asset", PortType.TEXT, required = true),
                    ParamDef("offset", PortType.SCALAR, default = Value.Scalar(0.0)),
                    ParamDef("loop", PortType.BOOL, default = Value.Bool(false)),
                ),
            properties =
                listOf(
                    PropertyDef("gain", PortType.SCALAR, Value.Scalar(1.0)),
                    PropertyDef("pan", PortType.SCALAR, Value.Scalar(0.0)),
                ),
            timeDependent = true,
        )

    val AUDIO_GATE =
        NodeKind(
            name = "audioGate",
            inputs = listOf(PortDef(PortName.IN, PortType.AUDIO)),
            outputs = listOf(audioOut()),
            params =
                listOf(
                    ParamDef("start", PortType.SCALAR, required = true),
                    ParamDef("end", PortType.SCALAR, required = true),
                ),
            timeDependent = true,
        )

    val AUDIO_MIX =
        NodeKind(
            name = "audioMix",
            inputs =
                listOf(
                    PortDef(PortName("a"), PortType.AUDIO),
                    PortDef(PortName("b"), PortType.AUDIO),
                ),
            outputs = listOf(audioOut()),
            properties =
                listOf(
                    PropertyDef("gainA", PortType.SCALAR, Value.Scalar(1.0)),
                    PropertyDef("gainB", PortType.SCALAR, Value.Scalar(1.0)),
                ),
        )

    val SCALAR_CONST =
        NodeKind(
            name = "scalarConst",
            outputs = listOf(PortDef(PortName.OUT, PortType.SCALAR)),
            params = listOf(ParamDef("value", PortType.SCALAR, default = Value.Scalar(0.0))),
            properties = listOf(PropertyDef("value", PortType.SCALAR, Value.Scalar(0.0))),
        )

    val EXPRESSION_NODE =
        NodeKind(
            name = "expression",
            outputs = listOf(PortDef(PortName.OUT, PortType.SCALAR)),
            params = listOf(ParamDef("source", PortType.TEXT, required = true)),
            timeDependent = true,
        )

    /** Precomp: instancia de otra composición como layer. */
    val PRECOMP =
        NodeKind(
            name = "precomp",
            outputs = listOf(imageOut()),
            params =
                listOf(
                    ParamDef("comp", PortType.TEXT, required = true),
                    ParamDef("timeOffset", PortType.SCALAR, default = Value.Scalar(0.0)),
                    ParamDef("timeScale", PortType.SCALAR, default = Value.Scalar(1.0), min = 0.0001),
                ),
            properties = visualProps(),
            timeDependent = true,
        )

    val ALL: List<NodeKind> =
        listOf(
            CARD,
            TEXT,
            IMAGE,
            SOLID,
            GRADIENT,
            SHAPE,
            CHARACTER,
            BLUR,
            COLOR_GRADE,
            TRANSFORM_NODE,
            MASK_FROM_ALPHA,
            MATTE,
            COMPOSITE,
            GATE,
            AUDIO,
            AUDIO_GATE,
            AUDIO_MIX,
            SCALAR_CONST,
            EXPRESSION_NODE,
            PRECOMP,
        )

    /** Registro nuevo con todos los kinds builtin (mutable por el caller). */
    fun registry(): NodeKindRegistry = NodeKindRegistry(ALL)

    /** ¿El kind produce imagen como salida principal? (entra en la cadena z) */
    fun isVisual(kind: NodeKind): Boolean = kind.primaryOutput.type == PortType.IMAGE

    fun isAudio(kind: NodeKind): Boolean = kind.primaryOutput.type == PortType.AUDIO
}
