package com.rotalex.videostudio.core.engine.publish.captions

import com.rotalex.videostudio.core.engine.publish.core.slugify
import com.rotalex.videostudio.core.engine.publish.platforms.Platform

/**
 * Link management: UTM-tagged outbound links per platform/campaign and the
 * single bio link rotation. Attribution only works when every surface tags
 * consistently, so tagging is generated here, never typed by hand.
 */

data class UtmParameters(
    val source: String,
    val medium: String = "social",
    val campaign: String,
    val content: String? = null,
) {
    fun queryString(): String {
        val parts =
            mutableListOf(
                "utm_source=${encode(source)}",
                "utm_medium=${encode(medium)}",
                "utm_campaign=${encode(campaign)}",
            )
        if (content != null) parts += "utm_content=${encode(content)}"
        return parts.joinToString("&")
    }

    companion object {
        fun encode(value: String): String =
            buildString {
                for (byte in value.encodeToByteArray()) {
                    val char = byte.toInt().toChar()
                    if (char.isLetterOrDigit() || char in "-_.~") {
                        append(char)
                    } else {
                        append('%')
                        append(
                            byte
                                .toInt()
                                .and(0xFF)
                                .toString(16)
                                .uppercase()
                                .padStart(2, '0'),
                        )
                    }
                }
            }

        fun decode(value: String): String {
            val bytes = mutableListOf<Byte>()
            var index = 0
            while (index < value.length) {
                if (value[index] == '%' && index + 2 < value.length) {
                    val hex = value.substring(index + 1, index + 3)
                    val byte = hex.toIntOrNull(16)
                    if (byte != null) {
                        bytes += byte.toByte()
                        index += 3
                        continue
                    }
                }
                if (value[index] == '+') {
                    bytes += ' '.code.toByte()
                } else {
                    bytes += value[index].code.toByte()
                }
                index++
            }
            return bytes.toByteArray().decodeToString()
        }
    }
}

object LinkManager {
    /** Tags a URL for one platform post; existing query params are kept. */
    fun tag(
        url: String,
        platform: Platform,
        campaign: String,
        videoId: String? = null,
    ): String {
        require(url.startsWith("https://") || url.startsWith("http://")) {
            "only http(s) URLs can be tagged: $url"
        }
        val withoutFragment = url.substringBefore('#')
        val fragment = url.substringAfter('#', "")
        val separator = if (withoutFragment.contains('?')) "&" else "?"
        val utm =
            UtmParameters(
                source = platform.id,
                campaign = slugify(campaign, 48),
                content = videoId?.let { slugify(it, 48) },
            )
        val tagged = withoutFragment + separator + utm.queryString()
        return if (fragment.isEmpty()) tagged else "$tagged#$fragment"
    }

    /** Extracts UTM parameters from a tagged URL, for attribution reads. */
    fun parseUtm(url: String): UtmParameters? {
        val query = url.substringAfter('?', "").substringBefore('#')
        if (query.isEmpty()) return null
        val params =
            query
                .split('&')
                .mapNotNull { pair ->
                    val pieces = pair.split('=', limit = 2)
                    if (pieces.size != 2) null else pieces[0] to UtmParameters.decode(pieces[1])
                }.toMap()
        val source = params["utm_source"] ?: return null
        val campaign = params["utm_campaign"] ?: return null
        return UtmParameters(
            source = source,
            medium = params["utm_medium"] ?: "social",
            campaign = campaign,
            content = params["utm_content"],
        )
    }

    fun stripUtm(url: String): String {
        val base = url.substringBefore('?')
        val query = url.substringAfter('?', "").substringBefore('#')
        val kept = query.split('&').filter { it.isNotBlank() && !it.startsWith("utm_") }
        val fragment = url.substringAfter('#', "")
        val rebuilt = if (kept.isEmpty()) base else base + "?" + kept.joinToString("&")
        return if (fragment.isEmpty()) rebuilt else "$rebuilt#$fragment"
    }
}

/** The one bio link, rotated to whatever the latest post promotes. */
data class BioLink(
    val url: String,
    val label: String,
    val videoId: String?,
    val setAtEpochSecond: Long,
    val expiresAtEpochSecond: Long? = null,
) {
    fun isExpired(nowEpochSecond: Long): Boolean = expiresAtEpochSecond != null && nowEpochSecond >= expiresAtEpochSecond
}

class BioLinkRotation(
    private val defaultLink: BioLink,
) {
    private var current: BioLink = defaultLink
    private val history = mutableListOf<BioLink>()

    fun current(nowEpochSecond: Long): BioLink = if (current.isExpired(nowEpochSecond)) defaultLink else current

    fun rotate(link: BioLink) {
        history += current
        current = link
    }

    fun history(): List<BioLink> = history.toList()
}
