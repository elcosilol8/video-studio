package com.rotalex.videostudio.core.engine.mcp

import com.rotalex.videostudio.core.engine.htmlbackend.BloodmotionPin
import com.rotalex.videostudio.core.engine.htmlbackend.BloodmotionPlanner
import com.rotalex.videostudio.core.engine.htmlbackend.HtmlElement
import com.rotalex.videostudio.core.engine.htmlbackend.HtmlGenerator
import com.rotalex.videostudio.core.engine.htmlbackend.HtmlRenderRequest
import com.rotalex.videostudio.core.engine.htmlbackend.HtmlScene
import com.rotalex.videostudio.core.engine.script.DrawCommandAnalysis
import com.rotalex.videostudio.core.engine.script.ScriptColor
import com.rotalex.videostudio.core.engine.script.ScriptException
import com.rotalex.videostudio.core.engine.script.ScriptFrameContext
import com.rotalex.videostudio.core.engine.script.ScriptInterpreter
import com.rotalex.videostudio.core.engine.script.ScriptLimits
import com.rotalex.videostudio.core.engine.script.ScriptParser
import com.rotalex.videostudio.core.engine.script.ScriptStaticCheck
import com.rotalex.videostudio.core.engine.script.ScriptValue

/**
 * The thin MCP tool set (idea 53): ~10 safe operations over the engine.
 *
 * Design rules: every tool is pure or workspace-bound, declares a
 * [ToolRisk], validates arguments against a closed schema, and returns
 * structured JSON (never prose-only). No tool reads arbitrary files, spawns
 * processes, or reaches the network; `render_plan` returns a plan the host
 * may execute after its own approval, it does not execute anything.
 */

/** Execution context handed to tools: policy, audit, and engine identity. */
public class McpToolContext(
    public val policy: McpPermissionPolicy,
    public val audit: AuditLog,
    public val serverName: String = "video-studio",
    public val serverVersion: String = "0.1.0",
)

/** One registered tool: declaration plus handler. */
public class McpTool(
    public val name: String,
    public val title: String,
    public val description: String,
    public val risk: ToolRisk,
    public val inputSchema: McpSchema.Obj,
    public val handler: (ToolArguments, McpToolContext) -> JsonValue,
) {
    init {
        require(NAME_PATTERN.matches(name)) { "tool name must match ${NAME_PATTERN.pattern}: '$name'" }
        require(title.isNotBlank() && description.isNotBlank()) {
            "tool '$name' needs a title and description"
        }
    }

    /** `tools/list` entry for this tool. */
    public fun toJson(): JsonValue.Obj =
        jsonObjOf(
            "name" to JsonValue.Str(name),
            "title" to JsonValue.Str(title),
            "description" to JsonValue.Str(description),
            "inputSchema" to inputSchema.toJsonSchema(),
            "annotations" to
                jsonObjOf(
                    "readOnlyHint" to JsonValue.Bool(risk == ToolRisk.READ_ONLY || risk == ToolRisk.STATE_READ),
                    "destructiveHint" to JsonValue.Bool(false),
                    "idempotentHint" to JsonValue.Bool(risk != ToolRisk.JOB_START),
                    "openWorldHint" to JsonValue.Bool(false),
                    "risk" to JsonValue.Str(risk.name),
                ),
        )

    public companion object {
        /** Tool names: snake_case identifiers. */
        public val NAME_PATTERN: Regex = Regex("[a-z][a-z0-9_]{1,63}")
    }
}

/** Ordered registry of tools; duplicate registration fails fast. */
public class McpToolRegistry(
    tools: List<McpTool>,
) {
    private val byName: Map<String, McpTool>

    init {
        val map = LinkedHashMap<String, McpTool>()
        for (tool in tools) {
            require(tool.name !in map) { "duplicate tool registration: '${tool.name}'" }
            map[tool.name] = tool
        }
        byName = map
    }

    /** All tools in registration order. */
    public fun all(): List<McpTool> = byName.values.toList()

    /** Tool names in registration order. */
    public fun names(): List<String> = byName.keys.toList()

    /** Lookup by name; null when unknown. */
    public fun find(name: String): McpTool? = byName[name]

    /** Number of registered tools. */
    public val size: Int get() = byName.size
}

/** Built-in composition presets exposed through MCP. */
public data class EnginePreset(
    public val name: String,
    public val description: String,
    public val width: Int,
    public val height: Int,
    public val fps: Double,
    public val background: Long,
) {
    /** JSON form. */
    public fun toJson(): JsonValue.Obj =
        jsonObjOf(
            "name" to JsonValue.Str(name),
            "description" to JsonValue.Str(description),
            "width" to JsonValue.Num.of(width),
            "height" to JsonValue.Num.of(height),
            "fps" to JsonValue.Num(fps),
            "background" to JsonValue.Str(ScriptColor.toHex(background)),
        )
}

/** Preset catalog; the single source both MCP and docs read from. */
public object EnginePresets {
    public val ALL: List<EnginePreset> =
        listOf(
            EnginePreset(
                "reel_vertical",
                "Vertical Reel/Short 1080x1920 at 30 fps",
                1080,
                1920,
                30.0,
                0xFF0A1128,
            ),
            EnginePreset(
                "reel_vertical_60",
                "Vertical Reel/Short 1080x1920 at 60 fps",
                1080,
                1920,
                60.0,
                0xFF0A1128,
            ),
            EnginePreset(
                "square_post",
                "Square post 1080x1080 at 30 fps",
                1080,
                1080,
                30.0,
                0xFF101418,
            ),
            EnginePreset(
                "landscape_1080p",
                "Landscape 1920x1080 at 30 fps",
                1920,
                1080,
                30.0,
                0xFF0A1128,
            ),
            EnginePreset(
                "portrait_4_5",
                "Portrait feed 1080x1350 at 30 fps",
                1080,
                1350,
                30.0,
                0xFF101418,
            ),
        )

    /** Lookup by name; null when unknown. */
    public fun find(name: String): EnginePreset? = ALL.firstOrNull { it.name == name }
}

private fun objSchema(
    description: String,
    vararg properties: Pair<String, McpSchema>,
    required: Set<String> = emptySet(),
): McpSchema.Obj =
    McpSchema.Obj(
        description = description,
        properties = linkedMapOf(*properties),
        required = required,
    )

private val SCENE_SCHEMA: McpSchema.Obj =
    objSchema(
        "Declarative scene: size, timing, background, and elements.",
        "width" to McpSchema.Num("Composition width in pixels.", integer = true, minimum = 16.0, maximum = 7680.0),
        "height" to McpSchema.Num("Composition height in pixels.", integer = true, minimum = 16.0, maximum = 7680.0),
        "fps" to McpSchema.Num("Frames per second.", minimum = 1.0, maximum = 240.0, default = 30.0),
        "durationSeconds" to McpSchema.Num("Duration in seconds.", minimum = 0.1, maximum = 3600.0),
        "background" to
            McpSchema.Str(
                "Background color as #RRGGBB or #AARRGGBB.",
                pattern = "^#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?$",
                default = "#0A1128",
            ),
        "elements" to
            McpSchema.Arr(
                "Scene elements in paint order.",
                McpSchema.AnyValue("One element object with a 'kind' field.", maxNodes = 2048),
                maxItems = 512,
            ),
        required = setOf("width", "height", "durationSeconds", "elements"),
    )

/** Parses the MCP scene JSON shape into an [HtmlScene]; throws typed errors. */
public object McpSceneParser {
    /** Converts validated scene arguments to a scene. */
    public fun parse(scene: ToolArguments): HtmlScene {
        val backgroundText = scene.string("background", "#0A1128")
        val background =
            ScriptColor.parseHex(backgroundText)
                ?: throw JsonRpcException(
                    JsonRpcError.invalidParams("background is not a hex color: '$backgroundText'"),
                )
        val elements =
            scene.array("elements").mapIndexed { index, node ->
                parseElement(node, index)
            }
        return HtmlScene(
            width = scene.int("width"),
            height = scene.int("height"),
            fps = scene.double("fps", 30.0),
            durationSeconds = scene.double("durationSeconds"),
            background = background,
            elements = elements,
        )
    }

    private fun parseElement(
        node: JsonValue,
        index: Int,
    ): HtmlElement {
        val obj =
            node as? JsonValue.Obj
                ?: throw JsonRpcException(
                    JsonRpcError.invalidParams("elements[$index] must be an object"),
                )
        val args = ToolArguments(obj)
        val kind =
            args.stringOrNull("kind")
                ?: throw JsonRpcException(
                    JsonRpcError.invalidParams("elements[$index].kind is required"),
                )
        val id = args.string("id", "el$index")

        fun color(
            name: String,
            fallback: String,
        ): Long {
            val text = args.string(name, fallback)
            return ScriptColor.parseHex(text)
                ?: throw JsonRpcException(
                    JsonRpcError.invalidParams("elements[$index].$name is not a hex color: '$text'"),
                )
        }
        return when (kind) {
            "rect" ->
                HtmlElement.Rect(
                    id = id,
                    x = args.double("x", 0.0),
                    y = args.double("y", 0.0),
                    width = args.double("width", 0.0),
                    height = args.double("height", 0.0),
                    fill = color("fill", "#FFFFFF"),
                    cornerRadius = args.double("cornerRadius", 0.0),
                )
            "ellipse", "circle" ->
                HtmlElement.Ellipse(
                    id = id,
                    x = args.double("x", 0.0),
                    y = args.double("y", 0.0),
                    width = args.double("width", args.double("radius", 0.0) * 2),
                    height = args.double("height", args.double("radius", 0.0) * 2),
                    fill = color("fill", "#FFFFFF"),
                )
            "line" ->
                HtmlElement.Line(
                    id = id,
                    x1 = args.double("x1", 0.0),
                    y1 = args.double("y1", 0.0),
                    x2 = args.double("x2", 0.0),
                    y2 = args.double("y2", 0.0),
                    stroke = color("stroke", "#FFFFFF"),
                    strokeWidth = args.double("strokeWidth", 2.0),
                )
            "text" ->
                HtmlElement.Text(
                    id = id,
                    text = args.string("text", ""),
                    x = args.double("x", 0.0),
                    y = args.double("y", 0.0),
                    sizePx = args.double("sizePx", 48.0),
                    fill = color("fill", "#FFFFFF"),
                    bold = args.boolean("bold", false),
                    align = args.string("align", "left"),
                )
            "image" ->
                HtmlElement.Image(
                    id = id,
                    src = args.string("src", ""),
                    x = args.double("x", 0.0),
                    y = args.double("y", 0.0),
                    width = args.double("width", 0.0),
                    height = args.double("height", 0.0),
                    fit = args.string("fit", "cover"),
                )
            else -> throw JsonRpcException(
                JsonRpcError.invalidParams(
                    "elements[$index].kind '$kind' is unknown " +
                        "(allowed: rect, ellipse, circle, line, text, image)",
                ),
            )
        }
    }
}

/** Builds the default thin tool registry (11 operations). */
public fun defaultMcpTools(): McpToolRegistry =
    McpToolRegistry(
        listOf(
            engineInfoTool(),
            presetListTool(),
            presetDescribeTool(),
            sceneValidateTool(),
            renderEstimateTool(),
            renderPlanTool(),
            htmlGenerateTool(),
            scriptCheckTool(),
            scriptRunTool(),
            cacheKeyTool(),
            auditRecentTool(),
        ),
    )

private fun engineInfoTool(): McpTool =
    McpTool(
        name = "engine_info",
        title = "Engine information",
        description = "Returns server identity, protocol versions, tool count, and active policy.",
        risk = ToolRisk.READ_ONLY,
        inputSchema = objSchema("No arguments."),
    ) { _, context ->
        jsonObjOf(
            "server" to JsonValue.Str(context.serverName),
            "version" to JsonValue.Str(context.serverVersion),
            "protocolVersions" to JsonValue.Arr(McpProtocol.SUPPORTED.map { JsonValue.Str(it) }),
            "backends" to
                JsonValue.Arr(
                    listOf("compose-skia", "html-bloodmotion").map { JsonValue.Str(it) },
                ),
            "scriptEngine" to JsonValue.Str("builtin"),
            "policy" to context.policy.toJson(),
        )
    }

private fun presetListTool(): McpTool =
    McpTool(
        name = "preset_list",
        title = "List composition presets",
        description = "Lists built-in composition presets (size, fps, background).",
        risk = ToolRisk.STATE_READ,
        inputSchema = objSchema("No arguments."),
    ) { _, _ ->
        jsonObjOf(
            "presets" to JsonValue.Arr(EnginePresets.ALL.map { it.toJson() }),
        )
    }

private fun presetDescribeTool(): McpTool =
    McpTool(
        name = "preset_describe",
        title = "Describe one preset",
        description = "Returns one preset by name, including a starter scene skeleton.",
        risk = ToolRisk.STATE_READ,
        inputSchema =
            objSchema(
                "Preset lookup.",
                "name" to
                    McpSchema.Str(
                        "Preset name from preset_list.",
                        enumValues = EnginePresets.ALL.map { it.name },
                    ),
                required = setOf("name"),
            ),
    ) { args, _ ->
        val preset =
            EnginePresets.find(args.string("name"))
                ?: throw JsonRpcException(JsonRpcError.invalidParams("unknown preset"))
        jsonObjOf(
            "preset" to preset.toJson(),
            "starterScene" to
                jsonObjOf(
                    "width" to JsonValue.Num.of(preset.width),
                    "height" to JsonValue.Num.of(preset.height),
                    "fps" to JsonValue.Num(preset.fps),
                    "durationSeconds" to JsonValue.Num(5.0),
                    "background" to JsonValue.Str(ScriptColor.toHex(preset.background)),
                    "elements" to JsonValue.Arr(emptyList()),
                ),
        )
    }

private fun sceneValidateTool(): McpTool =
    McpTool(
        name = "scene_validate",
        title = "Validate a scene",
        description = "Validates a declarative scene and reports every problem plus derived facts.",
        risk = ToolRisk.READ_ONLY,
        inputSchema =
            objSchema(
                "Scene validation.",
                "scene" to SCENE_SCHEMA,
                required = setOf("scene"),
            ),
    ) { args, _ ->
        val scene = McpSceneParser.parse(args.obj("scene"))
        val problems = scene.problems()
        jsonObjOf(
            "valid" to JsonValue.Bool(problems.isEmpty()),
            "problems" to JsonValue.Arr(problems.map { JsonValue.Str(it) }),
            "elementCount" to JsonValue.Num.of(scene.elements.size),
            "totalFrames" to JsonValue.Num.of(scene.totalFrames),
            "sceneHash" to JsonValue.Str(HtmlGenerator.sceneHash(scene)),
        )
    }

private fun renderEstimateTool(): McpTool =
    McpTool(
        name = "render_estimate",
        title = "Estimate render cost",
        description = "Estimates frames, pixel work, and a rough encode size for a scene.",
        risk = ToolRisk.READ_ONLY,
        inputSchema =
            objSchema(
                "Render estimate.",
                "scene" to SCENE_SCHEMA,
                "crf" to
                    McpSchema.Num(
                        "x264 CRF quality (lower is larger).",
                        integer = true,
                        minimum = 0.0,
                        maximum = 51.0,
                        default = 18.0,
                    ),
                required = setOf("scene"),
            ),
    ) { args, _ ->
        val scene = McpSceneParser.parse(args.obj("scene"))
        scene.requireValid()
        val crf = args.int("crf", 18)
        val megapixelFrames = scene.totalFrames.toDouble() * scene.width * scene.height / 1_000_000.0
        // Rough bitrate model: 0.12 bits/pixel at CRF 18, doubling every -6 CRF.
        val bitsPerPixel = 0.12 * Math.pow(2.0, (18 - crf) / 6.0)
        val estimatedBytes =
            (
                scene.totalFrames.toDouble() * scene.width * scene.height *
                    bitsPerPixel / 8.0
            ).toLong()
        jsonObjOf(
            "totalFrames" to JsonValue.Num.of(scene.totalFrames),
            "megapixelFrames" to JsonValue.Num(Math.round(megapixelFrames * 100) / 100.0),
            "estimatedBytes" to JsonValue.Num.of(estimatedBytes),
            "estimatedMegabytes" to
                JsonValue.Num(
                    Math.round(estimatedBytes / 1_000_000.0 * 100) / 100.0,
                ),
            "elementCount" to JsonValue.Num.of(scene.elements.size),
        )
    }

private fun renderPlanTool(): McpTool =
    McpTool(
        name = "render_plan",
        title = "Plan an HTML-backend render",
        description = "Builds a Bloodmotion invocation plan (argv, files, cache key). Executes nothing.",
        risk = ToolRisk.WORKSPACE_WRITE,
        inputSchema =
            objSchema(
                "Render plan.",
                "scene" to SCENE_SCHEMA,
                "outputFileName" to
                    McpSchema.Str(
                        "Plain .mp4 file name for the output.",
                        pattern = "^[A-Za-z0-9][A-Za-z0-9._-]*\\.mp4$",
                        default = "output.mp4",
                    ),
                "binaryVersion" to McpSchema.Str("Pinned Bloodmotion version.", maxLength = 64, default = "0.5.0"),
                "binarySha256" to
                    McpSchema.Str(
                        "Pinned Bloodmotion binary SHA-256 (64 hex chars).",
                        pattern = "^[0-9a-fA-F]{64}$",
                    ),
                "crf" to McpSchema.Num("x264 CRF quality.", integer = true, minimum = 0.0, maximum = 51.0, default = 18.0),
                "preset" to
                    McpSchema.Str(
                        "Encoder preset.",
                        enumValues = HtmlRenderRequest.PRESETS.sorted(),
                        default = "medium",
                    ),
                required = setOf("scene", "binarySha256"),
            ),
    ) { args, context ->
        val scene = McpSceneParser.parse(args.obj("scene"))
        val request =
            HtmlRenderRequest(
                scene = scene,
                outputFileName = args.string("outputFileName", "output.mp4"),
                crf = args.int("crf", 18),
                preset = args.string("preset", "medium"),
            )
        val pin =
            BloodmotionPin(
                version = args.string("binaryVersion", "0.5.0"),
                sha256 = args.string("binarySha256"),
                platform = "host",
            )
        val binaryPath = context.policy.workspaceRoot?.let { "$it/bin/bloodmotion" } ?: "bloodmotion"
        val plan = BloodmotionPlanner.plan(request, pin, binaryPath)
        jsonObjOf(
            "plan" to plan.toJson(),
            "commandPreview" to JsonValue.Str(plan.describeCommand()),
            "note" to JsonValue.Str("Plan only: the host must verify the binary pin before executing."),
        )
    }

private fun htmlGenerateTool(): McpTool =
    McpTool(
        name = "html_generate",
        title = "Generate deterministic HTML",
        description = "Generates the self-contained seek(t) HTML document for a scene.",
        risk = ToolRisk.WORKSPACE_WRITE,
        inputSchema =
            objSchema(
                "HTML generation.",
                "scene" to SCENE_SCHEMA,
                "outputPath" to
                    McpSchema.Str(
                        "Workspace-relative path the host would write to (validated, not written here).",
                        maxLength = 512,
                        default = "input/composition.html",
                    ),
                required = setOf("scene"),
            ),
    ) { args, context ->
        val scene = McpSceneParser.parse(args.obj("scene"))
        val relative = args.string("outputPath", "input/composition.html")
        val resolved = WorkspacePathGuard.resolve(context.policy.workspaceRoot, relative)
        val generated = HtmlGenerator.generate(scene)
        jsonObjOf(
            "outputPath" to JsonValue.Str(resolved),
            "html" to JsonValue.Str(generated.html),
            "sha256" to JsonValue.Str(generated.sha256),
            "sceneHash" to JsonValue.Str(generated.sceneHash),
            "byteSize" to JsonValue.Num.of(generated.byteSize),
        )
    }

private fun scriptCheckTool(): McpTool =
    McpTool(
        name = "script_check",
        title = "Check a script layer",
        description = "Parses and statically checks script source without running it.",
        risk = ToolRisk.READ_ONLY,
        inputSchema =
            objSchema(
                "Script check.",
                "source" to McpSchema.Str("Script source code.", minLength = 1, maxLength = 262_144),
                required = setOf("source"),
            ),
    ) { args, _ ->
        val source = args.string("source")
        try {
            val program = ScriptParser().parse(source)
            val problems = ScriptStaticCheck.check(program)
            jsonObjOf(
                "valid" to JsonValue.Bool(problems.isEmpty()),
                "problems" to JsonValue.Arr(problems.map { JsonValue.Str(it) }),
                "nodeCount" to JsonValue.Num.of(program.nodeCount()),
                "tokenCount" to JsonValue.Num.of(program.tokenCount),
                "hasDrawFunction" to JsonValue.Bool(program.hasDrawFunction()),
                "topLevelFunctions" to
                    JsonValue.Arr(
                        program.topLevelFunctions().map { JsonValue.Str(it) },
                    ),
                "sourceHash" to JsonValue.Str(Sha256.hex(source)),
            )
        } catch (e: ScriptException) {
            jsonObjOf(
                "valid" to JsonValue.Bool(false),
                "problems" to JsonValue.Arr(listOf(JsonValue.Str(e.message ?: "script error"))),
                "phase" to JsonValue.Str(e.phase),
                "sourceHash" to JsonValue.Str(Sha256.hex(source)),
            )
        }
    }

private fun scriptRunTool(): McpTool =
    McpTool(
        name = "script_run",
        title = "Run a script for one frame",
        description = "Runs a deterministic script for one frame and returns its draw commands summary.",
        risk = ToolRisk.READ_ONLY,
        inputSchema =
            objSchema(
                "Script run.",
                "source" to McpSchema.Str("Script source code.", minLength = 1, maxLength = 262_144),
                "width" to McpSchema.Num("Frame width.", integer = true, minimum = 16.0, maximum = 7680.0, default = 1080.0),
                "height" to McpSchema.Num("Frame height.", integer = true, minimum = 16.0, maximum = 7680.0, default = 1920.0),
                "frameIndex" to McpSchema.Num("Frame index.", integer = true, minimum = 0.0, maximum = 1_000_000.0, default = 0.0),
                "fps" to McpSchema.Num("Frames per second.", minimum = 1.0, maximum = 240.0, default = 30.0),
                "durationSeconds" to McpSchema.Num("Composition duration.", minimum = 0.1, maximum = 3600.0, default = 5.0),
                "seed" to McpSchema.Num("Deterministic seed.", integer = true, default = 1.0),
                required = setOf("source"),
            ),
    ) { args, _ ->
        val source = args.string("source")
        val context =
            ScriptFrameContext(
                width = args.int("width", 1080),
                height = args.int("height", 1920),
                frameIndex = args.long("frameIndex", 0),
                fps = args.double("fps", 30.0),
                durationSeconds = args.double("durationSeconds", 5.0),
                seed = args.long("seed", 1),
            )
        try {
            val result = ScriptInterpreter().evaluate(source, context, ScriptLimits.strict())
            val bounds = DrawCommandAnalysis.bounds(result.commands)
            jsonObjOf(
                "ok" to JsonValue.Bool(true),
                "commandCount" to JsonValue.Num.of(result.commands.size),
                "commandsByType" to
                    JsonValue.Obj(
                        LinkedHashMap(
                            result.commandSummary().mapValues { JsonValue.Num.of(it.value) },
                        ),
                    ),
                "stepsUsed" to JsonValue.Num.of(result.stepsUsed),
                "balanced" to JsonValue.Bool(DrawCommandAnalysis.isBalanced(result.commands)),
                "fingerprintHash" to
                    JsonValue.Str(
                        Sha256.hex(DrawCommandAnalysis.fingerprint(result.commands)),
                    ),
                "bounds" to
                    if (bounds == null) {
                        JsonValue.Null
                    } else {
                        jsonObjOf(
                            "minX" to JsonValue.Num(bounds.minX),
                            "minY" to JsonValue.Num(bounds.minY),
                            "maxX" to JsonValue.Num(bounds.maxX),
                            "maxY" to JsonValue.Num(bounds.maxY),
                        )
                    },
                "logs" to JsonValue.Arr(result.logs.map { JsonValue.Str(it) }),
                "returnValue" to scriptValueToJson(result.returnValue),
            )
        } catch (e: ScriptException) {
            jsonObjOf(
                "ok" to JsonValue.Bool(false),
                "phase" to JsonValue.Str(e.phase),
                "error" to JsonValue.Str(e.message ?: "script error"),
            )
        }
    }

private fun scriptValueToJson(value: ScriptValue): JsonValue =
    when (value) {
        ScriptValue.Null -> JsonValue.Null
        is ScriptValue.Bool -> JsonValue.Bool(value.value)
        is ScriptValue.Num -> if (value.value.isFinite()) JsonValue.Num(value.value) else JsonValue.Null
        is ScriptValue.Str -> JsonValue.Str(value.value)
        is ScriptValue.Arr -> JsonValue.Arr(value.items.take(256).map { scriptValueToJson(it) })
        is ScriptValue.Obj ->
            JsonValue.Obj(
                LinkedHashMap(
                    value.fields.entries
                        .take(256)
                        .associate { it.key to scriptValueToJson(it.value) },
                ),
            )
        is ScriptValue.Callable -> JsonValue.Str("function ${value.displayName}()")
    }

private fun cacheKeyTool(): McpTool =
    McpTool(
        name = "cache_key",
        title = "Compute a render cache key",
        description = "Computes the content cache key for a scene + binary pin + encode settings.",
        risk = ToolRisk.READ_ONLY,
        inputSchema =
            objSchema(
                "Cache key.",
                "scene" to SCENE_SCHEMA,
                "binaryVersion" to McpSchema.Str("Pinned Bloodmotion version.", maxLength = 64, default = "0.5.0"),
                "binarySha256" to
                    McpSchema.Str(
                        "Pinned Bloodmotion binary SHA-256 (64 hex chars).",
                        pattern = "^[0-9a-fA-F]{64}$",
                    ),
                "crf" to McpSchema.Num("x264 CRF quality.", integer = true, minimum = 0.0, maximum = 51.0, default = 18.0),
                "preset" to
                    McpSchema.Str(
                        "Encoder preset.",
                        enumValues = HtmlRenderRequest.PRESETS.sorted(),
                        default = "medium",
                    ),
                required = setOf("scene", "binarySha256"),
            ),
    ) { args, _ ->
        val scene = McpSceneParser.parse(args.obj("scene"))
        val request =
            HtmlRenderRequest(
                scene = scene,
                outputFileName = "output.mp4",
                crf = args.int("crf", 18),
                preset = args.string("preset", "medium"),
            )
        val pin = BloodmotionPin(args.string("binaryVersion", "0.5.0"), args.string("binarySha256"), "host")
        jsonObjOf(
            "cacheKey" to JsonValue.Str(BloodmotionPlanner.cacheKey(request, pin)),
            "sceneHash" to JsonValue.Str(HtmlGenerator.sceneHash(scene)),
        )
    }

private fun auditRecentTool(): McpTool =
    McpTool(
        name = "audit_recent",
        title = "Recent tool-call audit",
        description = "Returns recent tool-call audit entries (names and outcomes, never arguments).",
        risk = ToolRisk.STATE_READ,
        inputSchema =
            objSchema(
                "Audit query.",
                "limit" to McpSchema.Num("Maximum entries.", integer = true, minimum = 1.0, maximum = 200.0, default = 50.0),
            ),
    ) { args, context ->
        val entries = context.audit.recent(args.int("limit", 50))
        jsonObjOf(
            "entries" to JsonValue.Arr(entries.map { it.toJson() }),
            "retained" to JsonValue.Num.of(context.audit.size()),
        )
    }
