package com.rotalex.videostudio.core.engine.publish.distribution

import com.rotalex.videostudio.core.engine.publish.captions.CaptionLinter
import com.rotalex.videostudio.core.engine.publish.captions.LintContext
import com.rotalex.videostudio.core.engine.publish.compliance.CreditChecker
import com.rotalex.videostudio.core.engine.publish.compliance.SubtitleValidator
import com.rotalex.videostudio.core.engine.publish.packaging.PublishPackage
import com.rotalex.videostudio.core.engine.publish.platforms.MediaValidator
import com.rotalex.videostudio.core.engine.publish.platforms.Platform
import com.rotalex.videostudio.core.engine.publish.platforms.PlatformProfiles

/**
 * The readiness gate: one place that runs every pre-approval check over a
 * publish package and returns a single report. Approval (human or auto) only
 * ever sees this report, so no check can be forgotten by a caller wiring its
 * own subset.
 */

data class ReadinessContext(
    val sponsored: Boolean = false,
    val aiGenerated: Boolean = false,
    val monetised: Boolean = false,
    val accountHandle: String = "",
    val bannedPhrases: List<String> = emptyList(),
    val competitorHandles: List<String> = emptyList(),
    val requireSubtitles: Boolean = false,
    val requireCallToAction: Boolean = true,
    val creditsText: String = "",
)

data class ReadinessReport(
    val packageId: String,
    val checksum: String,
    val gates: GateReport,
    val details: List<String>,
) {
    val isReady: Boolean get() = gates.allPassed
    val failedGates: List<String> get() = gates.failures.map { it.gate }
}

object ReadinessGate {
    fun evaluate(
        pkg: PublishPackage,
        context: ReadinessContext,
    ): ReadinessReport {
        val results = mutableListOf<GateResult>()
        val details = mutableListOf<String>()

        // Package structure.
        val completeness = pkg.completenessIssues()
        results +=
            GateResult(
                "package.complete",
                completeness.isEmpty(),
                completeness.joinToString("; "),
            )
        details += completeness.map { "package: $it" }

        // Media per platform.
        for (platform in pkg.platforms.sortedBy { it.id }) {
            val validation = MediaValidator.validate(pkg.media, PlatformProfiles.of(platform))
            results +=
                GateResult(
                    "media.${platform.id}",
                    validation.isPublishable,
                    validation.blockers.joinToString("; ") { it.message },
                )
            details += validation.warnings.map { "media.${platform.id} warning: ${it.message}" }
        }

        // Captions per platform.
        val lintContext =
            LintContext(
                accountHandle = context.accountHandle,
                sponsored = context.sponsored,
                aiGenerated = context.aiGenerated,
                requireCallToAction = context.requireCallToAction,
                bannedPhrases = context.bannedPhrases,
                competitorHandles = context.competitorHandles,
            )
        for ((platform, caption) in pkg.captions.entries.sortedBy { it.key.id }) {
            val report =
                CaptionLinter.lint(
                    caption.text,
                    PlatformProfiles.of(platform),
                    lintContext,
                )
            results +=
                GateResult(
                    "caption.${platform.id}",
                    report.isPublishable,
                    report.blockers.joinToString("; ") { it.description },
                )
            details += report.warnings.map { "caption.${platform.id} warning: ${it.description}" }
        }

        // Credits and licences.
        val creditIssues =
            CreditChecker.check(
                pkg.credits,
                context.monetised,
                context.creditsText,
            )
        results +=
            GateResult(
                "credits.licences",
                creditIssues.none { it.blocker },
                creditIssues.filter { it.blocker }.joinToString("; ") { it.message },
            )

        // Subtitles.
        if (context.requireSubtitles && pkg.subtitleTracks.isEmpty()) {
            results += GateResult("subtitles.present", false, "no subtitle track in package")
        } else {
            val subtitleIssues =
                pkg.subtitleTracks.flatMap { track ->
                    SubtitleValidator
                        .validate(track, pkg.media.durationSeconds)
                        .map { "${track.language}: ${it.message}" }
                }
            results +=
                GateResult(
                    "subtitles.valid",
                    subtitleIssues.isEmpty(),
                    subtitleIssues.joinToString("; "),
                )
        }

        // Cover.
        val coverIssues = pkg.cover?.issues().orEmpty()
        val needsCover = pkg.platforms.any { PlatformProfiles.of(it).supportsCustomCover }
        results +=
            GateResult(
                "cover.ready",
                !needsCover || (pkg.cover != null && coverIssues.isEmpty()),
                coverIssues.joinToString("; "),
            )

        return ReadinessReport(
            packageId = pkg.packageId,
            checksum = pkg.contentChecksum(),
            gates = GateReport(results),
            details = details,
        )
    }

    /** Platforms in the package whose individual gates all pass. */
    fun readyPlatforms(
        pkg: PublishPackage,
        context: ReadinessContext,
    ): Set<Platform> {
        val report = evaluate(pkg, context)
        val failed = report.failedGates.toSet()
        val globalFailure = failed.any { !it.contains('.') || it.startsWith("package") || it.startsWith("credits") }
        if (globalFailure) return emptySet()
        return pkg.platforms
            .filter { platform ->
                "media.${platform.id}" !in failed && "caption.${platform.id}" !in failed
            }.toSet()
    }
}
