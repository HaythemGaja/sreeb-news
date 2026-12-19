package com.mizan.sreebnews

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** v1.28 pure helpers: idle fullscreen, quality, custom sources, times. */
object V128 {
    fun publishedLabel(publishedMs: Long, nowMs: Long): String {
        if (publishedMs <= 0L) return "time unknown"
        val date = SimpleDateFormat("MMM d, h:mm a", Locale.US).format(Date(publishedMs))
        val rel = Logic.relativeAge(publishedMs, nowMs)
        return if (rel.isBlank()) date else "$rel · $date"
    }

    fun tempBoth(tempC: Double, primaryF: Boolean = true): String {
        val f = kotlin.math.round(tempC * 9 / 5 + 32).toInt()
        val c = kotlin.math.round(tempC).toInt()
        return if (primaryF) "$f°F / $c°C" else "$c°C / $f°F"
    }
    fun tempRangeBoth(loC: Double, hiC: Double, primaryF: Boolean = true): String =
        tempBoth(loC, primaryF) + " – " + tempBoth(hiC, primaryF)

    fun idleDue(lastInputMs: Long, nowMs: Long, timeoutSec: Int, eligible: Boolean): Boolean =
        eligible && timeoutSec > 0 && lastInputMs > 0 &&
            nowMs - lastInputMs >= timeoutSec * 1000L

    val idleOptions = listOf(30 to "30 sec", 60 to "1 min", 120 to "2 min",
        300 to "5 min", 0 to "Off")

    val qualityOptions = listOf(
        "auto" to "Auto", "hd2160" to "4K", "hd1440" to "1440p",
        "hd1080" to "1080p HD", "hd720" to "720p", "large" to "480p",
        "medium" to "360p",
    )

    fun qualityLabel(code: String?): String = when (code?.lowercase(Locale.US)) {
        "hd2160", "highres" -> "4K"
        "hd1440" -> "1440p"
        "hd1080" -> "1080p HD"
        "hd720" -> "720p"
        "large" -> "480p"
        "medium" -> "360p"
        "small" -> "240p"
        "tiny" -> "144p"
        "auto", "default" -> "Auto"
        else -> ""
    }

    fun liveQualityLabel(width: Int, height: Int, bitrateKbps: Int = 0): String {
        if (width <= 0 || height <= 0) return ""
        val base = when {
            height >= 2000 -> "4K"
            height >= 1300 -> "1440p"
            height >= 1000 -> "1080p HD"
            height >= 700 -> "720p"
            height >= 460 -> "480p"
            height >= 340 -> "360p"
            else -> "${height}p"
        }
        val res = "$base · ${width}×$height"
        return if (bitrateKbps > 0) "$res · ${bitrateKbps} kbps" else res
    }

    fun allSources(prefs: UserPrefs): List<Source> = Catalog.sources + prefs.customSources
    fun sourceById(prefs: UserPrefs, id: String): Source? =
        prefs.customSources.firstOrNull { it.id == id } ?: Catalog.byId(id)
    fun isCustom(src: Source) = src.id.startsWith("custom_")
    fun customSourceId(channelId: String) = "custom_$channelId"

    data class ChannelInput(val channelId: String?, val handle: String?)
    private val channelIdRegex = Regex("UC[A-Za-z0-9_-]{22}")
    private val handleRegex = Regex("@[A-Za-z0-9._-]{3,30}")
    private val legacyRegex = Regex("youtube\\.com/(?:c|user)/([A-Za-z0-9._-]{3,30})")

    /** Accepts UC id, @handle, or youtube.com channel/@handle/c/user URL. */
    fun parseChannelInput(raw: String): ChannelInput? {
        val s = raw.trim()
        if (s.isBlank()) return null
        channelIdRegex.find(s)?.let {
            if (s == it.value || "/channel/" in s) return ChannelInput(it.value, null)
        }
        handleRegex.find(s)?.let {
            if (s == it.value || "youtube.com/" in s) return ChannelInput(null, it.value)
        }
        legacyRegex.find(s)?.let { return ChannelInput(null, "@" + it.groupValues[1]) }
        return null
    }

    fun extractChannelId(html: String): String? =
        Regex("\"(?:channelId|externalId)\":\"(UC[A-Za-z0-9_-]{22})\"")
            .find(html)?.groupValues?.get(1)
            ?: Regex("youtube\\.com/channel/(UC[A-Za-z0-9_-]{22})")
                .find(html)?.groupValues?.get(1)

    fun extractOg(html: String, property: String): String =
        Regex("<meta[^>]+property=\"$property\"[^>]+content=\"([^\"]+)\"")
            .find(html)?.groupValues?.get(1)?.let { Logic.unescape(it) }
            ?: Regex("<meta[^>]+content=\"([^\"]+)\"[^>]+property=\"$property\"")
                .find(html)?.groupValues?.get(1)?.let { Logic.unescape(it) } ?: ""

    private fun esc(s: String): String = s.replace("\\", "\\\\")
        .replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r")
    private fun unesc(s: String): String {
        val sb = StringBuilder(); var i = 0
        while (i < s.length) {
            if (s[i] == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    't' -> sb.append('\t'); 'n' -> sb.append('\n')
                    'r' -> sb.append('\r'); else -> sb.append(s[i + 1])
                }
                i += 2
            } else { sb.append(s[i]); i++ }
        }
        return sb.toString()
    }

    fun encodeCustomSources(sources: List<Source>): String =
        sources.joinToString("\n") {
            listOf(it.id, it.name, it.channelId, it.language, it.country,
                it.level.name, it.region, it.topics.joinToString(","))
                .joinToString("\t") { f -> esc(f) }
        }

    fun decodeCustomSources(text: String): MutableList<Source> =
        text.lineSequence().filter { it.isNotBlank() }.mapNotNull { line ->
            val f = line.split("\t").map { unesc(it) }
            if (f.size < 8 || !channelIdRegex.matches(f[2])) null
            else Source(f[0], f[1], f[2], f[3], f[4],
                runCatching { Level.valueOf(f[5]) }.getOrDefault(Level.WORLD),
                f[6], f[7].split(",").filter { it.isNotBlank() })
        }.toMutableList()
}
