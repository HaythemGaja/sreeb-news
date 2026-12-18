package com.mizan.sreebnews

internal fun UserPrefs.watchedMembership(): Set<String> = HashSet(watched)

/** A completed clip leaves every normal queue, including a singleton.
 * History alone can retain a finished item. The cursor follows the
 * successor in the original order even when stale entries are removed. */
internal data class QueueCursor(val clips: List<Clip>, val index: Int)

internal fun afterCompletion(
    queue: List<Clip>, finishedId: String, watched: Set<String>, category: String,
): QueueCursor {
    val index = queue.indexOfFirst { it.videoId == finishedId }
    if (index < 0) return QueueCursor(queue, 0)
    if (category == "watched") return QueueCursor(queue, (index + 1) % queue.size)
    val keep = { c: Clip -> c.videoId != finishedId && c.videoId !in watched }
    val remaining = queue.filter(keep)
    val before = queue.take(index).count(keep)
    return QueueCursor(remaining, if (before < remaining.size) before else 0)
}

internal fun List<Clip>.playableFor(category: String, watched: Set<String>): List<Clip> =
    filter { (it.videoId in watched) == (category == "watched") }

/** Compute the candidate video matches once, then bucket them without
 * matching the whole pool again for each category or remote click. */
internal class VideoHeadlines(
    headlines: List<Headline>, clips: List<Clip>, prefs: UserPrefs, history: Boolean,
) {
    private val entries: List<Logic.HeadlineRailEntry>
    private val byCategory: Map<String, List<Logic.HeadlineRailEntry>>

    init {
        val candidates = clips.filter {
            (it.videoId in prefs.watched) == history && Logic.isEligibleSource(it.sourceId, prefs)
        }.distinctBy { it.videoId }.map { it to Logic.titleTokens(it.title) }
        val sources = candidates.groupBy { it.first.sourceId }
        val seen = hashSetOf<String>()
        entries = headlines.distinctBy(Logic::headlineKey).mapNotNull { h ->
            val tokens = Logic.titleTokens(h.title)
            if (tokens.isEmpty()) return@mapNotNull null
            val own = Logic.headlineSourceIds(h.source).flatMap { sources[it].orEmpty() }
            val pool = own.ifEmpty { candidates }
            var best: Clip? = null
            var score = 0.0
            for ((clip, words) in pool) {
                val n = minOf(tokens.size, words.size)
                if (n == 0) continue
                val overlap = tokens.count { it in words }
                // A single shared word is too weak to identify a video.
                if (overlap < 2 && !h.title.equals(clip.title, true)) continue
                val similarity = overlap.toDouble() / n
                if (similarity > score) { score = similarity; best = clip }
            }
            val video = best ?: return@mapNotNull null
            if (score < (if (own.isEmpty()) 0.60 else 0.45) || !seen.add(video.videoId))
                return@mapNotNull null
            Logic.HeadlineRailEntry(h, Logic.HeadlineMatch(video, true))
        }
        val buckets = mutableMapOf<String, MutableList<Logic.HeadlineRailEntry>>()
        entries.forEach { entry ->
            Logic.classifyHeadline(entry.headline, prefs).forEach { id ->
                buckets.getOrPut(id) { mutableListOf() }.add(entry)
            }
        }
        byCategory = buckets
    }

    fun counts() = Logic.categories.associate { (id, _) ->
        id to when (id) {
            "all", "recent", "watched" -> entries.size
            else -> byCategory[id].orEmpty().size
        }
    }

    fun rail(category: String, watched: Set<String>? = null): Pair<List<Logic.HeadlineRailEntry>, Logic.HeadlineRail> {
        val available = if (watched == null) entries else entries.filter {
            (it.match.clip.videoId in watched) == (category == "watched")
        }
        val exact = when (category) {
            "all", "watched" -> available
            "recent" -> available.sortedByDescending { it.match.clip.publishedMs }
            else -> byCategory[category].orEmpty().filter { it in available }
        }
        val fallback = exact.isEmpty() && available.isNotEmpty()
        val shown = if (fallback) available else exact
        val notice = when {
            shown.isEmpty() -> "No matching video headlines yet. Try Up Next or Refresh."
            fallback -> "No ${Logic.categoryLabel(category)} video headlines. Showing All."
            else -> ""
        }
        return shown to Logic.HeadlineRail(shown.map { it.headline }, exact.size, fallback, notice)
    }
}
