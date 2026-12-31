package com.rotalex.videostudio.core.engine.storyboard

/**
 * End-to-end storyboard pipeline facade.
 *
 * One call turns script text into every planning artifact: parsed
 * script, beat breakdown, timing, shot list, panels + layout, scene
 * graph, continuity/coverage/pacing reports, subtitles, schedule and
 * analysis. Each stage is also usable standalone; the facade only wires
 * options through and aggregates findings into one sorted report.
 *
 * Library boundary: JSON/CSV/Markdown exporters are pure functions in
 * this package. If the repo later adopts kotlinx.serialization or a
 * Fountain library, it plugs in behind [ScriptSourceAdapter] /
 * [StoryboardSinkAdapter] without touching the model (see doc #103).
 */

/** Options for the whole pipeline. */
data class StoryboardOptions(
    val parser: ParserOptions = ParserOptions(),
    val breakdown: BreakdownOptions = BreakdownOptions(),
    val shots: ShotListOptions = ShotListOptions(),
    val profile: VoiceProfile = VoiceProfile.ES_DEFAULT,
    val aspect: AspectRatio = AspectRatio.VERTICAL_9_16,
    val pageSpec: PageSpec = PageSpec(),
    val pageBreakPerScene: Boolean = false,
    val captionStyle: CaptionStyle = CaptionStyle.VERTICAL,
    val continuityData: ContinuityData = ContinuityData(),
    val scheduleCosts: ScheduleCosts = ScheduleCosts(),
    val template: FormatTemplate? = null,
    val targetSeconds: Double? = null,
)

/** Every artifact produced by one pipeline run. */
data class StoryboardPackage(
    val parse: ParseResult,
    val breakdown: ScriptBreakdown,
    val timing: ScriptTiming,
    val shotList: ShotList,
    val panels: List<Panel>,
    val layout: StoryboardLayout,
    val graph: SceneGraph,
    val subtitles: List<SubtitleCue>,
    val schedule: Schedule,
    val analysis: ScriptAnalysis,
    val report: CheckReport,
) {
    val script: Script get() = parse.script
    val totalSeconds: Double get() = timing.totalSeconds

    /** One-line summary for logs and morning reports. */
    fun summaryLine(): String =
        "${script.title}: ${script.sceneCount} escenas, " +
            "${breakdown.totalBeats} beats, ${shotList.shots.size} planos, " +
            "${layout.pageCount} páginas, " +
            StoryboardMath.formatTimecode(totalSeconds) + ", " +
            "${report.errors.size} errores, " +
            "${report.warnings.size} avisos"
}

/** Adapter seam for external script sources (files, libraries, MCP). */
interface ScriptSourceAdapter {
    /** Human-readable source name for reports. */
    val name: String

    /** Loads raw script text; throws on unrecoverable input. */
    fun load(): String
}

/** Adapter seam for external sinks (exporters, renderers, storage). */
interface StoryboardSinkAdapter {
    val name: String

    /** Consumes a finished package; returns artifact identifiers. */
    fun store(pkg: StoryboardPackage): List<String>
}

/** In-memory source, used by tests and the CLI `--text` path. */
class TextScriptSource(
    private val text: String,
    override val name: String = "text",
) : ScriptSourceAdapter {
    override fun load(): String = text
}

/** Collecting sink: records artifact names without doing I/O. */
class CollectingSink(
    override val name: String = "collecting",
) : StoryboardSinkAdapter {
    val stored = mutableListOf<StoryboardPackage>()

    override fun store(pkg: StoryboardPackage): List<String> {
        stored.add(pkg)
        return listOf(
            "storyboard.json",
            "shots.csv",
            "storyboard.md",
            "subtitles.srt",
            "callsheet.csv",
        )
    }
}

object StoryboardEngine {
    /** Runs the full pipeline from raw script text. */
    fun run(
        sourceText: String,
        options: StoryboardOptions = StoryboardOptions(),
    ): StoryboardPackage {
        val parse = ScriptParser.parse(sourceText, options.parser)
        return runParsed(parse, options)
    }

    /** Runs the pipeline from a source adapter. */
    fun run(
        source: ScriptSourceAdapter,
        options: StoryboardOptions = StoryboardOptions(),
    ): StoryboardPackage = run(source.load(), options)

    /** Runs the pipeline from an already-parsed script. */
    fun runParsed(
        parse: ParseResult,
        options: StoryboardOptions = StoryboardOptions(),
    ): StoryboardPackage {
        val script = parse.script
        val breakdownOptions =
            options.breakdown.copy(
                profile = options.profile,
            )
        val breakdown = BeatBreakdown.breakdownScript(script, breakdownOptions)
        val timing = NarrationTiming.timeScript(script, options.profile)

        var shotList =
            ShotListGenerator.generate(
                script,
                breakdown,
                options.shots.copy(profile = options.profile),
            )
        val target = options.targetSeconds
        if (target != null && target > 0) {
            shotList = ShotListGenerator.fitToTarget(shotList, target)
        }

        val panels =
            StoryboardPanels.panelsFromShots(
                shotList.shots,
                options.aspect,
            )
        val layout =
            StoryboardPanels.layout(
                panels,
                options.pageSpec,
                options.pageBreakPerScene,
            )
        val graph =
            SceneGraph.withPropDependencies(
                script,
                options.continuityData,
            )
        val subtitles =
            SubtitleEngine.cuesFromShots(
                shotList,
                options.captionStyle,
                options.profile,
            )
        val schedule =
            ProductionScheduler.schedule(
                shotList.shots,
                nightScenes = ProductionScheduler.nightScenes(script),
                costs = options.scheduleCosts,
            )
        val analysis = ScriptAnalysisEngine.analyze(script, options.profile)

        val findings = mutableListOf<Finding>()
        findings += parse.diagnostics
        findings += BeatBreakdown.pacingFindings(breakdown)
        findings += ShotListGenerator.coverageFindings(script, shotList)
        findings +=
            ContinuityChecker
                .checkAll(
                    script,
                    shotList.shots,
                    options.continuityData,
                ).findings
        findings += SceneGraphValidator.validate(graph).findings
        findings += StoryboardPanels.validateLayout(layout)
        findings += SubtitleEngine.validate(subtitles, options.captionStyle)
        findings +=
            ProductionScheduler.scheduleFindings(
                schedule,
                options.scheduleCosts,
            )
        if (target != null) {
            findings +=
                ScriptAnalysisEngine.shortFormFindings(
                    script,
                    target,
                    options.profile,
                )
        }
        val template = options.template
        if (template != null) {
            findings +=
                FormatTemplates.conformanceFindings(
                    template,
                    breakdown,
                )
        }

        return StoryboardPackage(
            parse = parse,
            breakdown = breakdown,
            timing = timing,
            shotList = shotList,
            panels = panels,
            layout = layout,
            graph = graph,
            subtitles = subtitles,
            schedule = schedule,
            analysis = analysis,
            report = CheckReport(findings).sorted(),
        )
    }

    /**
     * All export artifacts as filename -> content, deterministic order.
     * The caller decides where bytes go; this function does no I/O.
     */
    fun artifacts(pkg: StoryboardPackage): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        result["script.json"] = StoryboardExport.scriptJson(pkg.script)
        result["breakdown.json"] = StoryboardExport.breakdownJson(pkg.breakdown)
        result["shots.json"] = StoryboardExport.shotListJson(pkg.shotList)
        result["panels.json"] = StoryboardExport.panelsJson(pkg.layout)
        result["report.json"] = StoryboardExport.reportJson(pkg.report)
        result["shots.csv"] = StoryboardExport.shotListCsv(pkg.shotList)
        result["breakdown.csv"] =
            StoryboardExport.breakdownCsv(
                pkg.script,
                pkg.breakdown,
                pkg.timing,
            )
        result["timing.csv"] = StoryboardExport.timingCsv(pkg.timing)
        result["callsheet.csv"] =
            ProductionScheduler.callSheetCsv(
                pkg.schedule,
                pkg.shotList.shots,
            )
        result["storyboard.md"] =
            StoryboardExport.storyboardMarkdown(
                pkg.script,
                pkg.breakdown,
                pkg.shotList,
                pkg.timing,
            )
        result["report.md"] =
            StoryboardExport.reportMarkdown(
                "Informe de continuidad y planificación",
                pkg.report,
            )
        result["subtitles.srt"] = SubtitleEngine.toSrt(pkg.subtitles)
        result["subtitles.vtt"] = SubtitleEngine.toWebVtt(pkg.subtitles)
        result["scene-graph.dot"] =
            SceneGraphValidator.toDot(
                pkg.graph,
                pkg.script.title,
            )
        result["script.fountain"] = ScriptParser.render(pkg.script)
        return result
    }

    /** Runs the pipeline and stores artifacts through a sink adapter. */
    fun runAndStore(
        source: ScriptSourceAdapter,
        sink: StoryboardSinkAdapter,
        options: StoryboardOptions = StoryboardOptions(),
    ): Pair<StoryboardPackage, List<String>> {
        val pkg = run(source, options)
        return pkg to sink.store(pkg)
    }

    /**
     * Quick estimate without full planning: duration and scene/beat
     * counts only, for list views and batch triage.
     */
    fun quickEstimate(
        sourceText: String,
        profile: VoiceProfile = VoiceProfile.ES_DEFAULT,
    ): QuickEstimate {
        val parse = ScriptParser.parse(sourceText)
        val timing = NarrationTiming.timeScript(parse.script, profile)
        val breakdown =
            BeatBreakdown.breakdownScript(
                parse.script,
                BreakdownOptions(profile = profile),
            )
        return QuickEstimate(
            title = parse.script.title,
            scenes = parse.script.sceneCount,
            beats = breakdown.totalBeats,
            dialogueWords = parse.script.dialogueWordCount,
            estimatedSeconds = timing.totalSeconds,
            characters = parse.script.characters,
        )
    }
}

/** Lightweight triage estimate. */
data class QuickEstimate(
    val title: String,
    val scenes: Int,
    val beats: Int,
    val dialogueWords: Int,
    val estimatedSeconds: Double,
    val characters: List<String>,
) {
    fun fitsWindow(
        minSeconds: Double,
        maxSeconds: Double,
    ): Boolean = estimatedSeconds in minSeconds..maxSeconds
}
